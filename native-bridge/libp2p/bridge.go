// Package bridge is the gomobile entry point for Krypta's native P2P layer.
//
// Phase 0/3 (spike): proves the gomobile -> AAR -> Kotlin/JNI pipeline, that a real
// go-libp2p host runs on Android, that rendezvous discovery over a Kademlia DHT works,
// and that two peers can exchange a message over a libp2p stream after discovering each
// other. Circuit Relay v2 and DCUtR hole-punching are layered on later. The exported API
// stays gomobile-friendly (string/int/[]byte, structs with methods, callback interfaces,
// error returns).
package bridge

import (
	"bufio"
	"context"
	"crypto/rand"
	"crypto/sha512"
	"encoding/base64"
	"encoding/binary"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"slices"
	"sort"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"filippo.io/edwards25519"
	"github.com/libp2p/go-libp2p"
	dht "github.com/libp2p/go-libp2p-kad-dht"
	"github.com/libp2p/go-libp2p/core/crypto"
	"github.com/libp2p/go-libp2p/core/host"
	"github.com/libp2p/go-libp2p/core/network"
	"github.com/libp2p/go-libp2p/core/peer"
	"github.com/libp2p/go-libp2p/core/protocol"
	"github.com/libp2p/go-libp2p/p2p/discovery/mdns"
	drouting "github.com/libp2p/go-libp2p/p2p/discovery/routing"
	rcclient "github.com/libp2p/go-libp2p/p2p/protocol/circuitv2/client"
	"github.com/libp2p/go-libp2p/p2p/protocol/ping"
	multiaddr "github.com/multiformats/go-multiaddr"
	multistream "github.com/multiformats/go-multistream"
	"golang.org/x/crypto/curve25519"
)

// BootstrapDialTimeout acota cada dial a un nodo bootstrap. Sin plazo propio, un nodo que
// acepta el TCP pero no completa el handshake (frecuente en móvil tras un cambio de red, o
// atravesando Cloudflare) se lleva por delante el ciclo entero de entrega.
const BootstrapDialTimeout = 20 * time.Second

// ProtocolID is the libp2p protocol for Krypta one-shot E2EE message streams.
const ProtocolID = protocol.ID("/krypta/msg/1.0.0")

// ProtocolIDAck es el mismo mensaje de un solo sobre, pero **con acuse de aplicación**: tras
// leerlo, el receptor contesta un byte que dice si lo guardó ([ackStored]) o no ([ackRetry]).
//
// Existe porque con 1.0.0 el emisor daba el mensaje por enviado en cuanto los bytes salían
// hacia el multiplexor, sin saber nada del otro lado; si la conexión se caía, el proceso del
// receptor moría o su guardado fallaba, el mensaje se perdía y nadie se enteraba (O-7 de
// docs/AUDITORIA-2026-10-12.md). El buzón tenía ack-tras-persistir desde julio; el camino
// directo, que es el preferido, nunca lo tuvo. Con esto, un acuse que no llega es un error y
// la app cae al buzón (la deduplicación del receptor hace inofensivo el duplicado).
//
// El emisor ofrece 1.1.0 y 1.0.0 en la misma negociación (multistream), así que con un
// receptor anterior se sigue entendiendo, sin acuse, como siempre.
const ProtocolIDAck = protocol.ID("/krypta/msg/1.1.0")

const (
	// ackStored: guardado, o descartado a propósito (remitente desconocido o bloqueado): no
	// hay nada que reintentar.
	ackStored byte = 1
	// ackRetry: no se pudo guardar. El emisor lo deja en el buzón, que lo reentregará.
	ackRetry byte = 0
)

// --- Plazos (D-1 de docs/AUDITORIA-2026-12-14.md) -------------------------------------
//
// Un `withTimeoutOrNull` de Kotlin **no corta** una llamada a este puente: la llamada JNI
// bloquea un hilo y la corrutina solo se entera cuando Go vuelve. Así que el plazo que importa
// es el de Go, y cada llamada que bloquea lo recibe de Kotlin (`timeoutMs`; 0 o negativo = el
// valor por defecto de cada función). Con él se deriva una hora límite que acota el `ctx` del
// dial y de `NewStream` y, con `SetDeadline`, las lecturas y escrituras del stream, que el
// `ctx` de `NewStream` no cubre.

const (
	defaultSendTimeout     = 30 * time.Second
	defaultMailboxPutTime  = 60 * time.Second
	defaultMailboxFetchTTL = 60 * time.Second
	defaultReserveTimeout  = 30 * time.Second
	defaultFindTimeout     = 20 * time.Second
	// mbxAckReserve es el tiempo que la retirada se guarda al final para escribir el ack: los
	// sobres se procesan hasta `límite - reserva` y lo que quede se acusa a tiempo.
	mbxAckReserve = 2 * time.Second
	// msgReadTimeout acota la lectura de un mensaje directo entrante: sin él, un peer que
	// abre el stream y no envía nunca el EOF retiene una goroutine para siempre.
	msgReadTimeout = 60 * time.Second
)

// deadlineFrom convierte el plazo de Kotlin en una hora límite.
func deadlineFrom(timeoutMs int, def time.Duration) time.Time {
	d := def
	if timeoutMs > 0 {
		d = time.Duration(timeoutMs) * time.Millisecond
	}
	return time.Now().Add(d)
}

// earliest devuelve la más temprana de dos horas.
func earliest(a, b time.Time) time.Time {
	if b.Before(a) {
		return b
	}
	return a
}

// msgAckTimeout acota la espera del acuse. El receptor guarda antes de contestar (Room, el
// avance del ratchet y, en un trozo de archivo, escribir el trozo en disco), así que no es
// inmediato; pero un receptor que no contesta en este plazo cuenta como no entregado. Es
// variable solo para que los tests no tengan que esperarlo entero.
var msgAckTimeout = 20 * time.Second

// mbxMaxLine acota **una línea** (un sobre) de la respuesta del buzón. No vale acotar el
// total del stream: una retirada legítima puede traer hasta 200 sobres (varios MB) y un
// `io.LimitReader` la cortaría por la mitad. Lo que hay que impedir es que un nodo que nunca
// mande el salto de línea haga crecer el buffer sin fin, y eso se consigue con un buffer de
// tamaño fijo + `ReadSlice`, que devuelve `bufio.ErrBufferFull` al llenarse. 128 KiB deja
// sitio de sobra para el sobre más grande posible (blob de 64 KiB → ~87 KiB en base64, más el
// JSON y el PeerID del remitente) y es el mismo tope que usa el nodo al leer un depósito.
const mbxMaxLine = 128 << 10

// mbxMaxLabels es cuántas etiquetas atiende un nodo por petición (`maxLabelsPerRequest` en
// infra/node): las que pasen de ahí las ignora sin avisar, y una lista de más de ~1950 ni cabe en la
// línea que lee. Son dos por contacto, así que se llega con unos 500.
const mbxMaxLabels = 1024

// wakeMaxLine acota una línea del stream de wake, que solo trae avisos diminutos
// (`{"wake":true}` y los keepalive). Al pasarse, la sesión muere y el bucle reconecta.
const wakeMaxLine = 4 << 10

// wakeSilence es cuánto puede callar el stream de wake antes de darlo por muerto. El nodo manda un
// keepalive cada 50 s, así que esto son dos perdidos y algo de margen. Sin plazo (E-16 de
// docs/AUDITORIA-2026-12-18.md), un stream del que el nodo se hubiera olvidado seguía contando
// como abierto y el bucle WAN se quedaba espaciado esperando avisos que no iban a llegar. Es
// variable solo para los tests.
var wakeSilence = 130 * time.Second

// maxIncomingMessage acota lo que se acepta por un stream entrante de mensajes. Es un tope de
// seguridad, no un límite de producto: 1 MiB queda muy por encima de todo lo que viaja por
// aquí —el buzón no admite blobs de más de 64 KiB, un trozo de archivo son 48 KiB y una foto
// en línea ≤58 KiB—, así que ningún envío legítimo lo roza. Lo que corta es a un peer que
// abra el stream y escriba sin fin.
const maxIncomingMessage = 1 << 20

// --- Spike sanity checks (JNI marshalling) -----------------------------------

func Ping() string     { return "pong from krypta go-libp2p bridge" }
func Sum(a, b int) int { return a + b }

// buildCommit es el commit del que se compiló este puente. No se escribe a mano: build-aar.sh
// lo inyecta con `-ldflags "-X chat.neto.krypta/nativego.buildCommit=<sha>"` (con "-modificado"
// detrás si el módulo tenía cambios sin confirmar). Sin inyección —`go test`, o un
// `gomobile bind` lanzado a mano— vale "desconocido", que es la verdad.
//
// Sustituye a un número de versión escrito a mano que nadie mantenía: hasta el 14 sep 2026
// decía "0.0.18-rdv1pass" aunque el AAR se había regenerado varias veces después, así que no
// servía para saber de qué fuente salía un binario. Ver docs/PLAN-privacidad-y-confianza.md §4.3.
var buildCommit = "desconocido"

// Version devuelve el commit del que se compiló el puente (ver buildCommit).
func Version() string { return buildCommit }

// --- Identidad persistente + intercambio de claves (X25519 desde la identidad libp2p) ---

// GenerateIdentity crea una identidad Ed25519 nueva y la devuelve marshalada (para
// persistirla en el dispositivo). El PeerID se deriva de ella.
func GenerateIdentity() ([]byte, error) {
	priv, _, err := crypto.GenerateEd25519Key(rand.Reader)
	if err != nil {
		return nil, err
	}
	return crypto.MarshalPrivateKey(priv)
}

// PeerIDForIdentity devuelve el PeerID (base58) correspondiente a una identidad.
func PeerIDForIdentity(identity []byte) (string, error) {
	priv, err := crypto.UnmarshalPrivateKey(identity)
	if err != nil {
		return "", err
	}
	id, err := peer.IDFromPrivateKey(priv)
	if err != nil {
		return "", err
	}
	return id.String(), nil
}

