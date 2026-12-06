package provider

import (
	"bytes"
	"crypto/aes"
	"crypto/cipher"
	"errors"
)

// The Android entry point installs this before reading providers. The desktop
// entry point keeps the upstream store format.
var privateStore cipher.AEAD

func UsePrivateStore(key []byte) error {
	block, err := aes.NewCipher(key)
	if err != nil {
		return err
	}
	store, err := cipher.NewGCMWithRandomNonce(block)
	if err == nil {
		privateStore = store
	}
	return err
}

func openProviderData(b []byte) ([]byte, error) {
	if privateStore != nil {
		return privateStore.Open(nil, nil, b, []byte("tangdian-magpie/providers"))
	}
	return b, nil
}

func sealProviderData(b []byte) []byte {
	if privateStore != nil {
		return privateStore.Seal(nil, nil, b, []byte("tangdian-magpie/providers"))
	}
	return b
}

// The phone has no Codex CLI sharing these files. Its remembered accounts
// and active Codex credential use the existing Keystore-derived storage key.
var mobileAccountPrefix = []byte("TDAC1\n")

func openMobileAccountData(b []byte) ([]byte, error) {
	if !bytes.HasPrefix(b, mobileAccountPrefix) {
		return b, nil
	}
	if privateStore == nil {
		return nil, errors.New("private account storage is unavailable")
	}
	return privateStore.Open(nil, nil, b[len(mobileAccountPrefix):], []byte("tangdian-magpie/accounts"))
}

func sealMobileAccountData(b []byte) []byte {
	if privateStore == nil {
		return b
	}
	return privateStore.Seal(bytes.Clone(mobileAccountPrefix), nil, b, []byte("tangdian-magpie/accounts"))
}
