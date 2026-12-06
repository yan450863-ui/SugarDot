package provider

import (
	"bytes"
	"os"
	"path/filepath"
	"testing"
)

func TestMobileAccountStoreProtectsCredentials(t *testing.T) {
	previous := privateStore
	t.Cleanup(func() { privateStore = previous })
	if err := UsePrivateStore(make([]byte, 32)); err != nil {
		t.Fatal(err)
	}
	plain := []byte(`{"tokens":{"access_token":"fixture-access","refresh_token":"fixture-refresh"}}`)
	sealed := sealMobileAccountData(plain)
	if bytes.Contains(sealed, []byte("fixture-access")) || bytes.Contains(sealed, []byte("fixture-refresh")) {
		t.Fatal("credentials were written as plaintext")
	}
	opened, err := openMobileAccountData(sealed)
	if err != nil || !bytes.Equal(opened, plain) {
		t.Fatal("credentials did not round trip")
	}
	sealed[len(sealed)-1] ^= 1
	if _, err := openMobileAccountData(sealed); err == nil {
		t.Fatal("tampered account was accepted")
	}
	sealed[len(sealed)-1] ^= 1
	if err := UsePrivateStore(bytes.Repeat([]byte{1}, 32)); err != nil {
		t.Fatal(err)
	}
	if _, err := openMobileAccountData(sealed); err == nil {
		t.Fatal("another storage key opened the account")
	}
	privateStore = nil
	if !bytes.Equal(sealMobileAccountData(plain), plain) {
		t.Fatal("desktop storage format changed")
	}
	if _, err := openMobileAccountData(sealed); err == nil {
		t.Fatal("encrypted account was accepted without a storage key")
	}
}

func TestMobileCodexAccountPersistsEncrypted(t *testing.T) {
	isolate(t)
	previous := privateStore
	t.Cleanup(func() { privateStore = previous })
	if err := UsePrivateStore(make([]byte, 32)); err != nil {
		t.Fatal(err)
	}
	home := filepath.Join(t.TempDir(), "codex")
	plain := []byte(`{"tokens":{"access_token":"fixture-only","refresh_token":"refresh-only"}}`)
	if err := (codexStore{home: home}).write(plain); err != nil {
		t.Fatal(err)
	}
	data, err := os.ReadFile(filepath.Join(home, "auth.json"))
	if err != nil || bytes.Contains(data, []byte("fixture-only")) {
		t.Fatal("Codex account was not encrypted")
	}
	got, _, err := readCodexLogin(home, true)
	if err != nil || !bytes.Equal(bytes.TrimSpace(got), plain) {
		t.Fatal("encrypted Codex account did not reload")
	}
}
