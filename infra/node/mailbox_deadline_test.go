package main

import (
	"bufio"
	"context"
	"io"
	"testing"
	"time"

	"github.com/libp2p/go-libp2p/core/network"
	"github.com/libp2p/go-libp2p/core/protocol"
)

// D-7 de docs/AUDITORIA-2026-12-14.md: un peer que abre un stream del buzón y se calla no
// retiene una goroutine del nodo para siempre. Se mide desde el cliente: el nodo cierra el
// stream al vencer su plazo, y el cliente ve el EOF (o la respuesta de error) en vez de quedarse
// esperando.

// conPlazosCortos baja los plazos del buzón durante el test.
func conPlazosCortos(t *testing.T) {
	t.Helper()
	req, list, ack := mbxRequestTimeout, mbxListTimeout, mbxAckTimeout
	mbxRequestTimeout, mbxListTimeout, mbxAckTimeout = 300*time.Millisecond, 300*time.Millisecond, 300*time.Millisecond
	t.Cleanup(func() { mbxRequestTimeout, mbxListTimeout, mbxAckTimeout = req, list, ack })
}

// esperaCierre lee del stream hasta EOF o error y falla si no llega en `max`.
func esperaCierre(t *testing.T, s network.Stream, max time.Duration) {
	t.Helper()
	done := make(chan struct{})
	go func() {
		_, _ = io.Copy(io.Discard, bufio.NewReader(s))
		close(done)
	}()
	select {
	case <-done:
	case <-time.After(max):
		t.Fatalf("el nodo no cerró el stream en %v", max)
	}
}

func abrir(t *testing.T, proto protocol.ID) network.Stream {
	t.Helper()
	node, client := newTestHost(t), newTestHost(t)
	newMailbox(t.TempDir()).attach(node)
	connect(t, client, node)
	s, err := client.NewStream(context.Background(), node.ID(), proto)
	if err != nil {
		t.Fatalf("stream: %v", err)
	}
	t.Cleanup(func() { _ = s.Reset() })
	return s
}

func TestDepositoSinPeticionNoRetieneAlNodo(t *testing.T) {
	conPlazosCortos(t)
	for _, proto := range []protocol.ID{mbxPutProtocol, mbxPutProtocolV2} {
		s := abrir(t, proto)
		esperaCierre(t, s, 3*time.Second) // antes: esperaba la petición para siempre
	}
}

func TestRetiradaSinAckNoRetieneAlNodo(t *testing.T) {
	conPlazosCortos(t)
	// v1: el nodo manda la lista (vacía) y espera el ack, que no llega.
	esperaCierre(t, abrir(t, mbxGetProtocol), 3*time.Second)
	// v2: ni siquiera llega la petición.
	esperaCierre(t, abrir(t, mbxGetProtocolV2), 3*time.Second)
}
