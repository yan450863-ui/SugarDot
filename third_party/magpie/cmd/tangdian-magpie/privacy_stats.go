package main

import (
	"net/http"
	"strconv"
	"sync/atomic"

	"github.com/yetone/magpie/internal/gateway"
)

// Only the authenticated Android socket sees this result. The engine already
// owns provider identity, persistence, reset generations and retry accounting.
const privacyResult = "X-Dsh-Local-Privacy"

type privacyWriter struct {
	http.ResponseWriter
	result  atomic.Pointer[string]
	started bool
}

func serveMobileModel(w http.ResponseWriter, r *http.Request, core http.Handler) {
	switch r.URL.Path {
	case "/v1/chat/completions", "/v1/responses", "/v1/messages":
		out := &privacyWriter{ResponseWriter: w}
		ctx := gateway.WithMobileCheck(r.Context(), func(checked bool, n int) {
			value := "disabled"
			if checked {
				value = strconv.Itoa(n)
			}
			out.result.CompareAndSwap(nil, &value)
		})
		core.ServeHTTP(out, r.WithContext(ctx))
		if !out.started {
			out.WriteHeader(http.StatusOK)
		}
	default:
		core.ServeHTTP(w, r)
	}
}

func (w *privacyWriter) Unwrap() http.ResponseWriter { return w.ResponseWriter }

func (w *privacyWriter) WriteHeader(code int) {
	if w.started {
		return
	}
	// Discard any identically named vendor header at the final write boundary.
	for k := range w.Header() {
		if http.CanonicalHeaderKey(k) == privacyResult {
			delete(w.Header(), k)
		}
	}
	if code >= 200 {
		w.started = true
		if v := w.result.Load(); v != nil {
			w.Header().Set(privacyResult, *v)
		}
	}
	w.ResponseWriter.WriteHeader(code)
}

func (w *privacyWriter) Write(p []byte) (int, error) {
	if !w.started {
		w.WriteHeader(http.StatusOK)
	}
	return w.ResponseWriter.Write(p)
}

func (w *privacyWriter) Flush() {
	if !w.started {
		w.WriteHeader(http.StatusOK)
	}
	_ = http.NewResponseController(w.ResponseWriter).Flush()
}
