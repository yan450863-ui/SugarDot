package main

import (
	"context"
	"errors"
	"github.com/yetone/magpie/internal/catalog"
	"testing"
)

func TestListingFailure(t *testing.T) {
	for err, want := range map[error]string{catalog.ListsFailed{Status: &catalog.ListError{Status: 401}}: "listing_auth", &catalog.ListError{Status: 404}: "listing_address", &catalog.ListError{Status: 502}: "listing_upstream", errors.New("proxyconnect tcp: private"): "listing_proxy", errors.New("lookup private"): "listing_dns", errors.New("x509: private"): "listing_tls", context.DeadlineExceeded: "listing_timeout", errors.New("private"): "listing_unknown"} {
		if got := listingFailure(err); got != want {
			t.Errorf("got %q want %q", got, want)
		}
	}
}
