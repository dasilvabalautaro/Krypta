package bridge

import (
	"bufio"
	"encoding/json"
	"fmt"
	"net"
	"runtime"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/libp2p/go-libp2p/core/host"
	"github.com/libp2p/go-libp2p/core/network"
)

// Tests de E-18 (docs/AUDITORIA-2026-12-18.md): concurrencia y listas que cambian en el puente.

// hostAddr es la dirección con PeerID de un host de prueba.
func hostAddr(h host.Host) string { return h.Addrs()[0].String() + "/p2p/" + h.ID().String() }

// liveDHTs cuenta las DHT vivas del proceso por una goroutine que cada una lanza una sola vez.
func liveDHTs() int {
	buf := make([]byte, 16<<20)
	return strings.Count(string(buf[:runtime.Stack(buf, true)]), "(*IpfsDHT).persistRTPeersInPeerStore(")
}

// El ciclo WAN y el latido llaman a StartDHT a la vez al arrancar. Sin cerrojo cada uno creaba su
// DHT y la que perdía se quedaba viva, sin dueño, hasta cerrar el proceso. Con `-race` además canta.
func TestStartDHTALaVezCreaUnaSolaDHT(t *testing.T) {
	antes := liveDHTs()
	n := testNode(t)
	var wg sync.WaitGroup
	salida := make(chan struct{})
	for i := 0; i < 16; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			<-salida
			if err := n.StartDHT("", false, 0); err != nil {
				t.Errorf("StartDHT: %v", err)
			}
		}()
	}
	close(salida)
	wg.Wait()
	time.Sleep(300 * time.Millisecond) // que arranquen sus goroutines
	if got := liveDHTs() - antes; got != 1 {
		t.Fatalf("hay %d DHT vivas, tenía que haber una", got)
	}
}

// Buscar antes de que haya DHT es un error, no un panic: aquí un panic cierra la app.
func TestFindPeersSinDHTDaError(t *testing.T) {
	n := testNode(t)
	defer func() {
		if r := recover(); r != nil {
			t.Fatalf("panic: %v", r)
		}
	}()
	if _, err := n.FindPeers("rdv", 1000); err == nil {
		t.Fatal("sin DHT la búsqueda tiene que dar error")
	}
}

// Un móvil que arranca en «solo LAN» y luego enciende la WAN, o que cambia de nodo, anuncia las
// direcciones de relay de los nodos de ahora. Antes se fijaban al crear el host.
func TestReserveRelayActualizaLasDireccionesDeCircuito(t *testing.T) {
	uno, otro := plainHost(t), plainHost(t)
	n := testNode(t) // sin relays: solo LAN
	circuito := func(h host.Host) bool {
		return strings.Contains(n.ListenAddrs(), "/p2p/"+h.ID().String()+"/p2p-circuit")
	}
	if strings.Contains(n.ListenAddrs(), "p2p-circuit") {
		t.Fatal("en solo LAN no hay relay que anunciar")
	}
	n.ReserveRelay(hostAddr(uno), 2000)
	if !circuito(uno) {
		t.Fatalf("falta la dirección por el relay:\n%s", n.ListenAddrs())
	}
	n.ReserveRelay(hostAddr(otro), 2000)
	if circuito(uno) || !circuito(otro) {
		t.Fatalf("tras cambiar de nodo, la dirección es la del anterior:\n%s", n.ListenAddrs())
	}
}

