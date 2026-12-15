package pii

import (
	"context"
	"sync"
	"time"

	"github.com/yetone/magpie/internal/redact"
)

const MobileResultRetentionDays = 1

const mobileResultCacheCapacity = 1024

var mobileReaders = struct {
	sync.Mutex
	readers map[string]*backend
	until   time.Time
	days    int
}{}

func ClearMobileResults() {
	mobileReaders.Lock()
	defer mobileReaders.Unlock()
	mobileReaders.readers = nil
}

func MobileFind(ctx context.Context, id string, texts []string, days int) ([][]redact.Found, error) {
	base := guardBackend
	if id == PrivacyFilter {
		base = pf
	}
	mobileReaders.Lock()
	if mobileReaders.readers == nil || time.Now().After(mobileReaders.until) || mobileReaders.days != days {
		mobileReaders.readers = make(map[string]*backend)
		mobileReaders.days = days
		mobileReaders.until = time.Now().Add(time.Duration(days) * 24 * time.Hour)
	}
	reader := mobileReaders.readers[id]
	if reader == nil {
		reader = &backend{turn: base.turn, waiting: base.waiting, cache: newLRU(mobileResultCacheCapacity), classify: base.classify, heldBack: base.heldBack, chunk: base.chunk}
		mobileReaders.readers[id] = reader
	}
	mobileReaders.Unlock()
	return reader.find(ctx, texts)
}
