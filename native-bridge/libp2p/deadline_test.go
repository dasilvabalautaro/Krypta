package bridge

import (
	"bufio"
	"encoding/base64"
	"encoding/json"
	"fmt"
	"sync"
	"testing"
	"time"

	"github.com/libp2p/go-libp2p"
	"github.com/libp2p/go-libp2p/core/network"
)

// Tests de D-1 (docs/AUDITORIA-2026-12-14.md): los plazos de Kotlin no cortan una llamada al
// puente, así que cada llamada que bloquea tiene que volver **por sí sola** dentro del plazo
// que recibe. Cada test mide el tiempo de reloj real de la llamada.

// margen de tolerancia sobre el plazo pedido (planificador, CI lento).
const deadlineSlack = 1500 * time.Millisecond

// startSilentMailbox levanta un buzón que acepta la retirada, manda `envs` sobres y, si
// `done` es false, **no manda nunca** el `{"done":true}` ni lee el ack. Si `done` es true se
// comporta como el nodo y apunta los ids acusados en `acked`.
func startSilentMailbox(t *testing.T, envs int, done bool) (addr string, acked func() []string) {
	t.Helper()
	h, err := libp2p.New(libp2p.ListenAddrStrings("/ip4/127.0.0.1/tcp/0"))
	if err != nil {
		t.Fatalf("mailbox host: %v", err)
	}
	t.Cleanup(func() { _ = h.Close() })
	var (
		mu  sync.Mutex
		ids []string
	)
	h.SetStreamHandler(mbxGetProtocol, func(s network.Stream) {
		defer s.Close()
		w := bufio.NewWriter(s)
		for i := 0; i < envs; i++ {
			out, _ := json.Marshal(mbxEnvelope{
				ID:   fmt.Sprintf("id-%03d", i),
				From: s.Conn().RemotePeer().String(),
				Ts:   time.Now().UnixMilli(),
				Blob: base64.StdEncoding.EncodeToString([]byte(fmt.Sprintf("m%d", i))),
			})
			fmt.Fprintf(w, "%s\n", out)
		}
		if !done {
			_ = w.Flush()
			time.Sleep(time.Minute) // nunca llega el done
			return
		}
		fmt.Fprintln(w, `{"done":true}`)
		_ = w.Flush()
		line, _ := bufio.NewReader(s).ReadBytes('\n')
		var ack struct {
			Ack []string `json:"ack"`
		}
		if json.Unmarshal(line, &ack) == nil {
			mu.Lock()
			ids = append(ids, ack.Ack...)
			mu.Unlock()
		}
	})
	return h.Addrs()[0].String() + "/p2p/" + h.ID().String(), func() []string {
		mu.Lock()
		defer mu.Unlock()
		return append([]string(nil), ids...)
	}
}

// slowRecv tarda `delay` en procesar cada sobre, como un Kotlin que persiste con lentitud.
type slowRecv struct {
	delay time.Duration
	mu    sync.Mutex
	n     int
}

func (r *slowRecv) OnMailboxMessage(id, from, label string, ts int64, data []byte) bool {
	time.Sleep(r.delay)
	r.mu.Lock()
	r.n++
	r.mu.Unlock()
	return true
}

// Un nodo que manda la lista y no cierra nunca con `done`: antes `ReadSlice` no tenía plazo y
// la retirada no volvía.
func TestMailboxFetchVuelveSiElNodoNoTerminaLaLista(t *testing.T) {
	addr, _ := startSilentMailbox(t, 3, false)
	n := newBridgeNode(t)
	n.SetMailboxHandler(&slowRecv{})

	const plazo = 2 * time.Second
	start := time.Now()
	_, err := n.MailboxFetch(addr, "", int(plazo/time.Millisecond))
	elapsed := time.Since(start)
	if err == nil {
		t.Fatal("una lista sin done tiene que acabar en error")
	}
	if elapsed > plazo+deadlineSlack {
		t.Fatalf("MailboxFetch tardó %v con un plazo de %v", elapsed, plazo)
	}
}

