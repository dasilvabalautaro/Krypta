package bridge

import (
	"bufio"
	"bytes"
	"encoding/binary"
	"strings"
	"testing"
	"time"
)

type echoVideoHandler struct{ opened chan *VideoStream }

func (h *echoVideoHandler) OnVideoStream(s *VideoStream) {
	h.opened <- s
	go func() {
		for {
			f, err := s.ReadFrame(0)
			if err != nil {
				return
			}
			if err := s.WriteFrame(f); err != nil {
				return
			}
		}
	}()
}

// TestVideoStreamEcho valida el stream de vídeo (Fase 7c): A abre /krypta/video/1.0.0
// hacia B, manda frames con framing uint32 — incluido uno de 200 KiB (un keyframe H.264
// no cabe en el framing uint16 del audio) — y los recibe de vuelta intactos.
func TestVideoStreamEcho(t *testing.T) {
	a, err := NewNode()
	if err != nil {
		t.Fatalf("NewNode A: %v", err)
	}
	defer a.Close()
	b, err := NewNode()
	if err != nil {
		t.Fatalf("NewNode B: %v", err)
	}
	defer b.Close()

	h := &echoVideoHandler{opened: make(chan *VideoStream, 1)}
	b.SetVideoHandler(h)

	if err := a.StartDHT(loopbackBootstrap(t, b), false, 0); err != nil {
		t.Fatalf("connect A→B: %v", err)
	}
	s, err := a.OpenVideoStream(b.PeerID(), 0)
	if err != nil {
		t.Fatalf("OpenVideoStream: %v", err)
	}
	defer s.Close()

	// Vacío, P-frame chico, y un keyframe grande (>64 KiB, imposible en el framing de audio).
	frames := [][]byte{{0x01}, {}, bytes.Repeat([]byte{0xCD}, 6_000), bytes.Repeat([]byte{0x42}, 200_000)}
	for i, f := range frames {
		if err := s.WriteFrame(f); err != nil {
			t.Fatalf("WriteFrame %d: %v", i, err)
		}
		got, err := s.ReadFrame(0)
		if err != nil {
			t.Fatalf("ReadFrame %d: %v", i, err)
		}
		if !bytes.Equal(got, f) {
			t.Fatalf("frame %d: eco distinto (%d bytes vs %d)", i, len(got), len(f))
		}
	}

	// Por encima del tope se rechaza en origen (protege al receptor).
	if err := s.WriteFrame(make([]byte, videoMaxFrame+1)); err == nil {
		t.Fatal("WriteFrame >1MiB debió fallar")
	}

	select {
	case in := <-h.opened:
		if in.RemotePeer() != a.PeerID() {
			t.Fatalf("RemotePeer = %s, quería %s", in.RemotePeer(), a.PeerID())
		}
	case <-time.After(10 * time.Second):
		t.Fatal("B nunca recibió el stream entrante")
	}
}

// TestVideoReadFrameCabeceraHostil: una longitud anunciada por encima del tope es un error,
// nunca un panic, que tumbaría el proceso entero de la app (E-1 de docs/AUDITORIA-2026-12-18.md).
// En las ABI de 32 bits (armeabi-v7a, x86) el int de Go tiene 32 bits con signo, y una longitud
// con el bit alto encendido salía negativa y pasaba el tope.
//
// Ojo: en 64 bits este test pasa también con el código viejo. Para que valga hay que ejecutarlo
// en 32 bits: GOOS=linux GOARCH=386 CGO_ENABLED=0 go test -c, y correr el binario en un Linux (o
// un emulador de Android) x86 cuyo kernel acepte código i386.
func TestVideoReadFrameCabeceraHostil(t *testing.T) {
	read := func(n uint32, payload []byte) ([]byte, error) {
		raw := append(binary.BigEndian.AppendUint32(nil, n), payload...)
		v := &VideoStream{r: bufio.NewReader(bytes.NewReader(raw))}
		return v.ReadFrame(0)
	}
	for _, n := range []uint32{videoMaxFrame + 1, 0x7FFFFFFF, 0x80000000, 0xFFFFFFFF} {
		func() {
			defer func() {
				if r := recover(); r != nil {
					t.Errorf("cabecera %#x: panic: %v", n, r)
				}
			}()
			if _, err := read(n, nil); err == nil || !strings.Contains(err.Error(), "excede") {
				t.Errorf("cabecera %#x: err = %v, quería el rechazo por tamaño", n, err)
			}
		}()
	}

	// El tope justo sigue entrando.
	full := bytes.Repeat([]byte{0x42}, videoMaxFrame)
	if got, err := read(videoMaxFrame, full); err != nil || !bytes.Equal(got, full) {
		t.Fatalf("frame de 1 MiB justo: %d bytes, err = %v", len(got), err)
	}
}
