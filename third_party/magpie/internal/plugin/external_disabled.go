package plugin

import "sync/atomic"

var externalDisabled atomic.Bool

// DisableExternal prevents a hosting app from reading or running third-party
// plugins. Call it before serving any request in the embedded process.
func DisableExternal() {
	externalDisabled.Store(true)
}
