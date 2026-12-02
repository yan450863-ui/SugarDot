package provider

import (
	"crypto/aes"
	"crypto/cipher"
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