// SharedSecretFor calcula el secreto compartido (32 B) con un contacto por ECDH X25519,
// usando NUESTRA identidad y la clave pública del contacto, que va embebida en su PeerID
// (Ed25519). Es simétrico: ambos lados obtienen el mismo valor. La clave AES se deriva
// luego con HKDF (lado Kotlin), igual que con el PSK.
func SharedSecretFor(identity []byte, peerID string) ([]byte, error) {
	priv, err := crypto.UnmarshalPrivateKey(identity)
	if err != nil {
		return nil, err
	}
	raw, err := priv.Raw() // ed25519: 64 bytes (seed||pub)
	if err != nil {
		return nil, err
	}
	// Escalar X25519 a partir de la semilla Ed25519 (clamp de SHA-512(seed)[:32]).
	digest := sha512.Sum512(raw[:32])
	var scalar [32]byte
	copy(scalar[:], digest[:32])
	scalar[0] &= 248
	scalar[31] &= 127
	scalar[31] |= 64

	// Clave pública Ed25519 del contacto, extraída de su PeerID.
	pid, err := peer.Decode(peerID)
	if err != nil {
		return nil, err
	}
	pubk, err := pid.ExtractPublicKey()
	if err != nil {
		return nil, fmt.Errorf("peerID sin clave pública embebida: %w", err)
	}
	edPub, err := pubk.Raw() // 32 bytes
	if err != nil {
		return nil, err
	}
	point, err := new(edwards25519.Point).SetBytes(edPub)
	if err != nil {
		return nil, err
	}
	montPub := point.BytesMontgomery() // u-coordinate Montgomery (X25519)

	return curve25519.X25519(scalar[:], montPub)
}

// RatchetKeyPair sortea un par efímero X25519 para el ratchet y lo devuelve como
// privada(32) || pública(32). Es material efímero de un solo uso: nunca se deriva de la
// identidad, y borrarlo es lo que da el secreto hacia adelante (docs/DISENO-ratchet.md §0).
//
// Vive aquí y no en Kotlin porque Android no trae X25519 (`XDH`) hasta la API 33 y el minSdk
// de Krypta es 30; en la JVM de los tests se usa el del JDK.
func RatchetKeyPair() ([]byte, error) {
	var priv [32]byte
	if _, err := io.ReadFull(rand.Reader, priv[:]); err != nil {
		return nil, err
	}
	// Clamp RFC 7748: descarta la cofactor-torsión y fija el bit alto.
	priv[0] &= 248
	priv[31] &= 127
	priv[31] |= 64
	pub, err := curve25519.X25519(priv[:], curve25519.Basepoint)
	if err != nil {
		return nil, err
	}
	return append(priv[:], pub...), nil
}

// RatchetAgree calcula X25519(priv, pub). Devuelve error con un punto de orden bajo (el
// resultado sería todo ceros), que es justo lo que el ratchet no debe aceptar.
func RatchetAgree(priv []byte, pub []byte) ([]byte, error) {
	if len(priv) != 32 || len(pub) != 32 {
		return nil, fmt.Errorf("X25519 espera claves de 32 bytes, no %d/%d", len(priv), len(pub))
	}
	return curve25519.X25519(priv, pub)
}

// MessageHandler is implemented on the Kotlin side to receive inbound messages.
// gomobile binds this Go interface as a Java/Kotlin interface.
//
// OnMessage devuelve si el mensaje quedó guardado (o se descartó a propósito): es lo que se
// contesta al emisor por [ProtocolIDAck]. Se llama en el hilo del stream y **debe** guardar
// antes de volver, igual que [MailboxHandler].
type MessageHandler interface {
	OnMessage(from string, data []byte) bool
}

// PeerHandler is implemented on the Kotlin side to learn when a LAN/peer connection opens.
type PeerHandler interface {
	OnPeerConnected(peerID string)
}

// Node wraps a go-libp2p host plus a Kademlia DHT and a routing-discovery layer.
type Node struct {
	h           host.Host
	ctx         context.Context
	cancel      context.CancelFunc
	peerHandler PeerHandler

	// La DHT se crea en el primer StartDHT y la leen Advertise, FindPeers y Close, desde hilos
	// distintos (el ciclo WAN y el latido coinciden al arrancar): siempre bajo dhtMu (E-18).
	dhtMu sync.Mutex
	dht   *dht.IpfsDHT
	disc  *drouting.RoutingDiscovery

	// Direcciones `/p2p-circuit` que se anuncian: las de los nodos de ahora (ver [Node.ReserveRelay]).
	circuits *circuitAddrs

	// Filtro de con quién puede haber conexión (ver gater.go). Se rellena desde la app con los
	// contactos y los nodos; vacío = abierto.
	gater *peerGater

	// Conexiones WebSocket cerradas por sobrar junto a una directa (ver conn_prune.go).
	wsPruned atomic.Int64

	mailboxHandler MailboxHandler

	// Servicio mDNS, guardado para poder **pararlo**. Antes era una variable local, así que
	// una vez encendido no había forma de apagarlo (ni de soltar el MulticastLock del móvil).
	mdnsMu  sync.Mutex
	mdnsSvc mdns.Service

	wakeMu      sync.Mutex
	wakeCancel  context.CancelFunc
	wakeStreams int      // nº de streams de wake abiertos (multi-nodo: uno por nodo alcanzable)
	wakeLabels  []string // etiquetas suscritas (v2): si cambian, hay que rehacer la suscripción
	wakeNodes   string   // y a qué nodos, por lo mismo
}

// shortID abrevia un PeerID para los mensajes de error/diagnóstico.
func shortID(id peer.ID) string {
	s := id.String()
	if len(s) > 8 {
		return s[len(s)-8:]
	}
	return s
}

// NewNode creates a libp2p host with a fresh random Ed25519 identity (for tests/anonymous).
func NewNode() (*Node, error) {
	return newNode(nil, "")
}

// NewNodeWithIdentity creates a host using the persisted identity (so the PeerID — and thus
// the shared secrets derived from it — stay stable across runs). relayAddrs is a newline-
// separated list of relay multiaddrs (typically Krypta's infra node, which runs Circuit
// Relay v2): when set, the host enables AutoRelay against them so it can be reached behind
// NAT/CGNAT via a /p2p-circuit address. Pass "" to disable (LAN-only).
func NewNodeWithIdentity(identity []byte, relayAddrs string) (*Node, error) {
	priv, err := crypto.UnmarshalPrivateKey(identity)
	if err != nil {
		return nil, err
	}
	return newNode(priv, relayAddrs)
}

func newNode(priv crypto.PrivKey, relayAddrs string) (*Node, error) {
	gater := newPeerGater()
	opts := []libp2p.Option{
		libp2p.ListenAddrStrings(
			"/ip4/0.0.0.0/tcp/0",
			"/ip4/0.0.0.0/udp/0/quic-v1",
		),
		libp2p.EnableRelay(),        // usa relays para dialar/ser dialado (cliente Relay v2)
		libp2p.EnableHolePunching(), // DCUtR: tras conectar por relay, intenta upgrade a directo
		libp2p.NATPortMap(),         // mapea puerto vía UPnP/NAT-PMP si el router lo permite
		// wss/443 solo si la vía directa no conecta en ~1 s (ver dial_ranker.go): sin esto
		// libp2p marca antes el 443 que el 4001 y los móviles pasarían por Caddy.
		libp2p.DialRanker(directFirstDialRanker),
		// Solo los contactos y los nodos pueden abrirnos conexión (ver gater.go). Sin esto,
		// un extraño con tu PeerID te marcaba por el relay y el hole punching le entregaba
		// tu IP pública antes de que la app pudiera descartarlo.
		libp2p.ConnectionGater(gater),
	}
	if priv != nil {
		opts = append(opts, libp2p.Identity(priv))
	}
	// Relay determinista (en vez de AutoRelay, que tras Cloudflare no publica la dirección):
	// anunciamos NOSOTROS mismos una dirección /p2p-circuit construida con la addr conocida del
	// relay (el nodo de infra). Combinado con la reserva explícita que renueva la app
	// (ReserveRelay), el contacto nos descubre por rendezvous con esa addr y dial a través del
	// relay; luego DCUtR intenta pasar a conexión directa.
	// La lista puede cambiar en marcha: quien arranca en «solo LAN» no tiene ninguno todavía.
	circuits := &circuitAddrs{}
	circuits.set(parseAddrInfos(relayAddrs))
	opts = append(opts, libp2p.AddrsFactory(circuits.factory))
	h, err := libp2p.New(opts...)
	if err != nil {
		return nil, err
	}
	ctx, cancel := context.WithCancel(context.Background())
	n := &Node{h: h, ctx: ctx, cancel: cancel, gater: gater, circuits: circuits}
	// Si con un nodo hay conexión directa, la WebSocket sobra (ver conn_prune.go).
	installWebsocketPruner(h, &n.wsPruned)
	return n, nil
}

// circuitAddrs guarda las direcciones `/p2p-circuit` que el host AÑADE a las suyas, una por cada
// dirección de cada relay conocido (p. ej.
// `/dns4/krypta-sp.neto.chat/tcp/443/wss/p2p/<relayID>/p2p-circuit`). Así el contacto que nos
// descubre por rendezvous obtiene una addr alcanzable tras NAT y dial a través del relay
// (que debe tener una reserva activa nuestra, renovada por ReserveRelay).
//
// libp2p llama a `factory` cada vez que alguien pide las direcciones del host, así que un cambio
// se nota en el siguiente anuncio. Antes la lista se fijaba al crear el host: encender la WAN o
// cambiar de nodo no tenía efecto aquí hasta reiniciar la app (E-18).
type circuitAddrs struct {
	list atomic.Pointer[[]multiaddr.Multiaddr]
}

func (c *circuitAddrs) set(relays []peer.AddrInfo) {
	var out []multiaddr.Multiaddr
	for _, r := range relays {
		for _, ra := range r.Addrs {
			m, err := multiaddr.NewMultiaddr(ra.String() + "/p2p/" + r.ID.String() + "/p2p-circuit")
			if err == nil {
				out = append(out, m)
			}
		}
	}
	c.list.Store(&out)
}

