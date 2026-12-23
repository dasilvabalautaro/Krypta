package main

import (
	"bufio"
	"context"
	"encoding/json"
	"fmt"
	"strings"
	"testing"
	"time"

	"github.com/libp2p/go-libp2p/core/host"
	"github.com/libp2p/go-libp2p/core/network"
	"github.com/libp2p/go-libp2p/core/peer"
)

// E-16 de docs/AUDITORIA-2026-12-18.md. La etiqueta de un sentido la conocen los DOS miembros
// de la pareja, así que suscribirse a ella no puede servir para tumbar el aviso del otro ni
// para saber cuándo se conecta.

// suscribirV2 abre un wake v2 y devuelve el stream y un canal con las líneas que llegan; el
// canal se cierra cuando el nodo corta el stream.
func suscribirV2(t *testing.T, from host.Host, node peer.ID, labels ...string) (network.Stream, <-chan string) {
	t.Helper()
	s, err := from.NewStream(context.Background(), node, wakeProtocolV2)
	if err != nil {
		t.Fatalf("wake v2: %v", err)
	}
	t.Cleanup(func() { _ = s.Reset() })
	req, _ := json.Marshal(map[string]any{"v": 2, "labels": labels})
	fmt.Fprintf(s, "%s\n", req)
	lines := make(chan string, 16)
	go func() {
		defer close(lines)
		r := bufio.NewReader(s)
		for {
			line, err := r.ReadString('\n')
			if err != nil {
				return
			}
			lines <- line
		}
	}()
	return s, lines
}

func esperaAviso(t *testing.T, quien string, lines <-chan string) {
	t.Helper()
	select {
	case line, ok := <-lines:
		if !ok {
			t.Fatalf("%s: el nodo cortó la suscripción", quien)
		}
		if !strings.Contains(line, `"wake"`) {
			t.Fatalf("%s: aviso inesperado: %s", quien, line)
		}
	case <-time.After(3 * time.Second):
		t.Fatalf("%s: no llegó el aviso", quien)
	}
}

func nodoConWake(t *testing.T) (host.Host, *mailbox, *wakeRegistry) {
	t.Helper()
	node := newTestHost(t)
	mbx := newMailbox(t.TempDir())
	mbx.attach(node)
	wake := newWakeRegistry()
	wake.attach(node)
	mbx.notify = wake.wake
	return node, mbx, wake
}

// TestWakeOtroPeerNoTumbaLaSuscripcion: dos peers en la misma etiqueta conviven, los dos
// reciben el aviso, y ninguno se entera de que el otro llegó.
func TestWakeOtroPeerNoTumbaLaSuscripcion(t *testing.T) {
	node, _, _ := nodoConWake(t)
	victima, contacto, c := newTestHost(t), newTestHost(t), newTestHost(t)
	for _, h := range []host.Host{victima, contacto, c} {
		connect(t, h, node)
	}
	_, avisosVictima := suscribirV2(t, victima, node.ID(), etiqueta)
	time.Sleep(200 * time.Millisecond) // que quede registrada antes que la otra
	_, avisosContacto := suscribirV2(t, contacto, node.ID(), etiqueta)

	select {
	case line, ok := <-avisosVictima:
		t.Fatalf("la suscripción del contacto afectó a la víctima (abierta=%v, línea=%q)", ok, line)
	case <-time.After(400 * time.Millisecond):
	}
	if err := mbxPutV2(t, c, node.ID(), etiqueta, []byte("hola")); err != nil {
		t.Fatalf("put: %v", err)
	}
	esperaAviso(t, "víctima", avisosVictima)
	esperaAviso(t, "contacto", avisosContacto)
}

// TestWakeSinPeticionNoRetieneAlNodo: quien abre el stream v2 y no manda sus etiquetas no
// puede retener una goroutine para siempre.
func TestWakeSinPeticionNoRetieneAlNodo(t *testing.T) {
	conPlazosCortos(t)
	node, _, _ := nodoConWake(t)
	c := newTestHost(t)
	connect(t, c, node)
	s, err := c.NewStream(context.Background(), node.ID(), wakeProtocolV2)
	if err != nil {
		t.Fatalf("stream: %v", err)
	}
	fmt.Fprint(s, `{"v":2,`) // empieza la petición y se calla
	esperaCierre(t, s, 3*time.Second)
}

