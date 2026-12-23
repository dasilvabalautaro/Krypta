package bridge

import (
	"fmt"
	"net"
	"testing"
	"time"

	"github.com/libp2p/go-libp2p"
	"github.com/libp2p/go-libp2p/core/network"
	"github.com/libp2p/go-libp2p/core/peer"
	"github.com/libp2p/go-libp2p/core/protocol"
)

// Tests de E-20 (docs/AUDITORIA-2026-12-18.md): ninguna espera de una llamada puede quedarse
// colgada por lo que haga, o deje de hacer, el otro extremo. Se prueban por TCP y por QUIC porque
// no se portan igual: Close solo suelta una escritura bloqueada en el primero.

// mediaStream es lo que comparten CallStream y VideoStream.
type mediaStream interface {
	WriteFrame([]byte) error
	ReadFrame(int) ([]byte, error)
	Close() error
}

// forEachMedia corre el test contra un par que atiende cada stream con `handler`.
func forEachMedia(t *testing.T, handler func(network.Stream), run func(t *testing.T, s mediaStream)) {
	for name, listen := range map[string]string{
		"tcp":  "/ip4/127.0.0.1/tcp/0",
		"quic": "/ip4/127.0.0.1/udp/0/quic-v1",
	} {
		for _, proto := range []protocol.ID{CallProtocolID, VideoProtocolID} {
			t.Run(name+string(proto), func(t *testing.T) {
				h, err := libp2p.New(libp2p.ListenAddrStrings(listen))
				if err != nil {
					t.Fatalf("host: %v", err)
				}
				t.Cleanup(func() { _ = h.Close() })
				h.SetStreamHandler(proto, handler)
				n := newBridgeNode(t)
				if err := n.StartDHT(h.Addrs()[0].String()+"/p2p/"+h.ID().String(), false, 0); err != nil {
					t.Fatalf("connect: %v", err)
				}
				var s mediaStream
				if proto == CallProtocolID {
					s, err = n.OpenCallStream(h.ID().String(), 0)
				} else {
					s, err = n.OpenVideoStream(h.ID().String(), 0)
				}
				if err != nil {
					t.Fatalf("open: %v", err)
				}
				t.Cleanup(func() { _ = s.Close() })
				if err := s.WriteFrame([]byte("hello")); err != nil {
					t.Fatalf("hello: %v", err)
				}
				run(t, s)
			})
		}
	}
}

// mute acepta el stream y ni lee ni escribe.
func mute(s network.Stream) {}

// floodUntilError escribe hasta que falla: llena la ventana y se queda bloqueada.
func floodUntilError(s mediaStream) <-chan error {
	out := make(chan error, 1)
	go func() {
		buf := make([]byte, 60_000)
		for {
			if err := s.WriteFrame(buf); err != nil {
				out <- err
				return
			}
		}
	}()
	return out
}

func waitErr(t *testing.T, ch <-chan error, within time.Duration, what string) {
	t.Helper()
	select {
	case err := <-ch:
		if err == nil {
			t.Fatalf("%s volvió sin error", what)
		}
	case <-time.After(within):
		t.Fatalf("%s sigue colgada tras %v", what, within)
	}
}

func readAsync(s mediaStream, timeoutMs int) <-chan error {
	out := make(chan error, 1)
	go func() { _, err := s.ReadFrame(timeoutMs); out <- err }()
	return out
}

func TestMediaReadFrameCumpleSuPlazo(t *testing.T) {
	forEachMedia(t, mute, func(t *testing.T, s mediaStream) {
		waitErr(t, readAsync(s, 500), 500*time.Millisecond+deadlineSlack, "la lectura")
	})
}

// El plazo es de una lectura: el del hello no puede cortar la llamada que viene después.
func TestMediaElPlazoDelHelloNoSeHereda(t *testing.T) {
	hablador := func(s network.Stream) {
		_, _ = s.Write([]byte{0, 0}) // audio: frame vacío. Vídeo: media cabecera…
		if s.Protocol() == VideoProtocolID {
			_, _ = s.Write([]byte{0, 0}) // …y la otra media
		}
		time.Sleep(time.Second)
		if s.Protocol() == VideoProtocolID {
			_, _ = s.Write([]byte{0, 0})
		}
		_, _ = s.Write([]byte{0, 1, 0x7F})
	}
	forEachMedia(t, hablador, func(t *testing.T, s mediaStream) {
		if _, err := s.ReadFrame(500); err != nil {
			t.Fatalf("hello: %v", err)
		}
		got, err := s.ReadFrame(0)
		if err != nil || len(got) != 1 || got[0] != 0x7F {
			t.Fatalf("frame posterior al plazo del hello: %v, err = %v", got, err)
		}
	})
}

// Colgar suelta las dos direcciones, también con la ventana llena.
func TestMediaCloseSueltaLecturaYEscritura(t *testing.T) {
	forEachMedia(t, mute, func(t *testing.T, s mediaStream) {
		rd, wr := readAsync(s, 0), floodUntilError(s)
		time.Sleep(time.Second)
		select {
		case err := <-wr:
			t.Fatalf("la escritura tenía que estar bloqueada y volvió: %v", err)
		default:
		}
		_ = s.Close()
		waitErr(t, rd, 2*time.Second, "la lectura")
		waitErr(t, wr, 2*time.Second, "la escritura")
	})
}

// Si el otro deja de leer, la escritura se rinde y corta el stream: la lectura también vuelve, y
// con ella acaba la llamada.
func TestMediaEscrituraAtascadaCortaElStream(t *testing.T) {
	old := mediaWriteTimeout
	mediaWriteTimeout = 700 * time.Millisecond
	t.Cleanup(func() { mediaWriteTimeout = old })
	forEachMedia(t, mute, func(t *testing.T, s mediaStream) {
		rd, wr := readAsync(s, 0), floodUntilError(s)
		waitErr(t, wr, 5*time.Second, "la escritura")
		waitErr(t, rd, 2*time.Second, "la lectura")
	})
}

// Un destino que acepta la conexión TCP y no dice nada: abrir vuelve en el plazo pedido.
func TestOpenMediaCumpleSuPlazo(t *testing.T) {
	l, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer l.Close()
	id, err := GenerateIdentity()
	if err != nil {
		t.Fatal(err)
	}
	other, err := NewNodeWithIdentity(id, "")
	if err != nil {
		t.Fatal(err)
	}
	pid := other.PeerID()
	_ = other.Close()

	n := newBridgeNode(t)
	ai, err := peer.AddrInfoFromString(fmt.Sprintf("/ip4/127.0.0.1/tcp/%d/p2p/%s", l.Addr().(*net.TCPAddr).Port, pid))
	if err != nil {
		t.Fatal(err)
	}
	n.h.Peerstore().AddAddrs(ai.ID, ai.Addrs, time.Hour)
	n.SetAllowedPeers(pid)
	for name, open := range map[string]func() error{
		"audio": func() error { _, err := n.OpenCallStream(pid, 1000); return err },
		"vídeo": func() error { _, err := n.OpenVideoStream(pid, 1000); return err },
	} {
		start := time.Now()
		if err := open(); err == nil {
			t.Fatalf("%s: abrir contra un destino mudo tiene que fallar", name)
		}
		// Sin mirar el mínimo, un rechazo inmediato (p. ej. del filtro) pasaría por plazo cumplido.
		if d := time.Since(start); d < 500*time.Millisecond && name == "audio" || d > time.Second+deadlineSlack {
			t.Fatalf("%s: tardó %v con un plazo de 1 s", name, d)
		}
	}
}