func (c *circuitAddrs) factory(addrs []multiaddr.Multiaddr) []multiaddr.Multiaddr {
	// Copia: `addrs` es de libp2p, y un append directo podría escribir en su memoria.
	return slices.Concat(addrs, *c.list.Load())
}

// parseAddrInfos convierte multiaddrs (separadas por salto de línea, con /p2p/<id>) en
// AddrInfo, fusionando las direcciones del mismo peer. Ignora las líneas inválidas.
func parseAddrInfos(s string) []peer.AddrInfo {
	byID := map[peer.ID]*peer.AddrInfo{}
	var order []peer.ID
	for _, line := range strings.Split(s, "\n") {
		line = strings.TrimSpace(line)
		if line == "" {
			continue
		}
		ai, err := peerInfo(line)
		if err != nil {
			continue
		}
		if existing, ok := byID[ai.ID]; ok {
			existing.Addrs = append(existing.Addrs, ai.Addrs...)
			continue
		}
		cp := *ai
		byID[ai.ID] = &cp
		order = append(order, ai.ID)
	}
	out := make([]peer.AddrInfo, 0, len(order))
	for _, id := range order {
		out = append(out, *byID[id])
	}
	return out
}

// SetPeerHandler registers a handler invoked when a peer connection is established.
func (n *Node) SetPeerHandler(h PeerHandler) { n.peerHandler = h }

// StartMdns enables LAN peer discovery over mDNS: peers on the same Wi-Fi advertising the
// same serviceTag are found and auto-connected (no bootstrap/DHT needed). This is Krypta's
// optional LAN path; WAN discovery still goes through the DHT + rendezvous.
// Va **apagado de serie** desde el 10 sep 2026 (lo decide la app): anunciarse en la WiFi
// delata el PeerID a cualquiera que comparta la red. Ver docs/security-model.md §5.1.
func (n *Node) StartMdns(serviceTag string) error {
	svc := mdns.NewMdnsService(n.h, serviceTag, &mdnsNotifee{n: n})
	if err := svc.Start(); err != nil {
		return err
	}
	n.mdnsMu.Lock()
	prev := n.mdnsSvc
	n.mdnsSvc = svc
	n.mdnsMu.Unlock()
	// Idempotente: si ya había uno (p. ej. al reactivar), se cierra el viejo en vez de dejar
	// dos anunciando.
	if prev != nil {
		_ = prev.Close()
	}
	return nil
}

// StopMdns deja de anunciarse en la red local. Sin esto, apagar el descubrimiento LAN solo
// surtía efecto al siguiente arranque del host.
func (n *Node) StopMdns() error {
	n.mdnsMu.Lock()
	svc := n.mdnsSvc
	n.mdnsSvc = nil
	n.mdnsMu.Unlock()
	if svc == nil {
		return nil
	}
	return svc.Close()
}

type mdnsNotifee struct{ n *Node }

func (m *mdnsNotifee) HandlePeerFound(pi peer.AddrInfo) {
	if pi.ID == m.n.h.ID() {
		return
	}
	ctx, cancel := context.WithTimeout(m.n.ctx, 10*time.Second)
	defer cancel()
	if err := m.n.h.Connect(ctx, pi); err != nil {
		return
	}
	if m.n.peerHandler != nil {
		m.n.peerHandler.OnPeerConnected(pi.ID.String())
	}
}

// SetMessageHandler registers a handler invoked for every inbound message stream, on both
// versions of the protocol: 1.1.0 contesta el acuse, 1.0.0 (emisores anteriores) no.
func (n *Node) SetMessageHandler(h MessageHandler) {
	n.h.SetStreamHandler(ProtocolID, func(s network.Stream) {
		defer s.Close()
		data, ok := readIncomingMessage(s)
		if ok && h != nil {
			h.OnMessage(s.Conn().RemotePeer().String(), data)
		}
	})
	n.h.SetStreamHandler(ProtocolIDAck, func(s network.Stream) {
		defer s.Close()
		data, ok := readIncomingMessage(s)
		if !ok {
			return
		}
		ack := ackRetry
		if h != nil && h.OnMessage(s.Conn().RemotePeer().String(), data) {
			ack = ackStored
		}
		_ = s.SetWriteDeadline(time.Now().Add(msgAckTimeout))
		if _, err := s.Write([]byte{ack}); err != nil {
			_ = s.Reset()
		}
	})
}

// readIncomingMessage lee un mensaje entrante hasta el EOF del emisor, **acotado**: este
// stream lo puede abrir CUALQUIER peer que sepa marcarnos —quién envía no se comprueba aquí,
// sino después en Kotlin (`ChatService.onReceived` resuelve el contacto por PeerID y descarta
// al desconocido)—, así que un `io.ReadAll` a pelo dejaba que un extraño hiciera reservar a la
// app tanta memoria como quisiera mandar. Se lee un byte de más que el tope para poder
// distinguir "justo el tope" de "se pasó": con `io.LimitReader` a secas ambos casos son
// indistinguibles y un mensaje cortado llegaría como si estuviera entero (el AES-GCM lo
// rechazaría, pero como "mensaje ilegible", no como lo que es). Si no vale, resetea el stream
// y devuelve false.
func readIncomingMessage(s network.Stream) ([]byte, bool) {
	_ = s.SetReadDeadline(time.Now().Add(msgReadTimeout))
	data, err := io.ReadAll(io.LimitReader(s, maxIncomingMessage+1))
	if err != nil && err != io.EOF {
		_ = s.Reset()
		return nil, false
	}
	if len(data) > maxIncomingMessage {
		_ = s.Reset()
		return nil, false
	}
	return data, true
}

// SendMessage dials peerID (reusing existing connections / peerstore addrs) and writes
// data on a fresh Krypta stream, half-closing so the receiver gets a clean EOF.
//
// Ofrece [ProtocolIDAck] primero: si el otro lo habla, **espera su acuse** y solo devuelve nil
// si dice que lo guardó; cualquier otra cosa (no contesta, contesta [ackRetry], se cae) es un
// error, y la app lo deja en el buzón. Con un receptor que solo habla 1.0.0, se envía como
// siempre y se da por enviado al escribirlo.
//
// [timeoutMs] acota la llamada entera: dial, negociación, escritura y espera del acuse (0 =
// [defaultSendTimeout]). Antes `NewStream` iba sobre `n.ctx`, sin plazo, y la escritura
// tampoco tenía (D-1).
func (n *Node) SendMessage(peerID string, data []byte, timeoutMs int) error {
	pid, err := peer.Decode(peerID)
	if err != nil {
		return err
	}
	dl := deadlineFrom(timeoutMs, defaultSendTimeout)
	ctx, cancel := context.WithDeadline(n.ctx, dl)
	defer cancel()
	// Las conexiones por Circuit Relay v2 son "limited" (transient). go-libp2p se niega a abrir
	// un stream sobre ellas salvo que el contexto lo permita explícitamente; sin esto espera una
	// conexión directa que (tras NAT) no llega → "context deadline exceeded".
	ctx = network.WithAllowLimitedConn(ctx, "krypta-msg")
	s, err := n.h.NewStream(ctx, pid, ProtocolIDAck, ProtocolID)
	if err != nil {
		return err
	}
	defer s.Close()
	_ = s.SetDeadline(dl)
	if _, err := s.Write(data); err != nil {
		_ = s.Reset()
		return err
	}
	if err := s.CloseWrite(); err != nil {
		return err
	}
	if s.Protocol() != ProtocolIDAck {
		return nil // receptor anterior: sin acuse, como antes
	}
	_ = s.SetReadDeadline(earliest(time.Now().Add(msgAckTimeout), dl))
	ack := make([]byte, 1)
	if _, err := io.ReadFull(s, ack); err != nil {
		_ = s.Reset()
		return fmt.Errorf("sin acuse del destinatario: %w", err)
	}
	if ack[0] != ackStored {
		return errors.New("el destinatario no pudo guardarlo")
	}
	return nil
}

// ensureDHT crea la DHT si aún no existe. No toca la red, así que el cerrojo dura poco. Sin él, el
// ciclo WAN y el latido creaban una cada uno, y la que perdía seguía viva hasta cerrar el nodo
// (E-18 de docs/AUDITORIA-2026-12-18.md; medido: hasta 12 con 16 llamadas a la vez).
func (n *Node) ensureDHT(server bool) error {
	n.dhtMu.Lock()
	defer n.dhtMu.Unlock()
	if n.dht != nil {
		return nil
	}
	if err := n.ctx.Err(); err != nil {
		return fmt.Errorf("nodo cerrado: %w", err)
	}
	mode := dht.ModeClient
	if server {
		mode = dht.ModeServer
	}
	kad, err := dht.New(n.ctx, n.h, dht.Mode(mode))
	if err != nil {
		return err
	}
	if err := kad.Bootstrap(n.ctx); err != nil {
		_ = kad.Close()
		return err
	}
	n.dht = kad
	n.disc = drouting.NewRoutingDiscovery(kad)
	return nil
}

// discovery devuelve la capa de rendezvous, o nil si todavía no hay DHT.
func (n *Node) discovery() *drouting.RoutingDiscovery {
	n.dhtMu.Lock()
	defer n.dhtMu.Unlock()
	return n.disc
}

