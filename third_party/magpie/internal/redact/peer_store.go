package redact

import (
	"crypto/aes"
	"crypto/cipher"
	"encoding/json"
	"os"
	"sync"
	"time"

	"github.com/yetone/magpie/internal/steady"
)

const peerDomain = "tangdian-magpie/peer-mappings/v1"

type peerStore struct {
	path string
	aead cipher.AEAD
}

type peerRecord struct {
	Scope, Tag, Kind, Value string
	Score                   float64
	Expires                 time.Time
}

// Serialize disk writes without holding the lookup lock during encryption or I/O.
var peerIO sync.Mutex

// OpenPeerStore runs once before serving requests. A missing or unreadable
// snapshot starts a fresh cache without changing the placeholder key.
func OpenPeerStore(path string, storageKey []byte) error {
	block, err := aes.NewCipher(storageKey)
	if err != nil {
		return err
	}
	aead, err := cipher.NewGCMWithRandomNonce(block)
	if err != nil {
		return err
	}
	peerIO.Lock()
	defer peerIO.Unlock()
	peers.Lock()
	defer peers.Unlock()
	if peers.timer != nil {
		peers.timer.Stop()
	}
	peers.store = &peerStore{path, aead}
	peers.entries = make(map[PeerScope]map[string]*peerEntry)
	peers.count, peers.dirty = 0, false
	data, err := os.ReadFile(path)
	if os.IsNotExist(err) {
		return nil
	}
	if err != nil {
		return err
	}
	plain, err := aead.Open(nil, nil, data, []byte(peerDomain))
	if err != nil {
		return err
	}
	var records []peerRecord
	if err := json.Unmarshal(plain, &records); err != nil {
		return err
	}
	for _, r := range records {
		p := Peer(r.Scope)
		if peers.entries[p] == nil {
			peers.entries[p] = make(map[string]*peerEntry)
		}
		peers.entries[p][r.Tag] = &peerEntry{knownValue{r.Value, r.Tag, r.Kind}, r.Score, r.Expires}
		peers.count++
	}
	prunePeers()
	return nil
}

// SavePeers batches all placeholders and renewals in a collaboration message.
func SavePeers() error {
	peerIO.Lock()
	defer peerIO.Unlock()
	peers.Lock()
	store := peers.store
	if store == nil || !peers.dirty {
		peers.Unlock()
		return nil
	}
	records := make([]peerRecord, 0, peers.count)
	for p, entries := range peers.entries {
		for _, e := range entries {
			records = append(records, peerRecord{p.scope, e.p, e.kind, e.v, e.score, e.expires})
		}
	}
	peers.dirty = false
	peers.Unlock()
	plain, err := json.Marshal(records)
	if err == nil {
		data := store.aead.Seal(nil, nil, plain, []byte(peerDomain))
		err = steady.WriteFile(store.path, data, 0600)
	}
	if err != nil {
		peers.Lock()
		peers.dirty = true
		peers.Unlock()
	}
	return err
}
