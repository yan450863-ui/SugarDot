package redact

import (
	"strings"
	"testing"
	"time"
)

func TestPeerIsolation(t *testing.T) {
	const phone = "13912345678"
	a, b := Peer("host:a"), Peer("room:b")
	o := Options{Personal: true, Shape: true}
	first, n := a.Mask(phone, o)
	again, _ := Peer("host:a").Mask(phone, o)
	other, _ := b.Mask(phone, o)
	global := phonePlaceholder(t, phone)
	if n != 1 || first != again || first == other || first == global || other == phone {
		t.Fatal("incorrect peer tags")
	}
	if a.Restore(strings.ToUpper(first)) != phone || b.Restore(first) != first || Restore(first, false) != first || a.Restore(global) != global {
		t.Fatal("incorrect mapping scope")
	}
	const word = "orchard-zebra-1234"
	tag := a.put("SECRET", word, span{by: ByRule})
	local, _ := a.Mask(word, Options{Secrets: true})
	outside, _ := b.Mask(word, Options{Secrets: true})
	if local != tag || outside != word {
		t.Fatal("known value crossed peer boundary")
	}
}

func TestPeerShortCustomWord(t *testing.T) {
	p := Peer("host:short")
	tag, n := p.Mask("XY", Options{Words: []string{"XY"}})
	if n != 1 || tag == "XY" || p.Restore(tag) != "XY" {
		t.Fatal("short custom word was not protected")
	}
}

func TestPeerRemembersShortNameWhenModelIsUnavailable(t *testing.T) {
	const name = "王芳"
	model := &fakeModel{values: map[string]string{name: "private_person"}}
	a, b := Peer("host:one"), Peer("host:two")
	first, n := a.Mask("请把合同发给"+name+"。", Options{Personal: true, Model: model.find})
	o := Options{Personal: true}
	tag, hits := a.Mask(name, o)
	other, _ := b.Mask(name, o)
	if n != 1 || hits != 1 || !strings.Contains(first, tag) || other != name || b.Restore(tag) != tag || a.Restore(tag) != name {
		t.Fatal("short name was lost or reused outside this peer")
	}
}

func TestPeerSlidingExpiry(t *testing.T) {
	const word = "sample-canary"
	a := Peer("host:expires")
	mask := func() string { s, _ := a.Mask(word, Options{Words: []string{word}}); return s }
	tag := mask()
	for _, use := range []func() string{mask, func() string { return a.Restore(tag) }, func() string { v, _ := a.Value(tag); return v }} {
		peers.Lock()
		peers.entries[a][tag].expires = time.Now().Add(time.Hour)
		peers.Unlock()
		before := time.Now()
		use()
		peers.Lock()
		end := peers.entries[a][tag].expires
		peers.Unlock()
		if end.Before(before.Add(7*24*time.Hour)) || end.After(time.Now().Add(7*24*time.Hour)) {
			t.Fatal("expiry not renewed for seven days")
		}
	}
	peers.Lock()
	peers.entries[a][tag].expires = time.Now()
	peers.Unlock()
	if a.Restore(tag) != tag {
		t.Fatal("expired tag restored")
	}
	if _, ok := a.Value(tag); ok {
		t.Fatal("expired value found")
	}
	if mask() != tag || a.Restore(tag) != word {
		t.Fatal("tag changed after expiry")
	}
}
