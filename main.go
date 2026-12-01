package main

import (
	"crypto/rand"
	"embed"
	"encoding/base64"
	"io/fs"
	"log"
	"net"
	"net/http"
	"os"
	"time"
)

//go:embed web/*
var assets embed.FS

func main() {
	publishKey, generatedPublish := readKey("ROVER_PUBLISH_KEY")
	viewKey, generatedView := readKey("ROVER_VIEW_KEY")
	if publishKey == viewKey {
		log.Fatal("Ključevi za slanje i gledanje moraju biti različiti.")
	}
	addr := os.Getenv("ROVER_LISTEN")
	if addr == "" {
		port := os.Getenv("PORT")
		if port == "" {
			port = "8080"
		}
		addr = net.JoinHostPort("", port)
	}
	if generatedPublish {
		log.Printf("Ključ za slanje (Android): %s", publishKey)
	}
	if generatedView {
		log.Printf("Ključ za gledanje (web):    %s", viewKey)
	}
	log.Printf("Rover server sluša na %s", addr)
	server := &http.Server{
		Addr: addr, Handler: newHandler(publishKey, viewKey),
		ReadHeaderTimeout: 5 * time.Second,
		ReadTimeout:       10 * time.Second,
		WriteTimeout:      10 * time.Second,
		IdleTimeout:       60 * time.Second,
	}
	log.Fatal(server.ListenAndServe())
}

func readKey(name string) (string, bool) {
	if key := os.Getenv(name); key != "" {
		if !validKey(key) {
			log.Fatalf("%s mora imati 16–128 znakova (A–Z, a–z, 0–9, _ ili -).", name)
		}
		return key, false
	}
	if os.Getenv("RENDER") == "true" {
		log.Fatalf("Podesi %s u Render Environment podešavanjima.", name)
	}
	var key [24]byte
	if _, err := rand.Read(key[:]); err != nil {
		log.Fatal(err)
	}
	return base64.RawURLEncoding.EncodeToString(key[:]), true
}

func validKey(key string) bool {
	if len(key) < 16 || len(key) > 128 {
		return false
	}
	for _, c := range key {
		if !(c >= 'A' && c <= 'Z' || c >= 'a' && c <= 'z' || c >= '0' && c <= '9' || c == '_' || c == '-') {
			return false
		}
	}
	return true
}

func newHandler(publishKey, viewKey string) http.Handler {
	stream := newRelay(publishKey, viewKey)
	static, err := fs.Sub(assets, "web")
	if err != nil {
		panic(err)
	}
	mux := http.NewServeMux()
	mux.HandleFunc("GET /healthz", func(w http.ResponseWriter, _ *http.Request) {
		w.WriteHeader(http.StatusNoContent)
	})
	mux.HandleFunc("POST /api/publish", stream.publish)
	mux.HandleFunc("GET /api/watch", stream.watch)
	mux.Handle("GET /", http.FileServerFS(static))
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("X-Content-Type-Options", "nosniff")
		w.Header().Set("Referrer-Policy", "no-referrer")
		w.Header().Set("Content-Security-Policy", "default-src 'self'; img-src 'self' blob:; connect-src 'self' ws: wss:; frame-ancestors 'none'; form-action 'none'; base-uri 'none'")
		mux.ServeHTTP(w, r)
	})
}