// StartDHT initializes the Kademlia DHT and connects to the given bootstrap peers
// (newline-separated multiaddrs ending in /p2p/<id>). server=false => client mode.
// StartDHT is idempotent: it creates the DHT once and, on every call, (re)connects to the
// bootstrap peers. Call it periodically to self-heal the WAN link (e.g., Cloudflare recycles
// WebSocket connections ~every 10 min on the Free plan).
//
// [timeoutMs] acota la llamada (0 = [BootstrapDialTimeout]): cada dial dura como mucho eso y,
// si ninguno ha conectado al vencer, se devuelve error aunque queden dials en marcha (D-1).
func (n *Node) StartDHT(bootstrap string, server bool, timeoutMs int) error {
	dl := deadlineFrom(timeoutMs, BootstrapDialTimeout)
	if err := n.ensureDHT(server); err != nil {
		return err
	}

	// Multi-nodo: basta con que UN bootstrap conecte para estar en la WAN (el resto de la
	// capa ya tolera nodos caídos: el buzón deposita en el primero vivo y retira de todos).
	// Devolver el error de un solo nodo caído hacía que la app marcara "sin conexión" con
	// la mensajería funcionando por el otro nodo (visto en vivo el 17 jul 2026).
	//
	// Los dials van **en paralelo y con plazo propio** (BootstrapDialTimeout). Antes iban en
	// serie sobre n.ctx —el contexto de vida del nodo, sin plazo—, así que un nodo lento
	// retrasaba a los siguientes y el ciclo entero del `wanLoop` (reconectar → relay → buzón
	// → rendezvous) se alargaba hasta varios minutos; medido el 2 sep 2026: 37 min sin un
	// solo ciclo, con el buzón lleno y el móvil sin recoger nada. En paralelo el coste del
	// paso es el del nodo más lento, no la suma.
	//
	// Las líneas se agrupan **por PeerID** (cada nodo va dos veces en DEFAULT_BOOTSTRAP: la
	// directa y la wss/443). Un Connect por línea serían dos dials concurrentes al mismo peer,
	// y el de la wss llegaría al ranker (dial_ranker.go) sin ninguna directa contra la que
	// retrasarse. Con un solo AddrInfo por nodo, el ranker ve las dos vías y decide.
	byID := map[peer.ID]*peer.AddrInfo{}
	var ais []*peer.AddrInfo
	for _, line := range strings.Split(bootstrap, "\n") {
		line = strings.TrimSpace(line)
		if line == "" {
			continue
		}
		ai, err := peerInfo(line)
		if err != nil {
			return fmt.Errorf("bootstrap %q: %w", line, err)
		}
		if existing, ok := byID[ai.ID]; ok {
			existing.Addrs = append(existing.Addrs, ai.Addrs...)
			continue
		}
		byID[ai.ID] = ai
		ais = append(ais, ai)
	}
	// Sin bootstrap no hay nada que conectar y NO es un error: es el caso del propio nodo
	// de infra (arranca la DHT en modo servidor sin nadie a quien llamar).
	if len(ais) == 0 {
		return nil
	}

	// Cada dial en su goroutine, con su plazo. El resultado se espera hasta que UNO conecte
	// (basta para estar en la WAN) o hasta que fallen todos: así el paso cuesta lo que el
	// nodo **más rápido**, no lo que el más lento. Los dials que queden en marcha NO se
	// cancelan —se mueren solos al vencer su plazo— para que un nodo algo lento acabe
	// conectando igual y sirva en el siguiente ciclo.
	results := make(chan error, len(ais))
	for _, ai := range ais {
		go func(ai *peer.AddrInfo) {
			ctx, cancel := context.WithDeadline(n.ctx, earliest(time.Now().Add(BootstrapDialTimeout), dl))
			defer cancel()
			if err := n.connectInfra(ctx, *ai); err != nil {
				results <- fmt.Errorf("connect bootstrap %s: %w", ai.ID, err)
				return
			}
			results <- nil
		}(ai)
	}

	timer := time.NewTimer(time.Until(dl))
	defer timer.Stop()
	var lastErr error
	for range ais {
		select {
		case err := <-results:
			if err == nil {
				return nil // un bootstrap vivo = estamos en la WAN
			}
			lastErr = err
		case <-timer.C:
			// `results` tiene búfer para todos: los dials que sigan en marcha escriben y
			// terminan solos, sin que nadie los espere.
			return fmt.Errorf("bootstrap: ninguno conectó en el plazo (último error: %v)", lastErr)
		}
	}
	return lastErr
}

// ReserveRelay reserves a Circuit Relay v2 slot on EVERY relay in relayAddrs (multi-node:
// the AddrsFactory advertises one /p2p-circuit address per relay, so each reachable relay
// needs a live reservation for its address to be dialable). Returns a per-relay summary.
// This complements AutoRelay: it forces/diagnoses the reservation deterministically, so
// behind NAT the node has dialable addresses. Safe to call repeatedly (renews the slots).
//
// Desde aquí se fija también qué direcciones de relay se anuncian: las de esta lista y ninguna
// más. Va antes del rendezvous en el ciclo WAN, así que ese mismo ciclo ya anuncia las nuevas.
//
// [timeoutMs] acota la llamada entera (0 = [defaultReserveTimeout]).
func (n *Node) ReserveRelay(relayAddrs string, timeoutMs int) string {
	dl := deadlineFrom(timeoutMs, defaultReserveTimeout)
	relays := parseAddrInfos(relayAddrs)
	if len(relays) == 0 {
		return "sin relay configurado"
	}
	n.circuits.set(relays)
	// En paralelo: en serie, con tres nodos el paso costaba hasta 90 s dentro del ciclo WAN.
	parts := make([]string, len(relays))
	var wg sync.WaitGroup
	for i, ai := range relays {
		wg.Add(1)
		go func(i int, ai peer.AddrInfo) {
			defer wg.Done()
			parts[i] = n.reserveOne(ai, dl)
		}(i, ai)
	}
	wg.Wait()
	summary := strings.Join(parts, " | ")
	if pruned := n.wsPruned.Load(); pruned > 0 {
		summary += fmt.Sprintf(" | wss redundantes cerradas: %d", pruned)
	}
	return summary
}

func (n *Node) reserveOne(ai peer.AddrInfo, dl time.Time) string {
	ctx, cancel := context.WithDeadline(n.ctx, dl)
	defer cancel()
	if n.h.Network().Connectedness(ai.ID) != network.Connected {
		if err := n.connectInfra(ctx, ai); err != nil {
			return fmt.Sprintf("connect relay: %v", err)
		}
	}
	res, err := rcclient.Reserve(ctx, n.h, ai)
	if err != nil {
		return fmt.Sprintf("reserve: %v", err)
	}
	return fmt.Sprintf("OK (%d addrs, exp %s, %s)", len(res.Addrs), res.Expiration.Format("15:04:05"), n.connSummary(ai.ID))
}

// connSummary describe las conexiones abiertas con un peer por su vía ("1 conn: tcp",
// "2 conns: tcp+ws"), para que el diagnóstico de la app deje ver si alguna va por Caddy.
func (n *Node) connSummary(p peer.ID) string {
	conns := n.h.Network().ConnsToPeer(p)
	var vias []string
	for _, c := range conns {
		a := c.RemoteMultiaddr()
		switch {
		case isCircuitAddr(a):
			vias = append(vias, "relay")
		case isWebsocketAddr(a):
			vias = append(vias, "ws")
		default:
			if _, err := a.ValueForProtocol(multiaddr.P_QUIC_V1); err == nil {
				vias = append(vias, "quic")
			} else {
				vias = append(vias, "tcp")
			}
		}
	}
	if len(conns) == 1 {
		return "1 conn: " + vias[0]
	}
	return fmt.Sprintf("%d conns: %s", len(conns), strings.Join(vias, "+"))
}

// PingProbe mide la latencia RTT (ms) hasta el primer peer de addrs (típicamente el nodo
// infra, atravesando Cloudflare por wss) con el servicio ping estándar de libp2p
// (/ipfs/ping/1.0.0, activo por defecto en el nodo). Hace count pings espaciados intervalMs
// y devuelve "n=<ok>/<count> min=… p50=… p95=… max=…". Es la sonda del gate de llamadas
// (Fase 7a): un RTT móvil→CF→nodo→CF→móvil ≈ la latencia one-way de un frame de audio
// relayed A→CF→nodo→CF→B (dos travesías de Cloudflare en ambos casos).
func (n *Node) PingProbe(addrs string, count int, intervalMs int) (string, error) {
	nodes := parseAddrInfos(addrs)
	if len(nodes) == 0 {
		return "", errors.New("sin nodo configurado")
	}
	ai := nodes[0]
	budget := time.Duration(count*intervalMs)*time.Millisecond + 60*time.Second
	ctx, cancel := context.WithTimeout(n.ctx, budget)
	defer cancel()
	if n.h.Network().Connectedness(ai.ID) != network.Connected {
		if err := n.connectInfra(ctx, ai); err != nil {
			return "", fmt.Errorf("connect: %w", err)
		}
	}
	// El canal es sin buffer: el productor espera a cada lectura, así que el sleep del
	// bucle marca el ritmo (≈ un ping cada intervalMs, como frames de audio).
	ch := ping.Ping(ctx, n.h, ai.ID)
	var rtts []time.Duration
	fails := 0
	for i := 0; i < count; i++ {
		res, ok := <-ch
		if !ok {
			break
		}
		if res.Error != nil {
			fails++
		} else {
			rtts = append(rtts, res.RTT)
		}
		time.Sleep(time.Duration(intervalMs) * time.Millisecond)
	}
	if len(rtts) == 0 {
		return "", fmt.Errorf("sin respuestas (%d fallos)", fails)
	}
	sort.Slice(rtts, func(a, b int) bool { return rtts[a] < rtts[b] })
	ms := func(d time.Duration) int64 { return d.Milliseconds() }
	pct := func(p float64) time.Duration {
		i := int(p * float64(len(rtts)-1))
		return rtts[i]
	}
	return fmt.Sprintf(
		"n=%d/%d min=%dms p50=%dms p95=%dms max=%dms",
		len(rtts), count, ms(rtts[0]), ms(pct(0.5)), ms(pct(0.95)), ms(rtts[len(rtts)-1]),
	), nil
}

// --- Llamadas (Fase 7b): stream full-duplex de frames de audio E2EE ------------------

// CallProtocolID es el protocolo libp2p de los streams de llamada de Krypta.
const CallProtocolID = protocol.ID("/krypta/call/1.0.0")

// CallStream envuelve un stream libp2p con framing binario: cada frame va precedido de su
// longitud (uint16 big-endian). El payload es opaco para esta capa (viene cifrado E2EE de
// Kotlin). Es duplex: ambos lados escriben y leen frames a la vez (el transporte libp2p —
// yamux/QUIC — es fiable y ordenado, así que no hay pérdida ni reordenación de frames).
type CallStream struct {
	s   network.Stream
	r   *bufio.Reader
	wmu sync.Mutex
	// timed: la última lectura puso un plazo, y hay que quitarlo antes de leer sin él.
	timed bool
}

