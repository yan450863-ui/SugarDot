package main

import (
	"testing"

	"github.com/yetone/magpie/internal/provider"
)

func TestMobileKeyDraftOrder(t *testing.T) {
	useFixtureStore(t)
	p := provider.Provider{ID: "key-order", Name: "Keys", Chat: "https://example.test/v1", Key: "fixture-a", KeyWeight: 4,
		Keys: []provider.KeyAccount{{Key: "fixture-b", Weight: 2}}}
	if err := provider.Save(p); err != nil {
		t.Fatal(err)
	}
	a, b := provider.KeyID(p.Key), provider.KeyID(p.Keys[0].Key)
	in := vendorEdit{vendor: vendorOf(p), KeyDraft: &provider.MobileKeyDraft{Original: []string{a, b}, Rows: []provider.MobileKeyRow{
		{Ref: b, On: true, Protocol: provider.Chat}, {Secret: "fixture-c", On: false}, {Ref: a, On: true},
	}}}
	draft, err := draftProvider(in)
	if err != nil {
		t.Fatal(err)
	}
	before, err := provider.Find(p.ID)
	if err != nil || before.Key != p.Key {
		t.Fatal("draft changed saved keys")
	}
	if err := provider.Save(*draft); err != nil {
		t.Fatal(err)
	}
	saved, err := provider.Find(p.ID)
	if err != nil {
		t.Fatal(err)
	}
	keys := saved.KeysOn()
	if len(keys) != 2 || keys[0].Key != "fixture-b" || keys[0].Weight != 2 || keys[0].Protocol != provider.Chat || keys[1].Weight != 4 || len(saved.Keys) != 2 {
		t.Fatal("key priority or metadata lost")
	}
	if _, err := draftProvider(in); err == nil {
		t.Fatal("accepted stale key list")
	}
}
