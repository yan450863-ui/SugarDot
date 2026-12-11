package plugin

import (
	"slices"
	"sync/atomic"
)

var externalDisabled atomic.Bool

// Set only at process startup by the embedded gateway. The desktop host
// leaves this empty and continues reading the user's entire plugin list.
// A host that runs a few plugins itself names them, and only those are
// read and run.
var externalSpecs []string

func RestrictExternalTo(specs ...string) { externalSpecs = specs }

func restrictExternal(l List) List {
	if len(externalSpecs) == 0 {
		return l
	}
	return List{Plugins: slices.DeleteFunc(slices.Clone(l.Plugins), func(entry Entry) bool {
		return !slices.ContainsFunc(externalSpecs, func(spec string) bool {
			return entry.Spec == spec || Name(entry.Spec) == Name(spec)
		})
	})}
}

// DisableExternal prevents a hosting app from reading or running third-party
// plugins. Call it before serving any request in the embedded process.
func DisableExternal() {
	externalDisabled.Store(true)
}
