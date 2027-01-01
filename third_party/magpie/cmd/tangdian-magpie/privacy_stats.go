package main

import (
	"fmt"
	"net/http"
	"strconv"
	"sync/atomic"
	"time"

	"github.com/yetone/magpie/internal/gateway"
	"github.com/yetone/magpie/internal/masking"
	"github.com/yetone/magpie/internal/redact"
)

// Only the authenticated Android socket sees this result. The engine already
// owns provider identity, persistence, reset generations and retry accounting.
const privacyResult = "X-Dsh-Local-Privacy"
const privacyDetails = "X-Dsh-Privacy-Metrics"

type mobileReport struct{ result, details string }

type privacyWriter struct {
	http.ResponseWriter
	result  atomic.Pointer[mobileReport]
	started bool
}

func serveMobileModel(w http.ResponseWriter, r *http.Request, core http.Handler) {
	switch r.URL.Path {
	case "/v1/chat/completions", "/v1/responses", "/v1/messages":
		out := &privacyWriter{ResponseWriter: w}
		var m redact.MobileMetrics
		ctx := gateway.WithMobileCheck(masking.WithMobileMetrics(r.Context(), &m), func(checked bool, n int, took time.Duration) {
			value := mobileReport{result: "disabled"}
			if checked {
				value.result = strconv.Itoa(n)
				model := 0 // 0 rules only, 1 complete, 2 fallback
				if m.Fallback.Load() {
					model = 2
				} else if m.Model.Load() {
					model = 1
				}
				value.details = fmt.Sprintf("%d %d %d %d %d %d", took.Microseconds(), m.Tokens.Load(), m.Reused.Load(), m.Lookups.Load(), m.Hits.Load(), model)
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
		if key := http.CanonicalHeaderKey(k); key == privacyResult || key == privacyDetails {
			delete(w.Header(), k)
		}
	}
	if code >= 200 {
		w.started = true
		if v := w.result.Load(); v != nil {
			w.Header().Set(privacyResult, v.result)
			if v.details != "" {
				w.Header().Set(privacyDetails, v.details)
			}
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