// --- Plazos de los medios (E-20 de docs/AUDITORIA-2026-12-18.md) ---
//
// En una llamada ya en marcha la lectura va sin plazo a propósito: si el otro teléfono
// desaparece, la conexión misma cae (QUIC por inactividad, yamux por keepalive) y la lectura
// vuelve; si solo calla, quien decide colgar es la persona. Lo que sí lleva plazo es lo que se
// espera **antes** de estar en llamada: abrir el stream y el primer frame, el hello.

// defaultOpenMediaTime acota abrir un stream de medios (dial incluido) si Kotlin no dice otra cosa.
const defaultOpenMediaTime = 20 * time.Second

// mediaWriteTimeout acota la escritura de **un** frame. Escribir solo bloquea cuando la ventana
// de control de flujo está llena, así que agotarlo es que el otro lleva todo este tiempo sin
// leer. Es variable solo para que los tests no tengan que esperarlo entero.
var mediaWriteTimeout = 30 * time.Second

// writeMedia escribe un frame con plazo. Si falla puede haber salido a medias y el stream ya no
// se puede seguir leyendo, así que se corta: las lecturas de los dos lados vuelven y la llamada
// acaba, en vez de quedarse sin voz en un sentido.
func writeMedia(s network.Stream, buf []byte) error {
	_ = s.SetWriteDeadline(time.Now().Add(mediaWriteTimeout))
	if _, err := s.Write(buf); err != nil {
		_ = s.Reset()
		return err
	}
	return nil
}

// readDeadline pone el plazo de la próxima lectura, o quita el que dejó la anterior.
func readDeadline(s network.Stream, timed *bool, timeoutMs int) {
	if timeoutMs > 0 {
		_ = s.SetReadDeadline(deadlineFrom(timeoutMs, 0))
		*timed = true
	} else if *timed {
		_ = s.SetReadDeadline(time.Time{})
		*timed = false
	}
}

// closeMedia corta con Reset y no con Close: en QUIC, Close **no suelta** una escritura
// bloqueada, y colgar con la red atascada dejaba el hilo de Kotlin esperando hasta que muriese la
// conexión (medido el 23 dic 2026; en TCP/yamux sí la suelta). Lo que quedara por enviar se
// pierde, que al colgar o apagar la cámara es lo que se quiere.
func closeMedia(s network.Stream) error { return s.Reset() }

func newCallStream(s network.Stream) *CallStream {
	return &CallStream{s: s, r: bufio.NewReaderSize(s, 4096)}
}

// RemotePeer devuelve el PeerID del otro extremo (autenticado por libp2p/Noise).
func (c *CallStream) RemotePeer() string { return c.s.Conn().RemotePeer().String() }

// WriteFrame envía un frame (≤ 65535 bytes) como una sola escritura (long. + payload).
func (c *CallStream) WriteFrame(data []byte) error {
	if len(data) > 0xFFFF {
		return fmt.Errorf("frame de %d bytes excede 64 KiB", len(data))
	}
	buf := make([]byte, 2+len(data))
	buf[0] = byte(len(data) >> 8)
	buf[1] = byte(len(data))
	copy(buf[2:], data)
	c.wmu.Lock()
	defer c.wmu.Unlock()
	return writeMedia(c.s, buf)
}

// ReadFrame bloquea hasta el siguiente frame; devuelve error al cerrarse el stream (EOF) o al
// vencer timeoutMs (0 o negativo = sin plazo). Tras un plazo vencido el stream hay que cerrarlo:
// puede haber quedado un frame a medias.
func (c *CallStream) ReadFrame(timeoutMs int) ([]byte, error) {
	readDeadline(c.s, &c.timed, timeoutMs)
	var hdr [2]byte
	if _, err := io.ReadFull(c.r, hdr[:]); err != nil {
		return nil, err
	}
	buf := make([]byte, int(hdr[0])<<8|int(hdr[1]))
	if _, err := io.ReadFull(c.r, buf); err != nil {
		return nil, err
	}
	return buf, nil
}

// Close corta el stream y suelta a quien estuviera leyendo o escribiendo; el otro extremo ve un
// error en su ReadFrame, que para él es el fin. Ver [closeMedia].
func (c *CallStream) Close() error { return closeMedia(c.s) }

// CallHandler lo implementa el lado Kotlin para recibir streams de llamada entrantes.
type CallHandler interface {
	OnCallStream(s *CallStream)
}

// SetCallHandler registra el handler de streams de llamada entrantes.
func (n *Node) SetCallHandler(h CallHandler) {
	n.h.SetStreamHandler(CallProtocolID, func(s network.Stream) {
		if h == nil {
			_ = s.Reset()
			return
		}
		h.OnCallStream(newCallStream(s))
	})
}

// OpenCallStream abre un stream de llamada hacia peerID. Igual que SendMessage, permite
// conexiones relayed ("limited"); DCUtR intentará subir a directa en paralelo.
func (n *Node) OpenCallStream(peerID string, timeoutMs int) (*CallStream, error) {
	pid, err := peer.Decode(peerID)
	if err != nil {
		return nil, err
	}
	ctx, cancel := context.WithDeadline(n.ctx, deadlineFrom(timeoutMs, defaultOpenMediaTime))
	defer cancel()
	ctx = network.WithAllowLimitedConn(ctx, "krypta-call")
	s, err := n.h.NewStream(ctx, pid, CallProtocolID)
	if err != nil {
		return nil, err
	}
	return newCallStream(s), nil
}

// --- Vídeo (Fase 7c): stream full-duplex de frames de vídeo E2EE ---------------------

// VideoProtocolID es el protocolo libp2p de los streams de vídeo (canal aparte del audio:
// si el vídeo se cae o se cierra, la voz no se ve afectada).
const VideoProtocolID = protocol.ID("/krypta/video/1.0.0")

// videoMaxFrame acota un frame de vídeo cifrado. Un keyframe H.264 a ~400 kbps ronda las
// decenas de KiB; 1 MiB da margen de sobra y corta payloads absurdos de un peer hostil.
const videoMaxFrame = 1 << 20

// VideoStream es como CallStream pero con framing uint32 (un NAL/keyframe H.264 no cabe
// en los 64 KiB del framing de audio). El payload es opaco (cifrado E2EE en Kotlin).
type VideoStream struct {
	s   network.Stream
	r   *bufio.Reader
	wmu sync.Mutex
	// timed: la última lectura puso un plazo, y hay que quitarlo antes de leer sin él.
	timed bool
}

func newVideoStream(s network.Stream) *VideoStream {
	return &VideoStream{s: s, r: bufio.NewReaderSize(s, 32*1024)}
}

// RemotePeer devuelve el PeerID del otro extremo (autenticado por libp2p/Noise).
func (v *VideoStream) RemotePeer() string { return v.s.Conn().RemotePeer().String() }

// WriteFrame envía un frame (≤ 1 MiB) como una sola escritura (long. uint32 + payload).
func (v *VideoStream) WriteFrame(data []byte) error {
	if len(data) > videoMaxFrame {
		return fmt.Errorf("frame de vídeo de %d bytes excede 1 MiB", len(data))
	}
	buf := make([]byte, 4+len(data))
	buf[0] = byte(len(data) >> 24)
	buf[1] = byte(len(data) >> 16)
	buf[2] = byte(len(data) >> 8)
	buf[3] = byte(len(data))
	copy(buf[4:], data)
	v.wmu.Lock()
	defer v.wmu.Unlock()
	return writeMedia(v.s, buf)
}

// ReadFrame bloquea hasta el siguiente frame; devuelve error al cerrarse el stream (EOF)
// o al vencer timeoutMs (0 o negativo = sin plazo), o si el otro extremo anuncia un frame por
// encima del tope.
func (v *VideoStream) ReadFrame(timeoutMs int) ([]byte, error) {
	readDeadline(v.s, &v.timed, timeoutMs)
	var hdr [4]byte
	if _, err := io.ReadFull(v.r, hdr[:]); err != nil {
		return nil, err
	}
	// Sin signo, y comparando antes de convertir: en las ABI de 32 bits un int con el bit alto
	// encendido sale negativo, pasa el tope y make provoca un panic que tumba la app (E-1).
	n := binary.BigEndian.Uint32(hdr[:])
	if n > videoMaxFrame {
		return nil, fmt.Errorf("frame de vídeo anunciado de %d bytes excede 1 MiB", n)
	}
	buf := make([]byte, n)
	if _, err := io.ReadFull(v.r, buf); err != nil {
		return nil, err
	}
	return buf, nil
}

// Close corta el stream y suelta a quien estuviera leyendo o escribiendo; el otro extremo ve un
// error en su ReadFrame, que para él es el fin. Ver [closeMedia].
func (v *VideoStream) Close() error { return closeMedia(v.s) }

// VideoHandler lo implementa el lado Kotlin para recibir streams de vídeo entrantes.
type VideoHandler interface {
	OnVideoStream(s *VideoStream)
}

// SetVideoHandler registra el handler de streams de vídeo entrantes.
func (n *Node) SetVideoHandler(h VideoHandler) {
	n.h.SetStreamHandler(VideoProtocolID, func(s network.Stream) {
		if h == nil {
			_ = s.Reset()
			return
		}
		h.OnVideoStream(newVideoStream(s))
	})
}

// OpenVideoStream abre un stream de vídeo hacia peerID (permite conexiones relayed,
// igual que las llamadas; DCUtR intentará subir a directa en paralelo).
func (n *Node) OpenVideoStream(peerID string, timeoutMs int) (*VideoStream, error) {
	pid, err := peer.Decode(peerID)
	if err != nil {
		return nil, err
	}
	ctx, cancel := context.WithDeadline(n.ctx, deadlineFrom(timeoutMs, defaultOpenMediaTime))
	defer cancel()
	ctx = network.WithAllowLimitedConn(ctx, "krypta-video")
	s, err := n.h.NewStream(ctx, pid, VideoProtocolID)
	if err != nil {
		return nil, err
	}
	return newVideoStream(s), nil
}

