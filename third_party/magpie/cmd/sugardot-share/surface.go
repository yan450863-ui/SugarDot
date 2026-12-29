package main

import (
	"bytes"
	"context"
	"crypto/subtle"
	"encoding/json"
	"github.com/yetone/magpie/internal/access"
	"io"
	"net/http"
	"net/netip"
	"strings"
	"time"
)

func (c config) handler(secret string) http.Handler {
	allowed := map[string]bool{}
	data := []map[string]any{}
	for _, id := range c.Models {
		if (modelID.MatchString(id) || c.routes[id].id != "") && !allowed[id] {
			allowed[id] = true
			row := map[string]any{"id": id, "object": "model", "owned_by": "SugarDot"}
			d := c.Defaults[id]
			if d.Context > 0 {
				row["context_window"] = d.Context
			}
			if d.Effort != "" {
				row["reasoning_effort"] = d.Effort
			}
			data = append(data, row)
		}
	}
	slots := make(chan struct{}, 4)
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		addr, err := netip.ParseAddrPort(r.RemoteAddr)
		if err != nil || !(addr.Addr().IsPrivate() || addr.Addr().IsLoopback()) || r.Header.Get("Origin") != "" {
			http.Error(w, "private network only", 403)
			return
		}
		token, ok := strings.CutPrefix(r.Header.Get("Authorization"), "Bearer ")
		if !ok || token == "" || subtle.ConstantTimeCompare([]byte(token), []byte(secret)) != 1 {
			http.Error(w, "missing key", 401)
			return
		}
		if _, ok := access.Authenticate(token); !ok {
			http.Error(w, "invalid key", 401)
			return
		}
		w.Header().Set("Cache-Control", "no-store")
		if r.Method == "GET" && r.URL.Path == "/v1/models" {
			w.Header().Set("Content-Type", "application/json")
			json.NewEncoder(w).Encode(map[string]any{"object": "list", "data": data})
			return
		}
		if r.Method != "POST" || r.URL.Path != "/v1/chat/completions" {
			http.NotFound(w, r)
			return
		}
		select {
		case slots <- struct{}{}:
			defer func() { <-slots }()
		default:
			http.Error(w, "busy", 429)
			return
		}
		body, err := io.ReadAll(http.MaxBytesReader(w, r.Body, 16<<20))
		var msg map[string]json.RawMessage
		var id string
		if err != nil || json.Unmarshal(body, &msg) != nil || json.Unmarshal(msg["model"], &id) != nil || !allowed[id] {
			http.Error(w, "model unavailable", 400)
			return
		}
		clean := map[string]json.RawMessage{}
		for _, k := range strings.Fields("model messages stream stream_options tools tool_choice parallel_tool_calls temperature max_tokens max_completion_tokens top_p stop frequency_penalty presence_penalty seed reasoning_effort response_format") {
			if v, ok := msg[k]; ok {
				clean[k] = v
			}
		}
		if len(clean["messages"]) == 0 {
			http.Error(w, "missing messages", 400)
			return
		}
		upstream := c
		if t, ok := c.routes[id]; ok {
			upstream = t.provider
			clean["model"], _ = json.Marshal(t.id)
		}
		if effort := c.Defaults[id].Effort; effort != "" && clean["reasoning_effort"] == nil && upstream.Protocol != "anthropic" {
			clean["reasoning_effort"], _ = json.Marshal(effort)
		}
		path := "/chat/completions"
		if upstream.Protocol == "anthropic" {
			path = "/messages"
			body, err = messagesRequest(clean)
			if err != nil {
				http.Error(w, err.Error(), 400)
				return
			}
		} else {
			body, _ = json.Marshal(clean)
		}
		ctx, cancel := context.WithTimeout(r.Context(), 15*time.Minute)
		defer cancel()
		res, err := upstream.call(ctx, path, bytes.NewReader(body))
		if err != nil {
			http.Error(w, "model offline", 502)
			return
		}
		defer res.Body.Close()
		if res.StatusCode != 200 {
			code := res.StatusCode
			if code < 400 {
				code = 502
			}
			http.Error(w, "model request failed", code)
			return
		}
		typ := strings.Split(res.Header.Get("Content-Type"), ";")[0]
		if typ != "text/event-stream" && typ != "application/json" {
			http.Error(w, "unexpected model response", 502)
			return
		}
		if upstream.Protocol == "anthropic" {
			messagesReply(w, res.Body, typ, id)
			return
		}
		w.Header().Set("Content-Type", typ)
		buf := make([]byte, 32<<10)
		for {
			n, e := res.Body.Read(buf)
			if n > 0 {
				if _, err = w.Write(buf[:n]); err != nil {
					return
				}
				if typ == "text/event-stream" {
					http.NewResponseController(w).Flush()
				}
			}
			if e != nil {
				if e != io.EOF {
					panic(http.ErrAbortHandler)
				}
				return
			}
		}
	})
}