// Cambiar de nodo con las mismas etiquetas rehace la suscripción. Antes solo se miraban las
// etiquetas, y el aviso se quedaba en el nodo viejo hasta que rotaran.
func TestStartWakeSigueAlCambioDeNodo(t *testing.T) {
	server := func() (host.Host, chan struct{}, chan struct{}) {
		h := plainHost(t)
		abre, cierra := make(chan struct{}, 8), make(chan struct{}, 8)
		h.SetStreamHandler(wakeProtocol, func(s network.Stream) {
			abre <- struct{}{}
			_, _ = s.Read(make([]byte, 1))
			cierra <- struct{}{}
			_ = s.Reset()
		})
		return h, abre, cierra
	}
	viejo, viejoAbre, viejoCierra := server()
	nuevo, nuevoAbre, _ := server()
	n := testNode(t)
	recv := newWakeRecv()
	espera := func(ch chan struct{}, que string) {
		t.Helper()
		select {
		case <-ch:
		case <-time.After(5 * time.Second):
			t.Fatal(que)
		}
	}
	n.StartWake(hostAddr(viejo), "", recv)
	espera(viejoAbre, "no se abrió el wake del primer nodo")
	n.StartWake(hostAddr(nuevo), "", recv)
	espera(nuevoAbre, "el wake no se abrió contra el nodo nuevo")
	espera(viejoCierra, "el wake del nodo viejo sigue abierto")
	n.StartWake(hostAddr(nuevo), "", recv)
	select {
	case <-nuevoAbre:
		t.Fatal("sin cambios no hay que rehacer la suscripción")
	case <-time.After(500 * time.Millisecond):
	}
}

// labelNode hace lo que infra/node con las etiquetas: corta la línea de petición en 128 KiB y
// atiende como mucho 1024. Guarda un sobre por etiqueta en `boxes`.
func labelNode(t *testing.T, labels []string) (addr string, subscribed chan int) {
	t.Helper()
	h := plainHost(t)
	subscribed = make(chan int, 8)
	read := func(s network.Stream) ([]string, *bufio.Reader, bool) {
		r := bufio.NewReaderSize(s, 128<<10)
		line, err := r.ReadSlice('\n')
		var req struct {
			Labels []string `json:"labels"`
		}
		if err != nil || json.Unmarshal(line, &req) != nil {
			_ = s.Reset()
			return nil, nil, false
		}
		if len(req.Labels) > 1024 {
			req.Labels = req.Labels[:1024]
		}
		return req.Labels, r, true
	}
	var mu sync.Mutex
	boxes := map[string]bool{}
	for _, l := range labels {
		boxes[l] = true
	}
	h.SetStreamHandler(mbxGetProtocolV2, func(s network.Stream) {
		defer s.Close()
		asked, r, ok := read(s)
		if !ok {
			return
		}
		w := bufio.NewWriter(s)
		mu.Lock()
		for _, l := range asked {
			if boxes[l] {
				out, _ := json.Marshal(mbxEnvelope{ID: "id-" + l, Label: l, Ts: 1, Blob: "aG9sYQ=="})
				fmt.Fprintf(w, "%s\n", out)
			}
		}
		mu.Unlock()
		fmt.Fprintln(w, `{"done":true}`)
		_ = w.Flush()
		line, _ := r.ReadBytes('\n')
		var ack struct {
			Ack map[string][]string `json:"ack"`
		}
		_ = json.Unmarshal(line, &ack)
		mu.Lock()
		for l := range ack.Ack {
			delete(boxes, l)
		}
		mu.Unlock()
	})
	h.SetStreamHandler(wakeProtocolV2, func(s network.Stream) {
		asked, _, ok := read(s)
		if !ok {
			return
		}
		subscribed <- len(asked)
		_, _ = s.Read(make([]byte, 1))
	})
	return hostAddr(h), subscribed
}

func muchasEtiquetas(n int) []string {
	out := make([]string, n)
	for i := range out {
		out[i] = fmt.Sprintf("%064x", i)
	}
	return out
}

// Con más etiquetas de las que el nodo atiende por petición, el correo de las que sobraban no se
// retiraba nunca, y a partir de ~1950 el nodo cortaba la petición entera.
func TestMailboxFetchConMasEtiquetasDeLasQueAtiendeElNodo(t *testing.T) {
	for _, total := range []int{1500, 2500} {
		labels := muchasEtiquetas(total)
		addr, _ := labelNode(t, []string{labels[0], labels[1023], labels[1024], labels[total-1]})
		n := testNode(t)
		recv := &slowRecv{}
		n.SetMailboxHandler(recv)
		got, err := n.MailboxFetch(addr, strings.Join(labels, "\n"), 20000)
		if got != 4 {
			t.Fatalf("%d etiquetas: retirados %d de 4 (err=%v)", total, got, err)
		}
	}
}

