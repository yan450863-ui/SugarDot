package plugin

import (
	"context"
	"os/exec"
	"runtime"
	"slices"
	"testing"
)

// exitsZero is a command that runs and succeeds on the host the test runs on.
func exitsZero(ctx context.Context) *exec.Cmd {
	if runtime.GOOS == "windows" {
		return exec.CommandContext(ctx, "cmd", "/c", "exit", "0")
	}
	return exec.CommandContext(ctx, "true")
}

// The Android host runs in PRoot, where Bun's cache hardlinks come back as
// symlinks a later add can't copy from; the switch has to reach bun add.
func TestCopyfileBackendOnAdd(t *testing.T) {
	for _, tc := range []struct {
		name string
		on   bool
		want bool
	}{
		{"off", false, false},
		{"on", true, true},
	} {
		t.Run(tc.name, func(t *testing.T) {
			wasCommand, wasBackend := bunCommand, copyfileBackend
			t.Cleanup(func() { bunCommand, copyfileBackend = wasCommand, wasBackend })
			var args []string
			bunCommand = func(ctx context.Context, bun, dir string, a ...string) *exec.Cmd {
				args = a
				return exitsZero(ctx)
			}
			copyfileBackend = tc.on
			if err := bunAddOnce(context.Background(), "bun", "@guotree/magpie-websearch@0.7.3"); err != nil {
				t.Fatalf("bunAddOnce: %v", err)
			}
			if got := slices.Contains(args, "--backend=copyfile"); got != tc.want {
				t.Fatalf("copyfile flag = %v, want %v in %v", got, tc.want, args)
			}
			if !slices.Contains(args, "@guotree/magpie-websearch@0.7.3") {
				t.Fatalf("spec missing from %v", args)
			}
		})
	}
}
