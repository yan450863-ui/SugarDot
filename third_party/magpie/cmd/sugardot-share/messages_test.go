package main

import (
	"encoding/json"
	"github.com/tidwall/gjson"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func TestCloud(t *testing.T) {
	srv := httptest.NewTLSServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/v1/models" {
			if r.Header.Get("Authorization") != "Bearer test-key" && r.Header.Get("x-api-key") != "test-key" {
				t.Error("key")
			}
			io.WriteString(w, `{"data":[{"id":"alpha"},{"id":"alpha"}]}`)
			return
		}
		if r.URL.Path != "/v1/messages" || r.Header.Get("Authorization") != "" || r.Header.Get("x-api-key") != "test-key" || r.Header.Get("anthropic-version") == "" {
			t.Error("protocol")
		}
		raw, _ := io.ReadAll(r.Body)
		v := gjson.ParseBytes(raw)
		if v.Get("system").Str != "rules" || v.Get("messages.1.content.0.type").Str != "tool_use" || v.Get("messages.2.content.0.tool_use_id").Str != "id1" || v.Get("tools.0.name").Str != "read" {
			t.Error("tool request")
		}
		io.WriteString(w, `{"id":"a","content":[{"type":"text","text":"ok"},{"type":"tool_use","name":"read","id":"id2","input":{}}],"stop_reason":"tool_use","usage":{"input_tokens":4,"output_tokens":2,"cache_read_input_tokens":3}}`)
	}))
	defer srv.Close()
	old := client
	client = srv.Client()
	defer func() { client = old }()
	c := config{Bind: "127.0.0.1", Endpoint: srv.URL + "/v1", Key: "test-key"}
	for _, p := range []string{"openai", "anthropic"} {
		c.Protocol = p
		if !c.valid() {
			t.Fatal("valid")
		}
		ids, e := c.discover()
		if e != nil || len(ids) != 1 || ids[0] != "alpha" {
			t.Fatal("catalog")
		}
	}
	var m map[string]json.RawMessage
	json.Unmarshal([]byte(`{"model":"alpha","messages":[{"role":"system","content":"rules"},{"role":"user","content":"hi"},{"role":"assistant","tool_calls":[{"id":"id1","function":{"name":"read","arguments":"{}"}}]},{"role":"tool","tool_call_id":"id1","content":"ok"}],"tools":[{"type":"function","function":{"name":"read"}}]}`), &m)
	b, e := messagesRequest(m)
	if e != nil {
		t.Fatal(e)
	}
	r, e := c.call(t.Context(), "/messages", strings.NewReader(string(b)))
	if e != nil {
		t.Fatal(e)
	}
	defer r.Body.Close()
	w := httptest.NewRecorder()
	messagesReply(w, r.Body, "json", "alpha")
	v := gjson.Parse(w.Body.String())
	if v.Get("usage.total_tokens").Int() != 9 || v.Get("choices.0.message.tool_calls.0.id").Str != "id2" || v.Get("choices.0.finish_reason").Str != "tool_calls" {
		t.Fatal(w.Body.String())
	}
	c.Endpoint = "http://example.org/v1"
	if c.valid() {
		t.Fatal("cleartext")
	}
}
func TestMessagesStream(t *testing.T) {
	input := `data: {"type":"message_start","message":{"id":"a","usage":{"input_tokens":2}}}

data: {"type":"content_block_delta","delta":{"type":"text_delta","text":"hello"}}

data: {"type":"content_block_start","index":1,"content_block":{"type":"tool_use","id":"b","name":"read"}}

data: {"type":"content_block_delta","index":1,"delta":{"type":"input_json_delta","partial_json":"{}"}}

data: {"type":"message_delta","delta":{"stop_reason":"tool_use"},"usage":{"output_tokens":4}}

data: {"type":"message_stop"}
`
	w := httptest.NewRecorder()
	messagesReply(w, strings.NewReader(input), "text/event-stream", "alpha")
	for _, want := range []string{"hello", "tool_calls", "read", "{}", `"total_tokens":6`, "[DONE]"} {
		if !w.Flushed || !strings.Contains(w.Body.String(), want) {
			t.Fatal(w.Body.String())
		}
	}
}
