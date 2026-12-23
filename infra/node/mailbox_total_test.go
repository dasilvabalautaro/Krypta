package main

import (
	"context"
	"fmt"
	"net"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/libp2p/go-libp2p/core/host"
)

// E-17 de docs/AUDITORIA-2026-12-18.md: topes agregados que se cumplen en el momento, que no
// tiran correo ya aceptado y que una sola máquina no puede agotar para todos.

func etiquetaN(i int) string { return fmt.Sprintf("%064x", i) }

func putCiego(m *mailbox, i int, size int, from, origin string) error {
	return m.storeBlind(etiquetaN(i), mbxEnvelope{ID: newMbxID(), Ts: 1, Blob: strings.Repeat("A", size)}, from, origin)
}

// TestDepositoRespetaElTopeSinEsperarAlBarrido: el tope de disco se cumple en cada depósito;
// se rechaza el que llega y lo ya aceptado no se toca.
func TestDepositoRespetaElTopeSinEsperarAlBarrido(t *testing.T) {
	m := newMailbox(t.TempDir())
	m.maxTotal = 64 << 10
	var err error
	guardados := 0
	for i := 0; i < 100 && err == nil; i++ {
		if err = putCiego(m, i, 3000, "remitente", "red"); err == nil {
			guardados++
		}
	}
	if err == nil {
		t.Fatalf("100 depósitos aceptados con un tope de %d bytes", m.maxTotal)
	}
	if m.total > m.maxTotal || m.total != m.measure() {
		t.Fatalf("cuenta %d, en disco %d, tope %d", m.total, m.measure(), m.maxTotal)
	}
	m.sweep()
	for i := 0; i < guardados; i++ {
		if countFor(t, m, etiquetaN(i)) != 1 {
			t.Fatalf("el sobre %d ya estaba aceptado y desapareció", i)
		}
	}
	if puts, _ := m.takeRejected(); puts != 1 {
		t.Fatalf("el rechazo debía contarse para el log: %d", puts)
	}
	// Retirar hace sitio al momento, sin esperar al barrido.
	envs, _ := m.list(etiquetaN(0))
	m.delete(etiquetaN(0), []string{envs[0].ID})
	if err := putCiego(m, 500, 3000, "remitente", "red"); err != nil {
		t.Fatalf("tras retirar un sobre debía caber otro: %v", err)
	}
}

// TestLaCuentaDeDiscoCuadraConElDisco: por las dos vías, con desalojo por reparto justo,
// borrado, caducidad y reinicio, la cuenta en memoria sigue a lo que hay en disco.
func TestLaCuentaDeDiscoCuadraConElDisco(t *testing.T) {
	dir := t.TempDir()
	m := newMailbox(dir)
	m.maxMsgs = 4
	cuadra := func(paso string) {
		t.Helper()
		if m.total != m.measure() {
			t.Fatalf("%s: cuenta %d, en disco %d", paso, m.total, m.measure())
		}
	}
	for i := 0; i < 4; i++ { // A llena el buzón mientras es el único
		if err := put(m, "A", "destino", strings.Repeat("x", 5000*i+1)); err != nil {
			t.Fatal(err)
		}
	}
	cuadra("depósitos v1")
	if err := put(m, "B", "destino", "y"); err != nil { // desaloja lo más antiguo de A
		t.Fatal(err)
	}
	cuadra("desalojo")
	if err := putCiego(m, 1, 9000, "A", "red"); err != nil {
		t.Fatal(err)
	}
	cuadra("depósito v2")
	envs, _ := m.list("destino")
	m.delete("destino", []string{envs[0].ID, "no-existe"})
	cuadra("ack v1")
	if reabierto := newMailbox(dir); reabierto.total != m.total {
		t.Fatalf("tras reiniciar la cuenta es %d, era %d", reabierto.total, m.total)
	}
	envejecer(t, filepath.Join(dir, etiquetaN(1)), time.Now().Add(-8*24*time.Hour))
	m.sweep()
	cuadra("caducidad")
	if _, err := os.Stat(filepath.Join(dir, etiquetaN(1))); !os.IsNotExist(err) {
		t.Fatal("el sobre caducado debía borrarse")
	}
}

