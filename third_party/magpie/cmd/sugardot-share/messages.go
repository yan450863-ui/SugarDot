package main

import (
	"bufio"
	"encoding/json"
	"errors"
	"fmt"
	"github.com/tidwall/gjson"
	"io"
	"net/http"
	"strings"
	"time"
)

type obj = map[string]any

var unsupported = errors.New("unsupported Messages content or option")

func messagesRequest(m map[string]json.RawMessage) ([]byte, error) {
	raw, _ := json.Marshal(m)
	src := gjson.ParseBytes(raw)
	out := obj{"max_tokens": 4096}
	for _, k := range []string{"model", "stream", "temperature", "top_p", "max_tokens"} {
		if v := m[k]; v != nil {
			out[k] = v
		}
	}
	if v := m["max_completion_tokens"]; v != nil {
		out["max_tokens"] = v
	}
	if m["response_format"] != nil || m["reasoning_effort"] != nil {
		return nil, unsupported
	}
	if v := src.Get("stop"); v.Exists() {
		if v.IsArray() {
			out["stop_sequences"] = v.Value()
		} else if v.Type == gjson.String {
			out["stop_sequences"] = []string{v.Str}
		}
	}
	var system []string
	var msgs []obj
	for _, r := range src.Get("messages").Array() {
		role := r.Get("role").Str
		content := r.Get("content")
		var parts []obj
		switch role {
		case "system", "developer":
			if content.Type != gjson.String {
				return nil, unsupported
			}
			system = append(system, content.Str)
			continue
		case "tool":
			id := r.Get("tool_call_id").Str
			if id == "" || content.Type != gjson.String {
				return nil, unsupported
			}
			role = "user"
			parts = append(parts, obj{"type": "tool_result", "tool_use_id": id, "content": content.Str})
		case "assistant", "user":
			if content.Type == gjson.String {
				if content.Str != "" {
					parts = append(parts, obj{"type": "text", "text": content.Str})
				}
			} else if content.IsArray() {
				for _, b := range content.Array() {
					switch b.Get("type").Str {
					case "text":
						parts = append(parts, obj{"type": "text", "text": b.Get("text").Str})
					case "image_url":
						mime, data, ok := strings.Cut(b.Get("image_url.url").Str, ";base64,")
						if !ok || !strings.HasPrefix(mime, "data:image/") {
							return nil, unsupported
						}
						parts = append(parts, obj{"type": "image", "source": obj{"type": "base64", "media_type": mime[5:], "data": data}})
					default:
						return nil, unsupported
					}
				}
			} else if content.Type != gjson.Null {
				return nil, unsupported
			}
			for _, call := range r.Get("tool_calls").Array() {
				args := call.Get("function.arguments").Str
				id, name := call.Get("id").Str, call.Get("function.name").Str
				if role != "assistant" || id == "" || name == "" || !gjson.Valid(args) || !gjson.Parse(args).IsObject() {
					return nil, unsupported
				}
				parts = append(parts, obj{"type": "tool_use", "id": id, "name": name, "input": json.RawMessage(args)})
			}
		default:
			return nil, unsupported
		}
		if len(parts) == 0 {
			return nil, unsupported
		}
		msgs = append(msgs, obj{"role": role, "content": parts})
	}
	if len(msgs) == 0 {
		return nil, unsupported
	}
	out["messages"] = msgs
	if len(system) > 0 {
		out["system"] = strings.Join(system, string([]byte{10, 10}))
	}
	var defs []obj
	for _, t := range src.Get("tools").Array() {
		if t.Get("type").Str != "function" || t.Get("function.name").Str == "" {
			return nil, unsupported
		}
		schema := t.Get("function.parameters").Value()
		if schema == nil {
			schema = obj{"type": "object"}
		}
		defs = append(defs, obj{"name": t.Get("function.name").Str, "description": t.Get("function.description").Str, "input_schema": schema})
	}
	if len(defs) > 0 {
		out["tools"] = defs
		choice := obj{"type": "auto"}
		if v := src.Get("tool_choice"); v.Exists() {
			switch v.String() {
			case "auto":
			case "required":
				choice["type"] = "any"
			case "none":
				choice["type"] = "none"
			default:
				name := v.Get("function.name").Str
				if name == "" {
					return nil, unsupported
				}
				choice = obj{"type": "tool", "name": name}
			}
		}
		if string(m["parallel_tool_calls"]) == "false" && choice["type"] != "none" {
			choice["disable_parallel_tool_use"] = true
		}
		out["tool_choice"] = choice
	}
	return json.Marshal(out)
}
func finishReason(stop string) string {
	switch stop {
	case "tool_use":
		return "tool_calls"
	case "max_tokens":
		return "length"
	case "refusal":
		return "content_filter"
	}
	return "stop"
}
func usage(u gjson.Result, output int64) obj {
	cached := u.Get("cache_read_input_tokens").Int()
	n := u.Get("input_tokens").Int() + cached + u.Get("cache_creation_input_tokens").Int()
	return obj{"prompt_tokens": n, "completion_tokens": output, "total_tokens": n + output, "prompt_tokens_details": obj{"cached_tokens": cached}}
}
func messagesReply(w http.ResponseWriter, body io.Reader, typ, model string) {
	now := time.Now().Unix()
	if typ != "text/event-stream" {
		raw, err := io.ReadAll(io.LimitReader(body, 32<<20))
		v := gjson.ParseBytes(raw)
		if err != nil || !gjson.ValidBytes(raw) || v.Get("id").Str == "" || !v.Get("content").IsArray() {
			http.Error(w, "invalid Messages reply", 502)
			return
		}
		var text strings.Builder
		var calls []obj
		for _, b := range v.Get("content").Array() {
			switch b.Get("type").Str {
			case "text":
				text.WriteString(b.Get("text").Str)
			case "tool_use":
				calls = append(calls, obj{"id": b.Get("id").Str, "type": "function", "function": obj{"name": b.Get("name").Str, "arguments": b.Get("input").Raw}})
			}
		}
		msg := obj{"role": "assistant", "content": text.String()}
		if len(calls) > 0 {
			msg["tool_calls"] = calls
		}
		w.Header().Set("Content-Type", "application/"+"json")
		json.NewEncoder(w).Encode(obj{"id": v.Get("id").Str, "object": "chat.completion", "created": now, "model": model, "choices": []obj{{"index": 0, "message": msg, "finish_reason": finishReason(v.Get("stop_reason").Str)}}, "usage": usage(v.Get("usage"), v.Get("usage.output_tokens").Int())})
		return
	}
	w.Header().Set("Content-Type", typ)
	id := ""
	var counts gjson.Result
	var output int64
	reason := ""
	indices := map[int64]int{}
	emit := func(delta obj, finish any) {
		chunk := obj{"id": id, "created": now, "object": "chat.completion.chunk", "model": model, "choices": []obj{{"index": 0, "delta": delta, "finish_reason": finish}}}
		if finish != nil {
			chunk["usage"] = usage(counts, output)
		}
		b, _ := json.Marshal(chunk)
		fmt.Fprintf(w, "data: %s\n\n", b)
		http.NewResponseController(w).Flush()
	}
	scan := bufio.NewScanner(body)
	scan.Buffer(make([]byte, 4096), 16<<20)
	for scan.Scan() {
		s, ok := strings.CutPrefix(scan.Text(), "data:")
		if !ok {
			continue
		}
		if !gjson.Valid(s) {
			break
		}
		ev := gjson.Parse(s)
		idx := ev.Get("index").Int()
		switch ev.Get("type").Str {
		case "message_start":
			id = ev.Get("message.id").Str
			counts = ev.Get("message.usage")
			emit(obj{"role": "assistant"}, nil)
		case "content_block_start":
			b := ev.Get("content_block")
			if b.Get("type").Str == "tool_use" {
				i := len(indices)
				indices[idx] = i
				emit(obj{"tool_calls": []obj{{"index": i, "id": b.Get("id").Str, "type": "function", "function": obj{"name": b.Get("name").Str, "arguments": ""}}}}, nil)
			} else if b.Get("text").Str != "" {
				emit(obj{"content": b.Get("text").Str}, nil)
			}
		case "content_block_delta":
			if ev.Get("delta.type").Str == "text_delta" {
				emit(obj{"content": ev.Get("delta.text").Str}, nil)
			} else if ev.Get("delta.type").Str == "input_json_delta" {
				i, ok := indices[idx]
				if !ok {
					panic(http.ErrAbortHandler)
				}
				emit(obj{"tool_calls": []obj{{"index": i, "function": obj{"arguments": ev.Get("delta.partial_json").Str}}}}, nil)
			}
		case "message_delta":
			output = ev.Get("usage.output_tokens").Int()
			reason = ev.Get("delta.stop_reason").Str
		case "message_stop":
			if id == "" || reason == "" {
				panic(http.ErrAbortHandler)
			}
			emit(obj{}, finishReason(reason))
			io.WriteString(w, "data: [DONE]\n\n")
			return
		case "error":
			panic(http.ErrAbortHandler)
		}
	}
	panic(http.ErrAbortHandler)
}
