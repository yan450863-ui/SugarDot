package gateway

import (
	"context"
	"slices"
	"time"

	"github.com/yetone/magpie/internal/provider"
)

type mobileCompactionKey struct{}

// WithMobileCompaction marks the authenticated Android socket, not a client header.
func WithMobileCompaction(ctx context.Context) context.Context {
	return context.WithValue(ctx, mobileCompactionKey{}, true)
}

// MobileNativeCompaction only offers a fixed Responses route to the mobile engine.
func MobileNativeCompaction(p provider.Provider, model string) bool {
	// Evaluate the wire on a copy. Never change the desktop opt-in or saved provider.
	p.NativeCompaction = true
	return model != "" && p.MobileModelAPI(model) != provider.Chat && p.On() && p.CompactsOn(model) && p.Account == nil &&
		!p.IsPlugin() && !p.IsRemoteMagpie() && p.Key != "" && p.AnonymousKey() == "" &&
		len(p.Keys) == 0 && len(p.Fallback) == 0 && len(p.Speaks()) == 1 &&
		(p.KeyProtocol == "" || p.KeyProtocol == provider.Responses) &&
		(p.Routing == "" || p.Routing == provider.Ordered)
}

func mobileCheckpointOK(p provider.Provider, model string, original, body []byte, cp checkpointWriter, known, compact bool) bool {
	seals := sealedCompactions(body)
	if !slices.Equal(seals, sealedCompactions(original)) {
		return false
	}
	if compact {
		return len(seals) == 0
	}
	age := time.Since(cp.At)
	return len(seals) == 1 && known && cp.Provider == p.ID && cp.Model == model &&
		cp.Endpoint == checkpointKey(p.Base(provider.Responses)) && age >= 0 && age < 5*time.Minute &&
		cp.Who == (candidate{p: p, model: model}).who()
}
