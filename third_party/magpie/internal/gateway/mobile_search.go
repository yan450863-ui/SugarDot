package gateway

import (
	"context"
	"encoding/json"
	"errors"
	"net"
	"net/http"
	"strings"
	"time"

	"github.com/yetone/magpie/internal/provider"
)

// MobileSearch is used only behind the Android service's authenticated socket.
// It returns the search core's citations and exposes no general MCP tools.
type mobileSearchTarget struct{}

func (s *Server) MobileSearch(w http.ResponseWriter, r *http.Request) {
	_, _, modelReady := searcher()
	ready := searchServed() && (modelReady || len(provider.SearchAPIs()) > 0)
	w.Header().Set("Cache-Control", "no-store")
	if r.Method == http.MethodGet {
		writeJSON(w, http.StatusOK, map[string]bool{"ready": ready})
		return
	}
	if r.Method != http.MethodPost {
		w.WriteHeader(http.StatusMethodNotAllowed)
		return
	}
	if !searchServed() {
		writeJSON(w, http.StatusServiceUnavailable, map[string]string{"code": "no_source"})
		return
	}
	var request struct {
		Query  string `json:"query"`
		Target string `json:"target"`
		Count  int    `json:"count"`
	}
	body, ok := readMCPBody(w, r, 64<<10)
	if !ok {
		return
	}
	err := json.Unmarshal(body, &request)
	query := strings.TrimSpace(request.Query)
	if err != nil || query == "" || len(query) > 32_000 || request.Count < 1 || request.Count > 20 {
		writeJSON(w, http.StatusBadRequest, map[string]string{"code": "invalid_query"})
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 32*time.Second)
	defer cancel()
	ctx = context.WithValue(withSearchCount(ctx, request.Count), searchForKey{}, &CallFor{Agent: "SugarDot", MCP: true})
	if request.Target != "" {
		ctx = context.WithValue(ctx, mobileSearchTarget{}, request.Target)
	} else if !ready {
		writeJSON(w, 503, map[string]string{"code": "no_source"})
		return
	}
	_, hits, err := s.webSearch(ctx, query)
	if err != nil {
		status, code := mobileSearchError(ctx, err)
		writeJSON(w, status, map[string]string{"code": code})
		return
	}
	if len(hits) > request.Count {
		hits = hits[:request.Count]
	}
	if hits == nil {
		hits = []Hit{}
	}
	writeJSON(w, http.StatusOK, map[string]any{"sources": hits})
}

func mobileSearchError(ctx context.Context, err error) (int, string) {
	var refused searchRefused
	var network net.Error
	switch {
	case errors.Is(err, errNoSearcher), errors.Is(err, errSearchOff):
		return http.StatusServiceUnavailable, "no_source"
	case errors.As(err, &refused):
		switch refused.status {
		case 429:
			return http.StatusTooManyRequests, "rate_limited"
		case 401, 403:
			return http.StatusForbidden, "upstream_credentials"
		default:
			return http.StatusPaymentRequired, "upstream_quota"
		}
	case errors.Is(ctx.Err(), context.DeadlineExceeded), errors.Is(err, context.DeadlineExceeded):
		return http.StatusGatewayTimeout, "timeout"
	case errors.As(err, &network):
		return http.StatusBadGateway, "network"
	default:
		return http.StatusBadGateway, "upstream"
	}
}
