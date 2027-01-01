package redact

import (
	"crypto/hmac"
	"crypto/sha256"
	"strings"
	"sync"
	"time"
)

const peerLifetime = 7 * 24 * time.Hour

// Only the tag key survives a restart. A peer can never resolve gateway tags.
type PeerScope struct {
	key string
}

func Peer(scope string) PeerScope {
	h := hmac.New(sha256.New, key())
	h.Write([]byte("peer\x00" + scope))
	return PeerScope{key: string(h.Sum(nil))}
}

type peerEntry struct {
	knownValue
	score   float64
	expires time.Time
}

var peers = struct {
	sync.Mutex
	entries map[PeerScope]map[string]*peerEntry
	count   int
}{entries: make(map[PeerScope]map[string]*peerEntry)}

// One timer also clears idle rooms when no further requests arrive.
func expirePeers() {
	peers.Lock()
	defer peers.Unlock()
	now := time.Now()
	next := now.Add(peerLifetime)
	for scope, entries := range peers.entries {
		for tag, e := range entries {
			if !now.Before(e.expires) {
				delete(entries, tag)
				peers.count--
			} else if e.expires.Before(next) {
				next = e.expires
			}
		}
		if len(entries) == 0 {
			delete(peers.entries, scope)
		}
	}
	if peers.count > 0 {
		time.AfterFunc(time.Until(next), expirePeers)
	}
}

func (p PeerScope) put(kind, value string, f span) string {
	tag := keyedTag([]byte(p.key), kind, value)
	peers.Lock()
	defer peers.Unlock()
	now := time.Now()
	entries := peers.entries[p]
	e := entries[tag]
	if e == nil {
		if peers.count >= maxValues {
			panic("peer mapping limit reached")
		}
		if entries == nil {
			entries = make(map[string]*peerEntry)
			peers.entries[p] = entries
		}
		e = &peerEntry{knownValue: knownValue{strings.Clone(value), tag, kind}}
		entries[tag] = e
		peers.count++
		if peers.count == 1 {
			time.AfterFunc(peerLifetime, expirePeers)
		}
	} else if e.v != value {
		panic("ambiguous peer placeholder")
	}
	if !now.Before(e.expires) {
		e.score = 0
	}
	if f.by == ByModel && f.score > 0 {
		e.score = max(e.score, f.score)
	} else if f.by != ByKnown {
		e.score = ruleFound
	}
	e.expires = now.Add(peerLifetime)
	return tag
}

func (p PeerScope) knownSpans(s string, o Options) []span {
	const prefix = len("王芳") // two Han characters
	if !o.Secrets && !o.Personal || len(s) < prefix {
		return nil
	}
	known := make(map[string][]knownValue)
	scores := make(map[string]float64)
	peers.Lock()
	now := time.Now()
	for _, e := range peers.entries[p] {
		if !now.Before(e.expires) || e.kind == "TERM" || len(e.v) < prefix {
			continue
		}
		if len(e.v) < minKnown && (e.kind != "PERSON" || !hasHan(e.v)) {
			continue
		}
		head := e.v[:prefix]
		known[head] = append(known[head], e.knownValue)
		scores[e.v] = max(scores[e.v], e.score)
	}
	peers.Unlock()
	return matchKnown(s, o, known, scores, nil, prefix)
}

func (p PeerScope) Mask(text string, o Options) (string, int) {
	o.peer = &p
	return mask(text, withModel(o, []string{text}), nil, false)
}

func (p PeerScope) Value(tag string) (string, bool) {
	peers.Lock()
	defer peers.Unlock()
	e := peers.entries[p][tag]
	now := time.Now()
	if e == nil || !now.Before(e.expires) {
		return "", false
	}
	e.expires = now.Add(peerLifetime)
	return e.v, true
}

func (p PeerScope) Restore(text string) string {
	return restoreTags(text, false, nil, p.Value)
}