// Con más sobres de los que caben en el plazo se procesan los que caben, se acusan solo esos y
// la llamada vuelve a tiempo. El resto queda en el nodo.
func TestMailboxFetchProcesaHastaElPlazoYAcusaLoProcesado(t *testing.T) {
	addr, acked := startSilentMailbox(t, 20, true)
	n := newBridgeNode(t)
	recv := &slowRecv{delay: 200 * time.Millisecond}
	n.SetMailboxHandler(recv)

	const plazo = 2 * time.Second
	start := time.Now()
	got, err := n.MailboxFetch(addr, "", int(plazo/time.Millisecond))
	elapsed := time.Since(start)
	if err != nil {
		t.Fatalf("MailboxFetch: %v", err)
	}
	if elapsed > plazo+deadlineSlack {
		t.Fatalf("MailboxFetch tardó %v con un plazo de %v", elapsed, plazo)
	}
	if got == 0 || got >= 20 {
		t.Fatalf("procesados %d: tenía que procesar algunos y dejar el resto", got)
	}
	// El ack se escribe antes de volver, pero el nodo lo lee en su goroutine.
	deadline := time.Now().Add(2 * time.Second)
	for len(acked()) != got && time.Now().Before(deadline) {
		time.Sleep(20 * time.Millisecond)
	}
	if a := acked(); len(a) != got {
		t.Fatalf("acusados %d, procesados %d: solo se acusa lo procesado", len(a), got)
	}
	recv.mu.Lock()
	defer recv.mu.Unlock()
	if recv.n != got {
		t.Fatalf("el handler vio %d sobres y se informan %d", recv.n, got)
	}
}

// Un dial a un nodo que acepta el TCP y no completa el handshake vuelve en el plazo pedido,
// no en los 20 s de BootstrapDialTimeout.
func TestStartDHTRespetaElPlazoPedido(t *testing.T) {
	client := newBridgeNode(t)
	const plazo = 1500 * time.Millisecond
	start := time.Now()
	err := client.StartDHT(blackHole(t), false, int(plazo/time.Millisecond))
	elapsed := time.Since(start)
	if err == nil {
		t.Fatal("con el bootstrap colgado StartDHT debe fallar")
	}
	if elapsed > plazo+deadlineSlack {
		t.Fatalf("StartDHT tardó %v con un plazo de %v", elapsed, plazo)
	}
}

// slowMsg tarda en contestar al mensaje directo (un receptor colgado guardando).
type slowMsg struct{ delay time.Duration }

func (h *slowMsg) OnMessage(from string, data []byte) bool {
	time.Sleep(h.delay)
	return true
}

// El envío directo vuelve en su plazo aunque el receptor no conteste el acuse.
func TestSendMessageRespetaElPlazoPedido(t *testing.T) {
	a, b := pair(t)
	a.SetMessageHandler(&slowMsg{delay: 10 * time.Second})
	const plazo = 1500 * time.Millisecond
	start := time.Now()
	err := b.SendMessage(a.PeerID(), []byte("hola"), int(plazo/time.Millisecond))
	elapsed := time.Since(start)
	if err == nil {
		t.Fatal("sin acuse a tiempo el envío no puede darse por bueno")
	}
	if elapsed > plazo+deadlineSlack {
		t.Fatalf("SendMessage tardó %v con un plazo de %v", elapsed, plazo)
	}
}

// El depósito en un nodo colgado vuelve en su plazo.
func TestMailboxPutRespetaElPlazoPedido(t *testing.T) {
	n := newBridgeNode(t)
	const plazo = 1500 * time.Millisecond
	start := time.Now()
	err := n.MailboxPut(blackHole(t), n.PeerID(), "", []byte("x"), int(plazo/time.Millisecond))
	elapsed := time.Since(start)
	if err == nil {
		t.Fatal("con el nodo colgado el depósito debe fallar")
	}
	if elapsed > plazo+deadlineSlack {
		t.Fatalf("MailboxPut tardó %v con un plazo de %v", elapsed, plazo)
	}
}