// --- Buzón E2EE store-and-forward (cliente; el servidor vive en infra/node) ----------
//
// Protocolo JSON por líneas sobre streams libp2p (interop v0.48 móvil ↔ v0.38 nodo):
// put = {"v":1,"to","blob"} → {"ok"}|{"err"}; get = sobres {"id","from","ts","blob"} +
// {"done":true}, y el cliente responde {"ack":[ids]} para que el nodo borre. El nodo fija
// el `from` desde la identidad del stream y solo entrega los sobres dirigidos a ella.

const (
	mbxPutProtocol = protocol.ID("/krypta/mbx/put/1.0.0")
	mbxGetProtocol = protocol.ID("/krypta/mbx/get/1.0.0")

	// v2 — depósito ciego: el buzón se direcciona por una etiqueta derivada del secreto de la
	// pareja, no por el PeerID del destinatario (docs/DISENO-buzon-ciego.md). El cliente
	// intenta siempre v2 y cae a v1 SOLO si el nodo no lo entiende todavía.
	mbxPutProtocolV2 = protocol.ID("/krypta/mbx/put/2.0.0")
	mbxGetProtocolV2 = protocol.ID("/krypta/mbx/get/2.0.0")
)

// isUnsupportedProtocol distingue "este nodo aún no habla v2" de cualquier otro fallo. Importa
// afinarlo: caer a v1 ante un error cualquiera —una cuota, un límite de ritmo— sería degradar
// la privacidad en silencio justo cuando el nodo sí sabía hacerlo bien.
func isUnsupportedProtocol(err error) bool {
	var notSupported multistream.ErrNotSupported[protocol.ID]
	return errors.As(err, &notSupported)
}

type mbxEnvelope struct {
	ID   string `json:"id"`
	From string `json:"from"`
	Ts   int64  `json:"ts"`
	Blob string `json:"blob"`
	Done bool   `json:"done,omitempty"`
	Err  string `json:"err,omitempty"`
	OK   bool   `json:"ok,omitempty"`
	// v2: de qué etiqueta viene el sobre. En v2 no hay `from` —el nodo ya no sabe quién
	// depositó— y es la etiqueta la que le dice al cliente de qué contacto se trata.
	Label string `json:"label,omitempty"`
}

// MailboxHandler is implemented on the Kotlin side to receive messages fetched from the
// mailbox. `id` is the envelope id (used for client-side dedup on redelivery) and `ts`
// the deposit time (unix millis). It must process the message SYNCHRONOUSLY and return
// true only once it is safely persisted: only handled envelopes get ack'd (deleted) at
// the node — the rest are redelivered on the next fetch, so a crash or a failed write
// mid-batch no longer loses messages/chunks.
type MailboxHandler interface {
	// `from` viene relleno en v1 (el nodo lo fija desde la identidad del stream) y `label` en
	// v2 (depósito ciego, donde el nodo no sabe quién depositó). Nunca los dos: el cliente
	// resuelve el contacto por el que venga.
	OnMailboxMessage(id string, from string, label string, ts int64, data []byte) bool
}

// SetMailboxHandler registers the handler that MailboxFetch delivers messages to.
func (n *Node) SetMailboxHandler(h MailboxHandler) { n.mailboxHandler = h }

// connectNode conecta (si hace falta) con un nodo concreto.
func (n *Node) connectNode(ctx context.Context, ai peer.AddrInfo) error {
	if n.h.Network().Connectedness(ai.ID) != network.Connected {
		if err := n.connectInfra(ctx, ai); err != nil {
			return fmt.Errorf("connect buzón: %w", err)
		}
	}
	return nil
}

// MailboxPut deposita un blob (ya cifrado E2EE) para `to` en el buzón, para entrega
// offline. Multi-nodo: prueba los nodos EN ORDEN y deposita en el primero que acepte
// (failover); como todo cliente retira de TODOS los nodos (MailboxFetch), da igual en
// cuál aterrice. Devuelve error solo si ninguno lo aceptó.
//
// [timeoutMs] acota la llamada entera (0 = [defaultMailboxPutTime]). El plazo que queda se
// reparte entre los nodos que faltan, para que un nodo colgado no se coma el de los demás.
func (n *Node) MailboxPut(mailboxAddrs string, to string, label string, data []byte, timeoutMs int) error {
	nodes := parseAddrInfos(mailboxAddrs)
	if len(nodes) == 0 {
		return errors.New("sin nodo de buzón configurado")
	}
	dl := deadlineFrom(timeoutMs, defaultMailboxPutTime)
	var errs []string
	for i, ai := range nodes {
		left := time.Until(dl)
		if left <= 0 {
			errs = append(errs, fmt.Sprintf("%s: sin tiempo", shortID(ai.ID)))
			continue
		}
		nodeDl := time.Now().Add(left / time.Duration(len(nodes)-i))
		err := n.putTo(ai, to, label, data, nodeDl)
		if err == nil {
			return nil
		}
		errs = append(errs, fmt.Sprintf("%s: %v", shortID(ai.ID), err))
	}
	return errors.New("buzón: " + strings.Join(errs, "; "))
}

// putTo deposita en UN nodo: primero a ciegas (v2) y, solo si ese nodo todavía no entiende el
// protocolo, por el camino antiguo. Cualquier otro error —cuota, ritmo, red— se propaga tal
// cual: caer a v1 ante un fallo cualquiera sería renunciar a la privacidad en silencio.
func (n *Node) putTo(ai peer.AddrInfo, to, label string, data []byte, dl time.Time) error {
	if label != "" {
		err := n.mailboxPutBlindTo(ai, label, data, dl)
		if err == nil || !isUnsupportedProtocol(err) {
			return err
		}
	}
	return n.mailboxPutTo(ai, to, data, dl)
}

// mailboxPutBlindTo deposita bajo una etiqueta (v2): el nodo no llega a saber para quién es.
func (n *Node) mailboxPutBlindTo(ai peer.AddrInfo, label string, data []byte, dl time.Time) error {
	ctx, cancel := context.WithDeadline(n.ctx, dl)
	defer cancel()
	if err := n.connectNode(ctx, ai); err != nil {
		return err
	}
	s, err := n.h.NewStream(ctx, ai.ID, mbxPutProtocolV2)
	if err != nil {
		return err
	}
	defer s.Close()
	_ = s.SetDeadline(dl)
	req, err := json.Marshal(map[string]any{
		"v":     2,
		"label": label,
		"blob":  base64.StdEncoding.EncodeToString(data),
	})
	if err != nil {
		return err
	}
	if _, err := fmt.Fprintf(s, "%s\n", req); err != nil {
		return err
	}
	_ = s.CloseWrite()
	line, err := bufio.NewReader(io.LimitReader(s, 8<<10)).ReadBytes('\n')
	if err != nil && len(line) == 0 {
		return fmt.Errorf("buzón sin respuesta: %w", err)
	}
	var resp mbxEnvelope
	if err := json.Unmarshal(line, &resp); err != nil {
		return fmt.Errorf("respuesta del buzón ilegible: %w", err)
	}
	if resp.Err != "" {
		return errors.New("buzón: " + resp.Err)
	}
	return nil
}

func (n *Node) mailboxPutTo(ai peer.AddrInfo, to string, data []byte, dl time.Time) error {
	ctx, cancel := context.WithDeadline(n.ctx, dl)
	defer cancel()
	if err := n.connectNode(ctx, ai); err != nil {
		return err
	}
	s, err := n.h.NewStream(ctx, ai.ID, mbxPutProtocol)
	if err != nil {
		return err
	}
	defer s.Close()
	_ = s.SetDeadline(dl)
	req, err := json.Marshal(map[string]any{
		"v":    1,
		"to":   to,
		"blob": base64.StdEncoding.EncodeToString(data),
	})
	if err != nil {
		return err
	}
	if _, err := fmt.Fprintf(s, "%s\n", req); err != nil {
		return err
	}
	_ = s.CloseWrite()
	line, err := bufio.NewReader(io.LimitReader(s, 8<<10)).ReadBytes('\n')
	if err != nil && len(line) == 0 {
		return fmt.Errorf("buzón sin respuesta: %w", err)
	}
	var resp mbxEnvelope
	if err := json.Unmarshal(line, &resp); err != nil {
		return fmt.Errorf("respuesta del buzón ilegible: %w", err)
	}
	if resp.Err != "" {
		return errors.New("buzón: " + resp.Err)
	}
	return nil
}

// MailboxFetch retira los mensajes pendientes del buzón propio (autenticado por la
// identidad libp2p del stream), los entrega uno a uno al MailboxHandler registrado y
// ack'ea al nodo para que los borre. Multi-nodo: retira de TODOS los nodos alcanzables
// (un depósito puede haber aterrizado en cualquiera, según qué nodo viera el emisor);
// devuelve el total y error solo si TODOS fallaron.
//
// [timeoutMs] acota la llamada entera (0 = [defaultMailboxFetchTTL]), y es lo que hace
// cumplir los plazos del ciclo WAN y del latido (D-1): conectar, leer la lista y **procesar**
// los sobres. Se procesan hasta el plazo menos [mbxAckReserve] y se acusa solo lo procesado;
// el resto se queda en el nodo para la siguiente retirada, como ante un corte.
func (n *Node) MailboxFetch(mailboxAddrs string, labelsHex string, timeoutMs int) (int, error) {
	nodes := parseAddrInfos(mailboxAddrs)
	if len(nodes) == 0 {
		return 0, errors.New("sin nodo de buzón configurado")
	}
	dl := deadlineFrom(timeoutMs, defaultMailboxFetchTTL)
	labels := splitLines(labelsHex)
	// En paralelo: cada nodo ya tenía su plazo de 60 s, pero en serie el paso podía costar
	// hasta 180 s con tres nodos — y este es justo el paso que entrega los mensajes.
	total := 0
	var errs []string
	var (
		mu sync.Mutex
		wg sync.WaitGroup
	)
	for _, ai := range nodes {
		wg.Add(1)
		go func(ai peer.AddrInfo) {
			defer wg.Done()
			// Durante la transición se retira por las DOS vías: v1 por el PeerID propio (donde
			// sigue depositando quien no haya actualizado) y v2 por las etiquetas. Sin esto,
			// el correo de un contacto con la versión anterior se quedaría sin recoger.
			got, err := n.mailboxFetchFrom(ai, dl)
			// Por lotes: el nodo atiende como mucho [mbxMaxLabels] por petición y descarta el
			// resto sin decirlo (E-18).
			gotBlind := 0
			var errBlind error
			for batch := range slices.Chunk(labels, mbxMaxLabels) {
				g, e := n.mailboxFetchBlindFrom(ai, batch, dl)
				gotBlind += g
				if errBlind = e; e != nil {
					break // el resto, a la siguiente retirada
				}
			}
			mu.Lock()
			defer mu.Unlock()
			total += got + gotBlind
			// El nodo cuenta como bueno si **alguna** vía funcionó. Ojo con el matiz que costó
			// un test: sin etiquetas, la vía ciega no falla, simplemente no hace nada — y si se
			// tomara ese "sin error" por un éxito, un nodo caído del todo pasaría por sano.
			okV1 := err == nil
			okV2 := len(labels) > 0 && errBlind == nil
			if !okV1 && !okV2 {
				errs = append(errs, fmt.Sprintf("%s: %v", shortID(ai.ID), err))
			}
		}(ai)
	}
	wg.Wait()
	if len(errs) == len(nodes) {
		return total, errors.New("buzón: " + strings.Join(errs, "; "))
	}
	return total, nil
}

