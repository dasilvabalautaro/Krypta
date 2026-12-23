// Wake integrado (Fase 5, decisión simplificada respecto al plan: sin servidor
// UnifiedPush separado): como el buzón vive en este mismo nodo, el nodo ya sabe el
// instante exacto en que llega un depósito para un PeerID. El móvil mantiene un stream
// ligero `/krypta/wake/1.0.0` (lo sostiene su Foreground Service) y el nodo le escribe
// un aviso cuando hay correo — el móvil retira el buzón al segundo, sin polling.
//
// Protocolo (JSON por líneas, solo nodo→móvil):
//
//	{"ping":true}  keepalive cada ~50 s (Cloudflare Free corta la wss a ~100 s de idle)
//	{"wake":true}  hay un depósito nuevo para ti → retira el buzón
//
// v1: el registro es el PeerID remoto del stream; nadie puede suscribirse al wake de otro,
// porque libp2p ya autentica quién abre la conexión.
//
// v2 (`/krypta/wake/2.0.0`, depósito ciego): el nodo ya no sabe de quién es cada buzón, así
// que el cliente empieza mandando **sus etiquetas** —`{"v":2,"labels":[…]}`— y se le avisa
// cuando cae algo en cualquiera de ellas. Se apoya en lo mismo que el GET v2: la etiqueta es
// una credencial al portador que solo la pareja puede derivar.
//
// Aislamiento (E-16 de docs/AUDITORIA-2026-12-18.md): la etiqueta de un sentido la conocen los
// DOS miembros de la pareja, así que varios peers pueden estar suscritos a la misma clave. Cada
// uno tiene su suscripción y ninguna afecta a las demás. Antes la nueva sustituía a la vieja, y
// un contacto podía tumbar el aviso del otro y saber, por el corte del suyo, cuándo volvía a
// conectarse. Lo único que sustituye a una suscripción es otra del MISMO peer (el móvil que
// reconecta), así que cada peer ocupa como mucho una plaza.
//
// En los dos casos el aviso no lleva payload ni remitente: el contenido viaja solo por el
// buzón E2EE.
package main

import (
	"encoding/json"
	"fmt"
	"io"
	"sync"
	"time"

	"github.com/libp2p/go-libp2p/core/host"
	"github.com/libp2p/go-libp2p/core/network"
	"github.com/libp2p/go-libp2p/core/peer"
	"github.com/libp2p/go-libp2p/core/protocol"
)

const (
	wakeProtocol   = protocol.ID("/krypta/wake/1.0.0")
	wakeProtocolV2 = protocol.ID("/krypta/wake/2.0.0")
)

// wakeKeepalive debe quedar por debajo del corte por inactividad de Cloudflare (~100 s).
const wakeKeepalive = 50 * time.Second

// maxWakeSubs acota cuántas suscripciones de aviso mantiene el nodo a la vez. Cualquier peer
// de internet puede abrir este stream y cada uno cuesta un stream abierto más dos goroutines
// (el temporizador de keepalive y el lector que detecta el cierre); sin tope, agotarlo era
// gratis. El número va muy por encima de la base de usuarios prevista, así que un usuario
// legítimo no lo verá nunca; si alguna vez se acercara, es señal de que toca repartir la
// carga en más nodos.
const maxWakeSubs = 2000

// maxWakeLoopback es la parte del tope que pueden ocupar los que entran por el proxy local
// (wss/443), donde libp2p no limita las conexiones por IP. Los directos ya van a 8 conexiones
// por IP, el tope de fábrica de libp2p, y conservan siempre la otra mitad de las plazas.
const maxWakeLoopback = maxWakeSubs / 2

// wakeWriteTimeout acota escribir un aviso a quien no lee.
const wakeWriteTimeout = 30 * time.Second

type wakeRegistry struct {
	mu       sync.Mutex
	byPeer   map[peer.ID]*wakeConn             // una suscripción viva por peer
	byKey    map[string]map[*wakeConn]struct{} // clave (PeerID en v1, etiqueta en v2) → suscritos
	loopback int                               // cuántas de byPeer entran por el proxy local
	max      int
	maxLoop  int
}

type wakeConn struct {
	s        network.Stream
	keys     []string // por qué claves está suscrita, para poder soltarlas todas al cerrar
	loopback bool
	// pending lleva como mucho UN aviso por escribir: varios depósitos seguidos se funden en
	// uno, que basta porque el móvil retira todo lo que haya. Así avisar nunca bloquea al que
	// deposita, y un suscriptor que no lee no retrasa el aviso de los demás.
	pending chan struct{}
}

func newWakeRegistry() *wakeRegistry {
	return &wakeRegistry{
		byPeer:  map[peer.ID]*wakeConn{},
		byKey:   map[string]map[*wakeConn]struct{}{},
		max:     maxWakeSubs,
		maxLoop: maxWakeLoopback,
	}
}

// attach registra los handlers del protocolo wake en el host (v1 y v2).
func (w *wakeRegistry) attach(h host.Host) {
	h.SetStreamHandler(wakeProtocol, w.handle)
	h.SetStreamHandler(wakeProtocolV2, w.handleV2)
}

// handle (v1): la clave de suscripción es el PeerID del propio stream.
func (w *wakeRegistry) handle(s network.Stream) {
	w.serve(s, []string{s.Conn().RemotePeer().String()})
}

