package bridge

import (
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"github.com/libp2p/go-libp2p/core/network"
	"github.com/libp2p/go-libp2p/core/peer"
)

// Tests de E-15 (docs/AUDITORIA-2026-12-18.md): con quién llega a conectar el móvil por su cuenta
// y qué pasa con la conexión de quien sale de la lista.

func testNode(t *testing.T) *Node {
	t.Helper()
	n, err := NewNode()
	if err != nil {
		t.Fatalf("NewNode: %v", err)
	}
	t.Cleanup(func() { _ = n.Close() })
	return n
}

// watchConns cuenta, en el lado de [n], cuántas veces se le abre una conexión de [from]. Se mira
// ahí y no en quien marca: es ese lado el que se lleva la IP, y le basta con un instante.
func watchConns(n *Node, from string) *atomic.Int64 {
	var seen atomic.Int64
	n.h.Network().Notify(&network.NotifyBundle{ConnectedF: func(_ network.Network, c network.Conn) {
		if c.RemotePeer().String() == from {
			seen.Add(1)
		}
	}})
	return &seen
}

// findUntil busca bajo [rdv] hasta que aparezca [want], reanunciando como hace el ciclo WAN.
func findUntil(t *testing.T, seeker *Node, rdv, want string, providers ...*Node) string {
	t.Helper()
	deadline := time.Now().Add(40 * time.Second)
	for time.Now().Before(deadline) {
		for _, p := range providers {
			p.Advertise(rdv, 0)
		}
		res, err := seeker.FindPeers(rdv, 5000)
		if err != nil {
			t.Fatalf("FindPeers: %v", err)
		}
		if strings.Contains(res, want) {
			return res
		}
		time.Sleep(500 * time.Millisecond)
	}
	t.Fatalf("no apareció %s bajo el rendezvous", want)
	return ""
}

// strangerUnderRendezvous monta un nodo de infra, un contacto y un extraño anunciados bajo la misma
// clave, y busca desde el móvil. Devuelve cuántas conexiones del móvil vio el extraño.
func strangerUnderRendezvous(t *testing.T, strangerIsDhtServer bool) int64 {
	infra, movil, amigo, extraño := testNode(t), testNode(t), testNode(t), testNode(t)
	if err := infra.StartDHT("", true, 0); err != nil {
		t.Fatalf("infra: %v", err)
	}
	boot := loopbackBootstrap(t, infra)
	vistas := watchConns(extraño, movil.PeerID())
	if err := amigo.StartDHT(boot, false, 0); err != nil {
		t.Fatalf("amigo: %v", err)
	}
	if err := extraño.StartDHT(boot, strangerIsDhtServer, 0); err != nil {
		t.Fatalf("extraño: %v", err)
	}
	if strangerIsDhtServer {
		eid, _ := peer.Decode(extraño.PeerID())
		for i := 0; i < 100 && infra.dht.RoutingTable().Find(eid) == ""; i++ {
			time.Sleep(100 * time.Millisecond)
		}
		if infra.dht.RoutingTable().Find(eid) == "" {
			t.Fatal("el extraño no entró en la tabla del nodo: el test no probaría nada")
		}
	}
	movil.SetAllowedPeers(infra.PeerID() + "\n" + amigo.PeerID())
	if err := movil.StartDHT(boot, false, 0); err != nil {
		t.Fatalf("móvil: %v", err)
	}
	const rdv = "krypta-e15-rendezvous"
	extraño.Advertise(rdv, 0)
	findUntil(t, movil, rdv, amigo.PeerID(), amigo, extraño)
	movil.Advertise(rdv, 0)
	time.Sleep(500 * time.Millisecond)
	return vistas.Load()
}

// TestFindPeersNoConectaConExtraños: quien se anuncie bajo la clave de una pareja sin ser de la
// lista no recibe una conexión del móvil (y con ella, su IP).
func TestFindPeersNoConectaConExtraños(t *testing.T) {
	if n := strangerUnderRendezvous(t, false); n != 0 {
		t.Fatalf("el extraño recibió %d conexión(es) del móvil", n)
	}
}

// TestLaDhtNoMarcaAExtraños: lo mismo cuando el extraño es además un servidor de la DHT. Ahí no
// marca FindPeers sino la propia consulta, que va saltando a los nodos que le presentan.
func TestLaDhtNoMarcaAExtraños(t *testing.T) {
	if n := strangerUnderRendezvous(t, true); n != 0 {
		t.Fatalf("el extraño recibió %d conexión(es) del móvil", n)
	}
}

// TestSalirDeLaListaCierraLaConexion: bloquear o borrar a un contacto corta lo que ya tenía
// abierto, y no toca a los demás.
func TestSalirDeLaListaCierraLaConexion(t *testing.T) {
	yo, bloqueado, amigo := testNode(t), testNode(t), testNode(t)
	yo.SetAllowedPeers(bloqueado.PeerID() + "\n" + amigo.PeerID())
	for _, n := range []*Node{bloqueado, amigo} {
		if err := n.StartDHT(loopbackBootstrap(t, yo), false, 0); err != nil {
			t.Fatalf("conectar: %v", err)
		}
	}
	bid, _ := peer.Decode(bloqueado.PeerID())
	aid, _ := peer.Decode(amigo.PeerID())
	conectado := func(p peer.ID) bool { return len(yo.h.Network().ConnsToPeer(p)) > 0 }
	for i := 0; i < 50 && !(conectado(bid) && conectado(aid)); i++ {
		time.Sleep(50 * time.Millisecond)
	}
	if !conectado(bid) || !conectado(aid) {
		t.Fatal("los dos deberían estar conectados antes de bloquear")
	}

	yo.SetAllowedPeers(amigo.PeerID())
	for i := 0; i < 40 && conectado(bid); i++ {
		time.Sleep(50 * time.Millisecond)
	}
	if conectado(bid) {
		t.Fatal("quien salió de la lista conserva su conexión")
	}
	if !conectado(aid) {
		t.Fatal("se cerró también la conexión de quien sigue en la lista")
	}
}