// mbxProcessBy es la hora hasta la que se procesan sobres: el límite menos la reserva para el
// ack, que nunca se come más de una cuarta parte de lo que queda (con plazos cortos).
func mbxProcessBy(dl time.Time) time.Time {
	reserve := mbxAckReserve
	if left := time.Until(dl); left/4 < reserve {
		reserve = left / 4
	}
	return dl.Add(-reserve)
}

func (n *Node) mailboxFetchFrom(ai peer.AddrInfo, dl time.Time) (int, error) {
	ctx, cancel := context.WithDeadline(n.ctx, dl)
	defer cancel()
	if err := n.connectNode(ctx, ai); err != nil {
		return 0, err
	}
	s, err := n.h.NewStream(ctx, ai.ID, mbxGetProtocol)
	if err != nil {
		return 0, err
	}
	defer s.Close()
	processBy := mbxProcessBy(dl)
	// La lista se lee como mucho hasta `processBy` (antes no tenía plazo: un nodo que no
	// mandara nunca el `done` dejaba la retirada colgada), y el ack se escribe hasta `dl`.
	_ = s.SetReadDeadline(processBy)
	_ = s.SetWriteDeadline(dl)
	// Buffer de tamaño fijo + ReadSlice (y no ReadBytes, que crece sin límite): un nodo que
	// no mandara nunca el '\n' hacía que el buffer creciera hasta donde él quisiera escribir.
	// Aquí el interlocutor es un nodo de la propia lista de bootstrap, no un peer cualquiera,
	// pero el coste de acotarlo es nulo. Lo no leído queda sin ack'ear en el nodo y se
	// reentrega en la próxima retirada, que es el comportamiento de siempre ante un corte.
	r := bufio.NewReaderSize(s, mbxMaxLine)
	var envs []mbxEnvelope
	for {
		// OJO: `line` solo es válido hasta la siguiente lectura. Se consume aquí mismo con
		// json.Unmarshal, que copia las cadenas al struct, así que `envs` no apunta al buffer.
		line, err := r.ReadSlice('\n')
		if errors.Is(err, bufio.ErrBufferFull) {
			_ = s.Reset()
			return 0, fmt.Errorf("buzón: sobre de más de %d KiB, se corta", mbxMaxLine>>10)
		}
		if err != nil {
			return 0, fmt.Errorf("buzón interrumpido: %w", err)
		}
		var env mbxEnvelope
		if err := json.Unmarshal(line, &env); err != nil {
			return 0, fmt.Errorf("sobre ilegible: %w", err)
		}
		if env.Done {
			break
		}
		envs = append(envs, env)
	}
	// Entregar al handler antes del ack, y ack'ear SOLO lo que el handler confirme
	// persistido: lo no confirmado queda en el nodo y se reentrega en el próximo fetch
	// (el cliente deduplica por id). Un blob con base64 corrupto sí se ack'ea: no hay
	// nada que persistir y reentregarlo sería un bucle envenenado.
	ids := make([]string, 0, len(envs))
	for _, env := range envs {
		if time.Now().After(processBy) {
			break // lo que queda, a la siguiente retirada (D-1)
		}
		data, err := base64.StdEncoding.DecodeString(env.Blob)
		if err != nil {
			ids = append(ids, env.ID)
			continue
		}
		if handleMailboxEnvelope(n.mailboxHandler, env.ID, env.From, "", env.Ts, data) {
			ids = append(ids, env.ID)
		}
	}
	ack, err := json.Marshal(map[string][]string{"ack": ids})
	if err != nil {
		return len(ids), err
	}
	if _, err := fmt.Fprintf(s, "%s\n", ack); err != nil {
		return len(ids), err
	}
	_ = s.CloseWrite()
	return len(ids), nil
}

// splitLines parte una lista separada por saltos de línea, descartando lo vacío. Es el mismo
// convenio que ya se usa para los multiaddr de bootstrap.
func splitLines(s string) []string {
	var out []string
	for _, line := range strings.Split(s, "\n") {
		if line = strings.TrimSpace(line); line != "" {
			out = append(out, line)
		}
	}
	return out
}

// mailboxFetchBlindFrom retira de UN nodo por etiquetas (v2). Devuelve 0 sin error si no hay
// etiquetas que pedir, y el error de negociación si ese nodo aún no habla v2.
func (n *Node) mailboxFetchBlindFrom(ai peer.AddrInfo, labels []string, dl time.Time) (int, error) {
	if len(labels) == 0 {
		return 0, nil
	}
	ctx, cancel := context.WithDeadline(n.ctx, dl)
	defer cancel()
	if err := n.connectNode(ctx, ai); err != nil {
		return 0, err
	}
	s, err := n.h.NewStream(ctx, ai.ID, mbxGetProtocolV2)
	if err != nil {
		return 0, err
	}
	defer s.Close()
	processBy := mbxProcessBy(dl)
	_ = s.SetReadDeadline(processBy)
	_ = s.SetWriteDeadline(dl)
	req, err := json.Marshal(map[string]any{"v": 2, "labels": labels})
	if err != nil {
		return 0, err
	}
	if _, err := fmt.Fprintf(s, "%s\n", req); err != nil {
		return 0, err
	}

	r := bufio.NewReaderSize(s, mbxMaxLine)
	var envs []mbxEnvelope
	for {
		line, err := r.ReadSlice('\n')
		if errors.Is(err, bufio.ErrBufferFull) {
			_ = s.Reset()
			return 0, fmt.Errorf("buzón: sobre de más de %d KiB, se corta", mbxMaxLine>>10)
		}
		if err != nil {
			return 0, fmt.Errorf("buzón interrumpido: %w", err)
		}
		var env mbxEnvelope
		if err := json.Unmarshal(line, &env); err != nil {
			return 0, fmt.Errorf("sobre ilegible: %w", err)
		}
		if env.Done {
			break
		}
		envs = append(envs, env)
	}

	// Mismo ack-tras-persistir que en v1, pero el ack va agrupado por etiqueta: en v2 el nodo
	// no sabe cuál es "el buzón de este cliente", así que hay que decirle de dónde borrar.
	acked := map[string][]string{}
	count := 0
	for _, env := range envs {
		if time.Now().After(processBy) {
			break // lo que queda, a la siguiente retirada (D-1)
		}
		data, err := base64.StdEncoding.DecodeString(env.Blob)
		if err != nil {
			acked[env.Label] = append(acked[env.Label], env.ID) // basura: borrarla, no reintentarla
			continue
		}
		if handleMailboxEnvelope(n.mailboxHandler, env.ID, "", env.Label, env.Ts, data) {
			acked[env.Label] = append(acked[env.Label], env.ID)
			count++
		}
	}
	ack, err := json.Marshal(map[string]any{"ack": acked})
	if err != nil {
		return count, err
	}
	if _, err := fmt.Fprintf(s, "%s\n", ack); err != nil {
		return count, err
	}
	_ = s.CloseWrite()
	return count, nil
}

// handleMailboxEnvelope llama al handler protegiéndose de panics: una excepción del lado
// Kotlin dentro del callback gomobile aflora aquí como panic y debe contar como "no
// persistido" (→ sin ack, el nodo reentrega), no tumbar el fetch entero.
func handleMailboxEnvelope(h MailboxHandler, id, from, label string, ts int64, data []byte) (ok bool) {
	if h == nil {
		return false
	}
	defer func() {
		if r := recover(); r != nil {
			ok = false
		}
	}()
	return h.OnMailboxMessage(id, from, label, ts, data)
}

// --- Wake (aviso de buzón; el servidor vive integrado en infra/node) -----------------

const (
	wakeProtocol   = protocol.ID("/krypta/wake/1.0.0")
	wakeProtocolV2 = protocol.ID("/krypta/wake/2.0.0")
)

// WakeHandler is implemented on the Kotlin side. OnWake fires when the node signals
// there is mail in our mailbox — and also right after each (re)connection of the wake
// stream, so any notice lost while disconnected is covered by an immediate fetch.
type WakeHandler interface {
	OnWake()
}

