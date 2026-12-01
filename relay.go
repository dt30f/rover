package main

import (
	"bytes"
	"context"
	"crypto/sha256"
	"crypto/subtle"
	"errors"
	"image/jpeg"
	"io"
	"net/http"
	"strings"
	"sync"
	"time"

	"github.com/coder/websocket"
)

const (
	maxFrameSize = 512 * 1024
	frameLife    = 3 * time.Second
)

type frame struct {
	serial   uint64
	data     []byte
	received time.Time
}

type relay struct {
	publishKey [32]byte
	viewKey    [32]byte
	mu         sync.Mutex
	latest     frame
	changed    chan struct{}
}

func newRelay(publishKey, viewKey string) *relay {
	return &relay{
		publishKey: sha256.Sum256([]byte(publishKey)),
		viewKey:    sha256.Sum256([]byte(viewKey)),
		changed:    make(chan struct{}),
	}
}

func keyMatches(candidate []byte, expected [32]byte) bool {
	digest := sha256.Sum256(candidate)
	return subtle.ConstantTimeCompare(digest[:], expected[:]) == 1
}

func (r *relay) publish(w http.ResponseWriter, req *http.Request) {
	key, ok := strings.CutPrefix(req.Header.Get("Authorization"), "Bearer ")
	if !ok || !keyMatches([]byte(key), r.publishKey) {
		http.Error(w, "Pogrešan ključ za slanje.", http.StatusUnauthorized)
		return
	}
	if req.Header.Get("Content-Type") != "image/jpeg" {
		http.Error(w, "Očekivan je JPEG.", http.StatusUnsupportedMediaType)
		return
	}
	data, err := io.ReadAll(http.MaxBytesReader(w, req.Body, maxFrameSize))
	if err != nil {
		var limit *http.MaxBytesError
		if errors.As(err, &limit) {
			http.Error(w, "Kadar je prevelik.", http.StatusRequestEntityTooLarge)
		} else {
			http.Error(w, "Kadar nije primljen.", http.StatusBadRequest)
		}
		return
	}
	config, err := jpeg.DecodeConfig(bytes.NewReader(data))
	if err != nil || config.Width > 1280 || config.Height > 1280 || !bytes.HasSuffix(data, []byte{0xff, 0xd9}) {
		http.Error(w, "Neispravan JPEG kadar.", http.StatusBadRequest)
		return
	}
	r.mu.Lock()
	r.latest = frame{serial: r.latest.serial + 1, data: data, received: time.Now()}
	close(r.changed)
	r.changed = make(chan struct{})
	r.mu.Unlock()
	w.WriteHeader(http.StatusNoContent)
}

func (r *relay) watch(w http.ResponseWriter, req *http.Request) {
	conn, err := websocket.Accept(w, req, nil)
	if err != nil {
		return
	}
	defer conn.CloseNow()
	conn.SetReadLimit(128)
	ctx := req.Context()
	messageType, key, err := readMessage(ctx, conn)
	if err != nil {
		return
	}
	if messageType != websocket.MessageText || !keyMatches(key, r.viewKey) {
		conn.Close(websocket.StatusPolicyViolation, "invalid key")
		return
	}
	if writeMessage(ctx, conn, websocket.MessageText, []byte("ready")) != nil {
		return
	}

	var serial uint64
	for {
		messageType, command, err := readMessage(ctx, conn)
		if err != nil {
			return
		}
		if messageType != websocket.MessageText || string(command) != "next" {
			conn.Close(websocket.StatusPolicyViolation, "expected next")
			return
		}
		next, available := r.nextFrame(ctx, serial)
		if !available {
			if writeMessage(ctx, conn, websocket.MessageText, []byte("waiting")) != nil {
				return
			}
			continue
		}
		if writeMessage(ctx, conn, websocket.MessageBinary, next.data) != nil {
			return
		}
		serial = next.serial
	}
}

func (r *relay) nextFrame(ctx context.Context, after uint64) (frame, bool) {
	deadline := time.Now().Add(frameLife)
	for {
		r.mu.Lock()
		latest, changed := r.latest, r.changed
		r.mu.Unlock()

		untilExpiry := time.Until(latest.received.Add(frameLife))
		if latest.serial > after && untilExpiry > 0 {
			return latest, true
		}
		wait := time.Until(deadline)
		if latest.serial != 0 && latest.serial == after && untilExpiry > 0 {
			wait = min(wait, untilExpiry)
		}
		if wait <= 0 {
			return frame{}, false
		}
		timer := time.NewTimer(wait)
		select {
		case <-changed:
			timer.Stop()
		case <-timer.C:
			return frame{}, false
		case <-ctx.Done():
			timer.Stop()
			return frame{}, false
		}
	}
}

func readMessage(ctx context.Context, conn *websocket.Conn) (websocket.MessageType, []byte, error) {
	timed, cancel := context.WithTimeout(ctx, 5*time.Second)
	defer cancel()
	return conn.Read(timed)
}

func writeMessage(ctx context.Context, conn *websocket.Conn, kind websocket.MessageType, data []byte) error {
	timed, cancel := context.WithTimeout(ctx, 5*time.Second)
	defer cancel()
	return conn.Write(timed, kind, data)
}
