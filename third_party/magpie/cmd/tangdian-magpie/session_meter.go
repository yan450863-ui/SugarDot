package main

import (
	"context"
	"fmt"
	"github.com/yetone/magpie/internal/gateway"
	"github.com/yetone/magpie/internal/provider"
	"net/http"
	"strings"
	"time"
)

type meterRequest struct {
	Sessions        []string
	End             int64
	Start           int64
	Model, Provider string
	Input, Output   int
	Balance         bool
}

func (in meterRequest) latest(routes []gateway.Route) *gateway.Route {
	var best *gateway.Route
	for i := range routes {
		r := &routes[i]
		if r.Status < 200 || r.Status >= 300 || r.Session == "" || r.ParentSession != "" || r.Time.UnixMilli() > in.End+1000 || r.Time.UnixMilli() < in.Start-1000 {
			continue
		}
		for _, session := range in.Sessions {
			if session == r.Session && (best == nil || r.Time.After(best.Time)) {
				best = r
			}
		}
	}
	return best
}

// Older sessions had no session header. Only accept one exact local record
// with the same provider, model, request interval and both token counters.
func (in meterRequest) legacy(routes []gateway.Route) *gateway.Route {
	if in.Provider == "" || in.Model == "" || in.Input <= 0 || in.Output <= 0 {
		return nil
	}
	var match *gateway.Route
	for i := range routes {
		r := &routes[i]
		if r.Session != "" || r.ParentSession != "" || r.Provider != in.Provider || r.Model != in.Model || r.Status < 200 || r.Status >= 300 || r.Time.UnixMilli() < in.Start || r.Time.UnixMilli() > in.End || r.Output != in.Output || r.Tokens-r.Output != in.Input {
			continue
		}
		if match != nil {
			return nil
		}
		match = r
	}
	return match
}

// Return only aggregate counts and the selected card's reading. Request bodies,
// prompt entries, key references and account identifiers stay inside Magpie.
func sessionMeter(core *gateway.Server) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		var in meterRequest
		if !decodeInputSize(w, r, &in, 64<<10) {
			return
		}
		out := map[string]any{}
		if in.Start <= 0 || in.End < in.Start || len(in.Sessions) == 0 {
			writeJSON(w, out)
			return
		}
		route := in.latest(core.Trace(r.Context(), 0, 0).Routes)
		if route == nil {
			_, rows, _ := gateway.History(time.UnixMilli(in.End).Format("2006-01-02"))
			route = in.latest(rows)
			if route == nil {
				route = in.legacy(rows)
			}
		}
		if route != nil {
			if p := route.Prompt; p != nil {
				parts := map[string]int{}
				for _, part := range p.Parts {
					if part.Tokens > 0 {
						parts[part.Kind] += part.Tokens
					}
				}
				out["parts"] = parts
			}
			out["provider"] = route.Provider
			if in.Balance {
				out["amount"], _ = sessionQuota(r.Context(), route)
			}
		}
		writeJSON(w, out)
	}
}

func sessionQuota(parent context.Context, r *gateway.Route) (string, bool) {
	p, err := provider.Find(r.Provider)
	if err != nil || p == nil || p.Off {
		return "", false
	}
	id, user := p.ID, ""
	if p.Account != nil {
		id, user = p.Account.UsageAgent(), p.Account.User
		if plugin, ok := strings.CutPrefix(id, "plugin:"); ok {
			id = provider.PluginID(plugin)
		}
		if id == "" || user == "" {
			return "", false
		}
	} else {
		ref := ""
		for _, u := range r.Usage {
			if u.Provider == p.ID && u.ProviderKeyID != "" {
				ref = u.ProviderKeyID
			}
		}
		if ref == "" {
			return "", false
		}
		keys := p.KeysOn()
		found := false
		for _, k := range keys {
			if provider.KeyID(k.Key) == ref {
				found = true
				if len(keys) > 1 {
					user = k.Name
					if user == "" {
						user = provider.Mask(k.Key)
					}
				}
			}
		}
		if !found {
			return "", false
		}
		if len(keys) > 1 {
			matches := 0
			for _, k := range keys {
				name := k.Name
				if name == "" {
					name = provider.Mask(k.Key)
				}
				if strings.EqualFold(name, user) {
					matches++
				}
			}
			if matches != 1 {
				return "", false
			}
		}
	}
	ctx, cancel := context.WithTimeout(parent, 12*time.Second)
	defer cancel()
	for _, q := range provider.RefreshReport(ctx, id, user, time.Now()) {
		if q.Provider != id || !strings.EqualFold(q.User, user) || q.Error != "" || q.ReadError != "" || q.AsOf != nil {
			continue
		}
		if q.Balance != "" {
			return q.Balance, true
		}
		for _, span := range q.Windows {
			if span.Limit > 0 {
				return fmt.Sprintf("%g / %g %s", max(0, span.Limit-span.Amount), span.Limit, span.Unit), true
			}
			if !span.Text && !span.Unlimited {
				return fmt.Sprintf("%.1f%%", span.Remaining), true
			}
		}
	}
	return "", true
}