// StartWake keeps a lightweight wake stream to EVERY node in wakeAddrs (multi-node: a
// deposit can land on any of them, and each node only notifies its own mailbox), auto-
// reconnecting (Cloudflare Free recycles WebSockets ~every 10 min; the node sends
// keepalives every ~50 s against the ~100 s idle cut). Idempotent: a second call while
// running is a no-op, unless the labels or the nodes changed.
//
// El nodo admite una suscripción por peer, con [mbxMaxLabels] como mucho: si hay más, se piden las
// primeras (la app pone delante las que reciben depósitos ahora). Lo de las demás llega igual, en la
// retirada del ciclo WAN.
func (n *Node) StartWake(wakeAddrs string, labelsHex string, h WakeHandler) {
	n.wakeMu.Lock()
	defer n.wakeMu.Unlock()
	labels := splitLines(labelsHex)
	if len(labels) > mbxMaxLabels {
		labels = labels[:mbxMaxLabels]
	}
	// Con etiquetas hay un motivo nuevo para reiniciar: rotan cada semana y cambian al añadir
	// un contacto. Si el conjunto cambió, la suscripción vieja está pidiendo avisos de buzones
	// que ya no son los suyos, así que se rehace. Si no cambió, sigue siendo idempotente. Lo mismo
	// si cambiaron los nodos: mirando solo las etiquetas, tras cambiar de nodo en Ajustes el aviso se
	// quedaba en el viejo hasta que rotaran (E-18).
	if n.wakeCancel != nil {
		if n.wakeNodes == wakeAddrs && sameLabels(n.wakeLabels, labels) {
			return
		}
		n.wakeCancel()
		n.wakeCancel = nil
	}
	// Parsear ANTES de marcar el wake como arrancado. Antes se guardaba wakeCancel y solo
	// después se miraba la lista: si StartWake llegaba sin nodos (host aún sin arrancar, o
	// pref de bootstrap todavía vacía), quedaba "arrancado" con **cero** streams y el guard
	// de arriba impedía reintentarlo para siempre — sin push, solo sondeo.
	nodes := parseAddrInfos(wakeAddrs)
	if len(nodes) == 0 {
		return
	}
	ctx, cancel := context.WithCancel(n.ctx)
	n.wakeCancel = cancel
	n.wakeLabels = labels
	n.wakeNodes = wakeAddrs
	for _, ai := range nodes {
		go n.wakeLoop(ctx, ai, labels, h)
	}
}

// sameLabels compara dos conjuntos de etiquetas sin importar el orden.
func sameLabels(a, b []string) bool {
	if len(a) != len(b) {
		return false
	}
	seen := make(map[string]int, len(a))
	for _, x := range a {
		seen[x]++
	}
	for _, x := range b {
		seen[x]--
		if seen[x] < 0 {
			return false
		}
	}
	return true
}

// StopWake tears the wake stream down (e.g., WAN disabled).
func (n *Node) StopWake() {
	n.wakeMu.Lock()
	defer n.wakeMu.Unlock()
	if n.wakeCancel != nil {
		n.wakeCancel()
		n.wakeCancel = nil
	}
}

// WakeOnline reports whether at least one wake stream is currently open. When true,
// deposits (to that node) are pushed instantly, so the client can relax its WAN polling
// loop (battery). False during the reconnect backoff or when wake isn't running.
func (n *Node) WakeOnline() bool {
	n.wakeMu.Lock()
	defer n.wakeMu.Unlock()
	return n.wakeStreams > 0
}

// addWakeOnline suma/resta streams de wake vivos (multi-nodo: uno por nodo).
func (n *Node) addWakeOnline(delta int) {
	n.wakeMu.Lock()
	n.wakeStreams += delta
	n.wakeMu.Unlock()
}

func (n *Node) wakeLoop(ctx context.Context, ai peer.AddrInfo, labels []string, h WakeHandler) {
	for ctx.Err() == nil {
		_ = n.wakeSession(ctx, ai, labels, h)
		select {
		case <-ctx.Done():
			return
		case <-time.After(5 * time.Second): // backoff antes de reintentar
		}
	}
}

// wakeSession abre el stream de wake hacia un nodo y lo lee hasta que muera.
func (n *Node) wakeSession(ctx context.Context, ai peer.AddrInfo, labels []string, h WakeHandler) error {
	dialCtx, cancelDial := context.WithTimeout(ctx, 30*time.Second)
	if err := n.connectNode(dialCtx, ai); err != nil {
		cancelDial()
		return err
	}
	// Con depósito ciego el nodo no sabe de quién es cada buzón, así que el aviso hay que
	// pedirlo por etiquetas. Si este nodo aún no habla v2, se usa el wake de siempre: seguirá
	// avisando de lo depositado en v1, que es lo único que le llegará.
	s, err := n.openWakeStream(dialCtx, ai, labels)
	cancelDial()
	if err != nil {
		return err
	}
	// Cuenta este stream como online mientras viva (el bucle WAN del cliente lo consulta).
	n.addWakeOnline(1)
	defer n.addWakeOnline(-1)
	// Al cancelar el contexto, resetea el stream para desbloquear el Read.
	sctx, cancelSession := context.WithCancel(ctx)
	defer cancelSession()
	go func() {
		<-sctx.Done()
		_ = s.Reset()
	}()

	// (Re)conectados: retirar una vez, por si hubo avisos durante la desconexión.
	h.OnWake()

	// Igual que en el buzón: buffer fijo + ReadSlice. Una línea que se pase (o un nodo que no
	// mande nunca el '\n') termina la sesión con error, y el bucle de arriba reconecta a los
	// 5 s en vez de quedarse acumulando memoria.
	r := bufio.NewReaderSize(s, wakeMaxLine)
	for {
		_ = s.SetReadDeadline(time.Now().Add(wakeSilence))
		line, err := r.ReadSlice('\n')
		if err != nil {
			return err
		}
		var msg struct {
			Wake bool `json:"wake"`
		}
		if json.Unmarshal(line, &msg) == nil && msg.Wake {
			h.OnWake()
		}
	}
}

// openWakeStream abre la suscripción de aviso: v2 con etiquetas si se puede, v1 si no.
func (n *Node) openWakeStream(ctx context.Context, ai peer.AddrInfo, labels []string) (network.Stream, error) {
	if len(labels) > 0 {
		s, err := n.h.NewStream(ctx, ai.ID, wakeProtocolV2)
		if err == nil {
			req, mErr := json.Marshal(map[string]any{"v": 2, "labels": labels})
			if mErr == nil {
				if dl, ok := ctx.Deadline(); ok {
					_ = s.SetWriteDeadline(dl)
				}
				if _, wErr := fmt.Fprintf(s, "%s\n", req); wErr == nil {
					return s, nil
				}
			}
			_ = s.Reset()
		} else if !isUnsupportedProtocol(err) {
			return nil, err
		}
	}
	return n.h.NewStream(ctx, ai.ID, wakeProtocol)
}

// AdvertiseTimeout acota una publicación de rendezvous en la DHT.
const AdvertiseTimeout = 30 * time.Second

// Advertise publica el rendezvous (el HKDF del día, en hex, que pasa el llamante) en la DHT
// **una sola vez**.
//
// Antes usaba dutil.Advertise, que NO es una publicación puntual: lanza una goroutine que
// re-anuncia en bucle hasta que muere su contexto — y el contexto que recibía era n.ctx, el
// de la vida del nodo. Como el bucle WAN de Kotlin llama aquí una vez por contacto y por
// ciclo (cada 30–180 s), cada llamada dejaba una goroutine viva para siempre: miles al día,
// tráfico de `Provide` creciendo sin techo y, lo peor, **el rendezvous de días pasados se
// seguía publicando indefinidamente**, que es justo lo que la rotación diaria
// (HKDF(secreto, fecha)) existe para impedir — un observador de la DHT veía acumularse
// claves simultáneas del mismo PeerID y podía correlacionarlas a largo plazo.
//
// El re-anuncio periódico no se pierde: lo hace el propio bucle WAN, que ya vuelve a llamar
// aquí en cada ciclo y además rota la clave al cambiar el día.
//
// [timeoutMs] acota la llamada (0 = [AdvertiseTimeout]).
func (n *Node) Advertise(rendezvous string, timeoutMs int) {
	disc := n.discovery()
	if disc == nil {
		return // sin DHT todavía (LAN-only o antes de StartDHT): nada que publicar
	}
	ctx, cancel := context.WithDeadline(n.ctx, deadlineFrom(timeoutMs, AdvertiseTimeout))
	defer cancel()
	_, _ = disc.Advertise(ctx, rendezvous)
}

// FindPeers looks up peers advertising under rendezvous,
// connects to each (best effort, so SendMessage can reuse the connection), and returns
// their peer IDs (one per line), excluding self. Anyone can advertise under a key it has seen, so
// both this Connect and the dials of the DHT query itself go through the gater (E-15).
//
// [timeoutMs] acota la llamada entera, conexiones incluidas (0 = [defaultFindTimeout]).
func (n *Node) FindPeers(rendezvous string, timeoutMs int) (string, error) {
	disc := n.discovery()
	if disc == nil {
		return "", errors.New("sin DHT todavía")
	}
	ctx, cancel := context.WithDeadline(n.ctx, deadlineFrom(timeoutMs, defaultFindTimeout))
	defer cancel()
	ch, err := disc.FindPeers(ctx, rendezvous)
	if err != nil {
		return "", err
	}
	var found []string
	seen := map[peer.ID]bool{}
	for ai := range ch {
		if ai.ID == n.h.ID() || ai.ID == "" || seen[ai.ID] {
			continue // la DHT puede devolver el mismo peer en varias respuestas
		}
		seen[ai.ID] = true
		if len(ai.Addrs) > 0 {
			_ = n.h.Connect(ctx, ai)
		}
		found = append(found, ai.ID.String())
	}
	return strings.Join(found, "\n"), nil
}

// PeerID returns the node's libp2p peer identity (derived from its public key).
func (n *Node) PeerID() string { return n.h.ID().String() }

// ListenAddrs returns the node's full multiaddrs (with /p2p/<id>), newline-separated.
func (n *Node) ListenAddrs() string {
	var out []string
	for _, a := range n.h.Addrs() {
		out = append(out, a.String()+"/p2p/"+n.h.ID().String())
	}
	return strings.Join(out, "\n")
}

// Close shuts the DHT and host down and releases sockets.
func (n *Node) Close() error {
	if n.cancel != nil {
		n.cancel()
	}
	n.dhtMu.Lock()
	kad := n.dht
	n.dhtMu.Unlock()
	if kad != nil {
		_ = kad.Close()
	}
	return n.h.Close()
}

func peerInfo(maddr string) (*peer.AddrInfo, error) {
	ma, err := multiaddr.NewMultiaddr(maddr)
	if err != nil {
		return nil, err
	}
	return peer.AddrInfoFromP2pAddr(ma)
}