// El nodo admite una sola suscripción por peer, así que el aviso va con las que quepan: las
// primeras de la lista (ver `inboxLabels` en Kotlin). Lo que no puede es quedarse sin ninguna.
func TestStartWakeConMasEtiquetasDeLasQueAtiendeElNodo(t *testing.T) {
	addr, subscribed := labelNode(t, nil)
	n := testNode(t)
	n.StartWake(addr, strings.Join(muchasEtiquetas(2500), "\n"), newWakeRecv())
	select {
	case got := <-subscribed:
		if got != 1024 {
			t.Fatalf("suscritas %d etiquetas, cabían 1024", got)
		}
	case <-time.After(5 * time.Second):
		t.Fatal("el nodo no aceptó la suscripción")
	}
}

// stallable reenvía TCP hacia `target` hasta que se llama a `stall`; desde ahí no pasa ni un byte
// y nadie cierra nada, como un nodo que se queda mudo.
func stallable(t *testing.T, target string) (port int, stall func()) {
	t.Helper()
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("listen: %v", err)
	}
	t.Cleanup(func() { _ = ln.Close() })
	var mudo atomic.Bool
	pipe := func(dst, src net.Conn) {
		buf := make([]byte, 32<<10)
		for {
			k, err := src.Read(buf)
			if err != nil {
				_ = dst.Close()
				return
			}
			if !mudo.Load() {
				_, _ = dst.Write(buf[:k])
			}
		}
	}
	go func() {
		for {
			c, err := ln.Accept()
			if err != nil {
				return
			}
			d, err := net.Dial("tcp", target)
			if err != nil {
				_ = c.Close()
				continue
			}
			t.Cleanup(func() { _ = c.Close(); _ = d.Close() })
			go pipe(c, d)
			go pipe(d, c)
		}
	}()
	return ln.Addr().(*net.TCPAddr).Port, func() { mudo.Store(true) }
}

// Los tres pasos del ciclo que se habían quedado sin plazo de quien llama vuelven en el suyo.
func TestReservaYRendezvousRespetanElPlazoPedido(t *testing.T) {
	const plazo = 1500 * time.Millisecond
	mide := func(que string, f func()) {
		t.Helper()
		start := time.Now()
		f()
		if e := time.Since(start); e > plazo+deadlineSlack {
			t.Fatalf("%s tardó %v con un plazo de %v", que, e, plazo)
		} else if e < plazo/2 {
			t.Fatalf("%s volvió en %v: no llegó a colgarse y el test no prueba nada", que, e)
		}
	}
	ms := int(plazo / time.Millisecond)

	n := testNode(t)
	mide("ReserveRelay", func() { n.ReserveRelay(blackHole(t), ms) })

	infra := testNode(t)
	if err := infra.StartDHT("", true, 0); err != nil {
		t.Fatalf("infra: %v", err)
	}
	directa := strings.Split(loopbackBootstrap(t, infra), "\n")[0]
	port, stall := stallable(t, "127.0.0.1:"+strings.Split(directa, "/")[4])
	if err := n.StartDHT(fmt.Sprintf("/ip4/127.0.0.1/tcp/%d/p2p/%s", port, infra.PeerID()), false, 0); err != nil {
		t.Fatalf("StartDHT: %v", err)
	}
	for i := 0; i < 100 && n.dht.RoutingTable().Size() == 0; i++ {
		time.Sleep(50 * time.Millisecond)
	}
	if n.dht.RoutingTable().Size() == 0 {
		t.Fatal("la DHT no llegó a conocer al nodo")
	}
	stall()
	mide("Advertise", func() { n.Advertise("rdv", ms) })
	mide("FindPeers", func() { _, _ = n.FindPeers("rdv", ms) })
}
