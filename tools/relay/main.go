package main

import (
	"crypto/rand"
	"crypto/subtle"
	"fmt"
	"log"
	"net/http"
	"os"
	"regexp"
	"strings"
	"sync"
	"time"

	"github.com/gorilla/websocket"
)

// One in-memory room per device. Only an authorized desktop can register it.
type room struct {
	listener *websocket.Conn
	notify   sync.Mutex
	pending  map[string]chan *websocket.Conn
	count    int
	done     chan struct{}
}

var (
	mu      sync.Mutex
	rooms   = map[string]*room{}
	token   = regexp.MustCompile("^[A-Za-z0-9_-]{43}$")
	upgrade = websocket.Upgrader{HandshakeTimeout: 5 * time.Second}
	hostKey = os.Getenv("CONNECT_KEY")
)

func main() {
	if !token.MatchString(hostKey) {
		log.Fatal("CONNECT_KEY missing or invalid")
	}
	mux := http.NewServeMux()
	mux.HandleFunc("GET /health", func(w http.ResponseWriter, r *http.Request) { fmt.Fprintln(w, "sugar-connect") })
	mux.HandleFunc("GET /v1/{role}", relay)
	mux.HandleFunc("GET /v1/accept/{id}", relay)
	s := http.Server{Addr: "127.0.0.1:18743", Handler: mux, ReadHeaderTimeout: 5 * time.Second, IdleTimeout: 60 * time.Second}
	log.Fatal(s.ListenAndServe())
}

func relay(w http.ResponseWriter, r *http.Request) {
	auth, ok := strings.CutPrefix(r.Header.Get("Authorization"), "Bearer ")
	grant, key, _ := strings.Cut(auth, ".")
	role, id := r.PathValue("role"), r.PathValue("id")
	if !ok || !token.MatchString(grant) || r.Header.Get("Origin") != "" || !websocket.IsWebSocketUpgrade(r) {
		http.NotFound(w, r)
		return
	}
	if role == "listen" {
		if subtle.ConstantTimeCompare([]byte(key), []byte(hostKey)) != 1 {
			http.NotFound(w, r)
			return
		}
		ws, err := upgrade.Upgrade(w, r, nil)
		if err != nil {
			return
		}
		listen(grant, ws)
		return
	}
	mu.Lock()
	rm := rooms[grant]
	if rm == nil {
		mu.Unlock()
		w.WriteHeader(503)
		return
	}
	if id != "" {
		ch := rm.pending[id]
		delete(rm.pending, id)
		mu.Unlock()
		if ch == nil {
			w.WriteHeader(409)
			return
		}
		ws, err := upgrade.Upgrade(w, r, nil)
		if err != nil {
			return
		}
		select {
		case ch <- ws:
		case <-rm.done:
			ws.Close()
		case <-time.After(15 * time.Second):
			ws.Close()
		}
		return
	}
	if role != "phone" || rm.count >= 8 {
		mu.Unlock()
		w.WriteHeader(503)
		return
	}
	var b [16]byte
	rand.Read(b[:])
	id = fmt.Sprintf("%x-%x-%x-%x-%x", b[:4], b[4:6], b[6:8], b[8:10], b[10:])
	ch := make(chan *websocket.Conn)
	rm.count++
	rm.pending[id] = ch
	mu.Unlock()
	defer func() { mu.Lock(); rm.count--; delete(rm.pending, id); mu.Unlock() }()
	phone, err := upgrade.Upgrade(w, r, nil)
	if err != nil {
		return
	}
	defer phone.Close()
	if rm.send(id) != nil {
		return
	}
	select {
	case desktop := <-ch:
		go forward(phone, desktop)
		forward(desktop, phone)
	case <-rm.done:
	case <-time.After(15 * time.Second):
	}
}

func (rm *room) send(text string) error {
	rm.notify.Lock()
	defer rm.notify.Unlock()
	rm.listener.SetWriteDeadline(time.Now().Add(5 * time.Second))
	return rm.listener.WriteMessage(websocket.TextMessage, []byte(text))
}
func listen(grant string, ws *websocket.Conn) {
	defer ws.Close()
	rm := &room{listener: ws, pending: make(map[string]chan *websocket.Conn), done: make(chan struct{})}
	mu.Lock()
	old := rooms[grant]
	rooms[grant] = rm
	mu.Unlock()
	if old != nil {
		old.listener.Close()
	}
	defer func() {
		mu.Lock()
		if rooms[grant] == rm {
			delete(rooms, grant)
		}
		close(rm.done)
		mu.Unlock()
	}()
	ws.SetReadLimit(16)
	for {
		ws.SetReadDeadline(time.Now().Add(70 * time.Second))
		kind, data, err := ws.ReadMessage()
		if err != nil || kind != websocket.TextMessage || string(data) != "ping" || rm.send("pong") != nil {
			return
		}
	}
}

func forward(src, dst *websocket.Conn) {
	defer src.Close()
	defer dst.Close()
	src.SetReadLimit(65536)
	for {
		src.SetReadDeadline(time.Now().Add(120 * time.Second))
		kind, data, err := src.ReadMessage()
		if err != nil || kind != websocket.BinaryMessage {
			return
		}
		dst.SetWriteDeadline(time.Now().Add(20 * time.Second))
		if dst.WriteMessage(kind, data) != nil {
			return
		}
	}
}
