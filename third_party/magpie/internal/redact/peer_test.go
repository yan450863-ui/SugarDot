package redact

import (
	"bytes"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestTrustedContactTags(t *testing.T) {
	a, b, room := Peer("host:first"), Peer("host:second"), Peer("room:private")
	o := Options{Personal: true}
	for _, value := range []string{"138-0013-8000", "jane.doe@acme.io"} {
		tag, n := a.Mask(value, o)
		if n != 1 || tag == value || b.Restore(tag) != tag {
			t.Fatal("contact leaked before use")
		}
		same, _ := b.Mask(value, o)
		private, _ := room.Mask(value, o)
		if same != tag || private == tag || b.Restore(tag) != value || room.Restore(tag) != tag {
			t.Fatal("contact alignment or isolation failed")
		}
	}
	const order = "订单号是 138-0013-8000"
	if out, _ := a.Mask(order, o); out != order {
		t.Fatal("known phone reused as order ID")
	}
	tag, _ := a.Mask("138-0013-8000", o)
	if out, _ := a.Mask("memo=138-0013-8000", o); out != "memo="+tag {
		t.Fatal("known contact changed placeholder outside phone field")
	}
	for _, kind := range []string{"PERSON", "PASSWORD", "SECRET"} {
		if a.put(kind, "same-value", span{by: ByRule}) == b.put(kind, "same-value", span{by: ByRule}) {
			t.Fatal("aligned", kind)
		}
	}
	blocked, _ := a.Mask("139-0013-8001", Options{Personal: true, Actions: map[string]string{"PHONE": Block}})
	if blocked == "139-0013-8001" || a.Restore(blocked) != blocked {
		t.Fatal("blocked value retained")
	}
}

func TestPeerEncryptedRestart(t *testing.T) {
	path := filepath.Join(t.TempDir(), "peers.enc")
	key := bytes.Repeat([]byte{1}, 32)
	open := func() {
		t.Helper()
		if err := OpenPeerStore(path, key); err != nil {
			t.Fatal(err)
		}
	}
	save := func() {
		t.Helper()
		if err := SavePeers(); err != nil {
			t.Fatal(err)
		}
	}
	open()
	t.Cleanup(func() {
		peers.Lock()
		defer peers.Unlock()
		if peers.timer != nil {
			peers.timer.Stop()
		}
		peers.store, peers.timer = nil, nil
		peers.entries = make(map[PeerScope]map[string]*peerEntry)
		peers.count, peers.dirty = 0, false
	})
	a, b := Peer("host:restart"), Peer("host:unrelated")
	const value = "138 0013 8088"
	tag, _ := a.Mask(value, Options{Personal: true})
	old := a.put("SECRET", "expired-canary", span{by: ByRule})
	peers.Lock()
	peers.entries[a][old].expires = time.Now().Add(-time.Hour)
	peers.entries[a][tag].expires = time.Now().Add(time.Hour)
	peers.Unlock()
	save()
	data, err := os.ReadFile(path)
	if err != nil || len(data) == 0 || bytes.Contains(data, []byte(value)) || bytes.Contains(data, []byte(tag)) || bytes.Contains(data, []byte(a.scope)) {
		t.Fatal("invalid encrypted snapshot")
	}
	open()
	before := time.Now()
	if a.Restore(old) != old || b.Restore(tag) != tag || a.Restore(tag) != value {
		t.Fatal("restart restored wrong scope or expiry")
	}
	save()
	open()
	peers.Lock()
	entry := peers.entries[a][tag]
	peers.Unlock()
	if entry == nil || entry.expires.Before(before.Add(peerLifetime)) {
		t.Fatal("renewal was lost")
	}
	if next, _ := a.Mask(value, Options{Personal: true}); next != tag {
		t.Fatal("tag changed on restart")
	}
	if OpenPeerStore(path, make([]byte, 32)) == nil || a.Restore(tag) != tag {
		t.Fatal("wrong key accepted")
	}
	data[0] ^= 1
	if err := os.WriteFile(path, data, 0600); err != nil {
		t.Fatal(err)
	}
	if OpenPeerStore(path, key) == nil || a.Restore(tag) != tag {
		t.Fatal("modified snapshot accepted")
	}
	path = filepath.Join(t.TempDir(), "missing", "peers.enc")
	open()
	a.Mask(value, Options{Personal: true})
	if SavePeers() == nil || a.Restore(tag) != value {
		t.Fatal("failed write broke memory mapping")
	}
}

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