// handleV2: el cliente manda primero sus etiquetas y el nodo le avisa de cualquiera de ellas.
func (w *wakeRegistry) handleV2(s network.Stream) {
	_ = s.SetReadDeadline(time.Now().Add(mbxRequestTimeout))
	line, err := readLine(io.LimitReader(s, 128<<10))
	if err != nil {
		_ = s.Reset()
		return
	}
	var req struct {
		V      int      `json:"v"`
		Labels []string `json:"labels"`
	}
	if err := json.Unmarshal(line, &req); err != nil {
		_ = s.Reset()
		return
	}
	_ = s.SetReadDeadline(time.Time{}) // a partir de aquí el cliente calla: solo se espera el cierre
	keys := make([]string, 0, len(req.Labels))
	for _, l := range req.Labels {
		if labelPattern.MatchString(l) {
			keys = append(keys, l)
		}
		if len(keys) >= maxLabelsPerRequest {
			break
		}
	}
	// Además de las etiquetas, se suscribe SIEMPRE al PeerID del propio stream. Sin esto la
	// transición rompía el aviso: mientras el depósito ciego no esté encendido, todo el correo
	// entra por v1 —o sea, dirigido al PeerID— y un cliente suscrito solo a etiquetas no se
	// enteraría de nada, cayendo del push instantáneo al sondeo de minutos. El nodo conoce ese
	// PeerID de todas formas: es quien abre la conexión.
	keys = append(keys, s.Conn().RemotePeer().String())
	w.serve(s, keys)
}

// add registra la suscripción y suelta la anterior del mismo peer, que se devuelve para que el
// llamante la corte. ok=false si no quedan plazas; sustituir la propia nunca gasta una nueva.
func (w *wakeRegistry) add(p peer.ID, conn *wakeConn) (old *wakeConn, ok bool) {
	w.mu.Lock()
	defer w.mu.Unlock()
	old = w.byPeer[p]
	total, loop := len(w.byPeer), w.loopback
	if old != nil {
		total--
		if old.loopback {
			loop--
		}
	}
	if total >= w.max || (conn.loopback && loop >= w.maxLoop) {
		return nil, false
	}
	if old != nil {
		w.dropLocked(p, old)
	}
	w.byPeer[p] = conn
	if conn.loopback {
		w.loopback++
	}
	for _, k := range conn.keys {
		if w.byKey[k] == nil {
			w.byKey[k] = map[*wakeConn]struct{}{}
		}
		w.byKey[k][conn] = struct{}{}
	}
	return old, true
}

// remove suelta la suscripción si sigue siendo la viva de ese peer (otra pudo sustituirla).
func (w *wakeRegistry) remove(p peer.ID, conn *wakeConn) {
	w.mu.Lock()
	defer w.mu.Unlock()
	if w.byPeer[p] == conn {
		w.dropLocked(p, conn)
	}
}

func (w *wakeRegistry) dropLocked(p peer.ID, conn *wakeConn) {
	delete(w.byPeer, p)
	if conn.loopback {
		w.loopback--
	}
	for _, k := range conn.keys {
		delete(w.byKey[k], conn)
		if len(w.byKey[k]) == 0 {
			delete(w.byKey, k)
		}
	}
}

// serve mantiene la suscripción: registra las claves, manda keepalives y las suelta al cerrar.
func (w *wakeRegistry) serve(s network.Stream, keys []string) {
	p := s.Conn().RemotePeer()
	conn := &wakeConn{
		s:        s,
		keys:     keys,
		loopback: originOf(s.Conn()) == originLoopback,
		pending:  make(chan struct{}, 1),
	}
	old, ok := w.add(p, conn)
	if !ok {
		_ = s.Reset()
		return
	}
	if old != nil {
		_ = old.s.Reset()
	}
	defer func() {
		w.remove(p, conn)
		_ = s.Close()
	}()

	// Detecta el cierre del cliente: no envía nada más, así que el Read desbloquea al morir
	// el stream (o al ser sustituido por una suscripción nueva del mismo peer).
	done := make(chan struct{})
	go func() {
		buf := make([]byte, 16)
		for {
			if _, err := s.Read(buf); err != nil {
				close(done)
				return
			}
		}
	}()

	// Solo este bucle escribe en el stream, así que no hace falta cerrojo.
	writeLine := func(line string) bool {
		_ = s.SetWriteDeadline(time.Now().Add(wakeWriteTimeout))
		if _, err := fmt.Fprintln(s, line); err != nil {
			_ = s.Reset()
			return false
		}
		return true
	}
	ticker := time.NewTicker(wakeKeepalive)
	defer ticker.Stop()
	for {
		select {
		case <-done:
			return
		case <-conn.pending:
			if !writeLine(`{"wake":true}`) {
				return
			}
		case <-ticker.C:
			if !writeLine(`{"ping":true}`) {
				return
			}
		}
	}
}

// wake avisa de que hay correo bajo una clave —el PeerID del destinatario en v1, la etiqueta
// en v2— a todos los suscritos a ella. No bloquea. Best-effort: si no hay suscripción o la
// escritura falla, el mensaje espera en el buzón igualmente (el móvil también retira al
// reconectar y en su bucle WAN).
func (w *wakeRegistry) wake(key string) {
	w.mu.Lock()
	defer w.mu.Unlock()
	for conn := range w.byKey[key] {
		select {
		case conn.pending <- struct{}{}:
		default: // ya hay un aviso por escribir: con ese basta
		}
	}
}