// TestSobresDiminutosCuentanLoQueOcupan: contar bytes de contenido dejaría llenar el disco con
// sobres de unos bytes en etiquetas inventadas.
func TestSobresDiminutosCuentanLoQueOcupan(t *testing.T) {
	m := newMailbox(t.TempDir())
	if err := putCiego(m, 1, 4, "remitente", "red"); err != nil {
		t.Fatal(err)
	}
	if m.total != 8<<10 {
		t.Fatalf("un sobre diminuto ocupa dos bloques (fichero y directorio), se contaron %d", m.total)
	}
}

// TestUnaRedNoLlenaElNodoRotandoIdentidades: cada depósito llega con un remitente nuevo, que es
// lo que hacía inútil el tope por remitente. Otra red sigue pudiendo depositar.
func TestUnaRedNoLlenaElNodoRotandoIdentidades(t *testing.T) {
	m := newMailbox(t.TempDir())
	m.putOrigin = originLimits{direct: perDay(64 << 10), loopback: perDay(128 << 10)}
	clock := &fakeClock{t: time.Unix(1_700_000_000, 0)}
	m.now = clock.now
	aceptados := func(origin string, base int) (n int) {
		for i := 0; i < 50; i++ {
			if putCiego(m, base+i, 3000, fmt.Sprintf("%s-%d", origin, i), origin) == nil {
				n++
			}
		}
		return n
	}
	if n := aceptados("atacante", 0); n != 8 { // 64 KiB / 8 KiB por sobre
		t.Fatalf("una red debía quedarse en su reparto (8 sobres), metió %d", n)
	}
	if n := aceptados(originLoopback, 100); n != 16 {
		t.Fatalf("el proxy local tiene el doble de reparto, metió %d", n)
	}
	if n := aceptados("otra red", 200); n != 8 {
		t.Fatalf("otra red no puede verse afectada, metió %d", n)
	}
	clock.add(25 * time.Hour)
	if n := aceptados("atacante", 300); n != 8 {
		t.Fatalf("al día siguiente recupera su reparto, metió %d", n)
	}
}

// TestUnaRedNoApagaLasRetiradasDeTodos: el hallazgo tal cual. Identidades nuevas sin fin desde
// una IP, y luego desde el proxy local, y un usuario de otra red sigue retirando.
func TestUnaRedNoApagaLasRetiradasDeTodos(t *testing.T) {
	m := newMailbox(t.TempDir())
	clock := &fakeClock{t: time.Unix(1_700_000_000, 0)}
	m.now = clock.now
	for _, origin := range []string{"atacante", originLoopback} {
		ok := 0
		for i := 0; i < 10_000; i++ {
			if m.allowGet(fmt.Sprintf("%s-%d", origin, i), origin) {
				ok++
			}
		}
		if ok != m.getOrigin.of(origin).burst {
			t.Fatalf("%s: %d retiradas, su reparto es %d", origin, ok, m.getOrigin.of(origin).burst)
		}
	}
	if !m.allowGet("usuario", "otra red") {
		t.Fatal("un usuario de otra red se quedó sin buzón")
	}
	// Rechazadas por origen, las identidades de usar y tirar ni siquiera ocupan memoria.
	if max := m.getOrigin.direct.burst + m.getOrigin.loopback.burst + 1; len(m.getBuckets) > max {
		t.Fatalf("%d cubos por peer, el máximo era %d", len(m.getBuckets), max)
	}
	if _, gets := m.takeRejected(); gets == 0 {
		t.Fatal("la saturación debía contarse para el log")
	}
	// Pasado el rato no se recuerda a nadie.
	clock.add(time.Hour)
	m.sweep()
	if len(m.getBuckets)+len(m.getOriginBuckets) != 0 {
		t.Fatalf("quedan %d peers y %d orígenes en memoria", len(m.getBuckets), len(m.getOriginBuckets))
	}
}