// TestWakeMismoPeerSustituyeLaSuya: el móvil que reconecta releva a su propia suscripción, y un
// peer nunca ocupa más de una plaza por muchos streams que abra.
func TestWakeMismoPeerSustituyeLaSuya(t *testing.T) {
	node, _, wake := nodoConWake(t)
	b, c := newTestHost(t), newTestHost(t)
	connect(t, b, node)
	connect(t, c, node)
	_, vieja := suscribirV2(t, b, node.ID(), etiqueta)
	time.Sleep(200 * time.Millisecond)
	_, nueva := suscribirV2(t, b, node.ID(), strings.Repeat("0", 64)) // otras etiquetas: también releva

	select {
	case _, ok := <-vieja:
		if ok {
			t.Fatal("la suscripción relevada no debía recibir nada")
		}
	case <-time.After(3 * time.Second):
		t.Fatal("la suscripción anterior del mismo peer debía cortarse")
	}
	wake.mu.Lock()
	peers, viejaClave := len(wake.byPeer), len(wake.byKey[etiqueta])
	wake.mu.Unlock()
	if peers != 1 || viejaClave != 0 {
		t.Fatalf("plazas=%d, suscritos a la etiqueta vieja=%d", peers, viejaClave)
	}
	if err := mbxPutV2(t, c, node.ID(), strings.Repeat("0", 64), []byte("hola")); err != nil {
		t.Fatal(err)
	}
	esperaAviso(t, "nueva", nueva)
}

// TestWakePlazas: el proxy local no puede ocupar todas las plazas, y con el nodo lleno quien ya
// tenía la suya puede renovarla.
func TestWakePlazas(t *testing.T) {
	w := newWakeRegistry()
	w.max, w.maxLoop = 4, 2
	nuevo := func(loopback bool, keys ...string) *wakeConn {
		return &wakeConn{keys: keys, loopback: loopback, pending: make(chan struct{}, 1)}
	}
	entra := func(p string, c *wakeConn) bool { _, ok := w.add(peer.ID(p), c); return ok }

	if !entra("l1", nuevo(true, "k")) || !entra("l2", nuevo(true, "k")) || entra("l3", nuevo(true, "k")) {
		t.Fatal("el proxy local debía quedarse en 2 plazas")
	}
	if !entra("d1", nuevo(false, "k")) || !entra("d2", nuevo(false, "k")) || entra("d3", nuevo(false, "k")) {
		t.Fatal("los directos debían tener las otras 2")
	}
	if !entra("d1", nuevo(false, "k2")) || !entra("l1", nuevo(true, "k2")) {
		t.Fatal("renovar la propia plaza no gasta otra")
	}
	if len(w.byPeer) != 4 || w.loopback != 2 || len(w.byKey["k"]) != 2 || len(w.byKey["k2"]) != 2 {
		t.Fatalf("registro descuadrado: %d plazas, %d proxy, k=%d, k2=%d",
			len(w.byPeer), w.loopback, len(w.byKey["k"]), len(w.byKey["k2"]))
	}
	for p, c := range w.byPeer {
		w.remove(p, c)
	}
	if len(w.byPeer)+len(w.byKey)+w.loopback != 0 {
		t.Fatal("al irse todos no debía quedar nada")
	}
}

// TestWakeAvisarNoBloquea: un suscriptor que no lee no retrasa ni al que deposita ni a los demás.
func TestWakeAvisarNoBloquea(t *testing.T) {
	w := newWakeRegistry()
	atascado := &wakeConn{keys: []string{"k"}, pending: make(chan struct{}, 1)}
	sano := &wakeConn{keys: []string{"k"}, pending: make(chan struct{}, 1)}
	w.add("atascado", atascado)
	w.add("sano", sano)
	done := make(chan struct{})
	go func() {
		for i := 0; i < 100; i++ {
			w.wake("k") // nadie vacía `atascado.pending`
		}
		close(done)
	}()
	select {
	case <-done:
	case <-time.After(3 * time.Second):
		t.Fatal("avisar se quedó bloqueado")
	}
	if len(sano.pending) != 1 {
		t.Fatal("el suscriptor sano debía tener su aviso")
	}
}