// TestLasLimpiezasCuentanConElMismoTiempoDeLlenado fija la condición de la que depende
// pruneBuckets: con tiempos distintos, el cubo del proxy se olvidaría a medio llenar.
func TestLasLimpiezasCuentanConElMismoTiempoDeLlenado(t *testing.T) {
	m := newMailbox(t.TempDir())
	for _, l := range []originLimits{m.getOrigin, m.putOrigin} {
		d := time.Duration(l.direct.burst) * l.direct.refill
		lo := time.Duration(l.loopback.burst) * l.loopback.refill
		if diff := (d - lo).Abs(); diff > d/100 {
			t.Fatalf("IP %v, proxy %v", d, lo)
		}
	}
	// Y los repartos prometidos: el proxy, como mucho la mitad del total de cada recurso.
	if m.getOrigin.loopback.burst*2 > m.getGlobalBurst || m.getOrigin.loopback.refill < 2*m.getGlobalRefill {
		t.Fatal("el proxy local puede gastar más de la mitad de las retiradas")
	}
	enDisco := func(r rate) int64 { return int64(r.burst) * int64(1+m.ttl/(24*time.Hour)) }
	if enDisco(m.putOrigin.loopback) > m.maxTotal/2 || enDisco(m.putOrigin.direct) > m.maxTotal/4 {
		t.Fatal("un solo origen puede ocupar más disco de lo que dice la documentación")
	}
}

func TestOrigenDeUnaIP(t *testing.T) {
	o := func(s string) string { return originOfIP(net.ParseIP(s)) }
	if o("127.0.0.1") != originLoopback || o("::1") != originLoopback {
		t.Fatal("loopback mal clasificado")
	}
	if o("203.0.113.7") != o("::ffff:203.0.113.7") || o("203.0.113.7") == o("203.0.113.8") {
		t.Fatal("cada IPv4 es un origen")
	}
	if o("2001:db8:1:200::1") != o("2001:db8:1:2ff:abcd::9") || o("2001:db8:1:200::1") == o("2001:db8:1:300::1") {
		t.Fatal("en IPv6 el origen es el /56")
	}
	if strings.Contains(o("203.0.113.7"), "203") {
		t.Fatal("la IP no debe aparecer en claro")
	}
}

// TestRetiradaSaturadaLoDice: vacía "por ahora no" se distingue en la respuesta de vacía "no
// hay nada", sin salirse del protocolo de los clientes actuales.
func TestRetiradaSaturadaLoDice(t *testing.T) {
	m, _, node := nodoConRetiradaLimitada(t)
	m.getOrigin.loopback.burst = 1
	a, b := newTestHost(t), newTestHost(t)
	for _, h := range []host.Host{a, b} {
		connect(t, h, node)
	}
	if err := mbxPut(t, a, node.ID(), b.ID().String(), []byte("para B")); err != nil {
		t.Fatal(err)
	}
	mbxGet(t, a, node.ID(), nil) // gasta la única ficha del origen
	if got := mbxGet(t, b, node.ID(), nil); len(got) != 0 {
		t.Fatalf("sin ficha del origen debía llegar vacía: %d", len(got))
	}
	if n := countFor(t, m, b.ID().String()); n != 1 {
		t.Fatalf("el correo debe seguir ahí: %d", n)
	}
	s, err := b.NewStream(context.Background(), node.ID(), mbxGetProtocol)
	if err != nil {
		t.Fatal(err)
	}
	defer s.Close()
	buf := make([]byte, 64)
	n, _ := s.Read(buf)
	if got := strings.TrimSpace(string(buf[:n])); got != `{"done":true,"limited":true}` {
		t.Fatalf("respuesta: %s", got)
	}
}
