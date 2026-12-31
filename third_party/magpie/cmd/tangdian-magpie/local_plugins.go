package main

import (
	"encoding/json"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"strings"

	"github.com/yetone/magpie/internal/middleware"
	"github.com/yetone/magpie/internal/plugin"
	"github.com/yetone/magpie/internal/settings"
)

type localPlugin struct {
	Name       string         `json:"name"`
	Version    string         `json:"version"`
	Hooks      bool           `json:"hooks"`
	Middleware bool           `json:"middleware"`
	Enabled    bool           `json:"enabled"`
	Options    map[string]any `json:"options"`
}

func (m requestManifest) info(enabled bool, options map[string]any) localPlugin {
	if options == nil {
		options = map[string]any{}
	}
	return localPlugin{m.Name, m.Version, m.Magpie.Hooks != "", m.Magpie.Middleware != "", enabled, options}
}

func requestRoot() string { return filepath.Join(settings.Dir(), "request-plugins") }

// Specs are generated private directories, never names or paths supplied by
// the client. Recheck the entry points when reading a restored plugins.json.
func requestPackage(spec string) (requestManifest, bool) {
	var m requestManifest
	if filepath.Join(requestRoot(), filepath.Base(spec)) != spec || !strings.HasPrefix(filepath.Base(spec), "request-") {
		return m, false
	}
	st, err := os.Lstat(requestRoot())
	if err != nil || !st.IsDir() {
		return m, false
	}
	st, err = os.Lstat(spec)
	if err != nil || !st.IsDir() {
		return m, false
	}
	b, err := os.ReadFile(filepath.Join(spec, "package.json"))
	if err != nil {
		return m, false
	}
	m, code := parseRequestManifest(b)
	if code != "" {
		return m, false
	}
	for _, entry := range []string{m.Magpie.Hooks, m.Magpie.Middleware} {
		if entry == "" {
			continue
		}
		st, err := os.Lstat(filepath.Join(spec, entry))
		if err != nil || !st.Mode().IsRegular() {
			return m, false
		}
	}
	return m, true
}

func allowedRequestPackage(spec string) bool {
	m, ok := requestPackage(spec)
	return ok && (m.Magpie.Hooks == "" || (plugin.GatewayOnly(spec) && !plugin.IsPi(spec)))
}

func localError(w http.ResponseWriter, code string) { writeJSON(w, map[string]string{"error": code}) }

func listLocalPlugins(w http.ResponseWriter, _ *http.Request) {
	list, err := plugin.LoadNow()
	if err != nil {
		localError(w, "store_failed")
		return
	}
	out := []localPlugin{}
	for _, e := range list.Plugins {
		if m, ok := requestPackage(e.Spec); ok {
			out = append(out, m.info(!e.Off, e.Options))
		}
	}
	writeJSON(w, map[string]any{"plugins": out})
}

func localSpec(name string) (string, error) {
	list, err := plugin.LoadNow()
	if err != nil {
		return "", err
	}
	for _, e := range list.Plugins {
		if m, ok := requestPackage(e.Spec); ok && m.Name == name {
			return e.Spec, nil
		}
	}
	return "", nil
}

func importLocalPlugin(install bool) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		m, files, code := inspectRequestZIP(r.Body)
		if code != "" {
			localError(w, code)
			return
		}
		if !install {
			writeJSON(w, map[string]any{"plugin": m.info(false, m.Magpie.Options)})
			return
		}
		old, err := localSpec(m.Name)
		if err != nil || installRequestPackage(old, m, files) != nil {
			localError(w, "store_failed")
			return
		}
		if old != "" {
			middleware.Reload()
		}
		listLocalPlugins(w, r)
	}
}

func installRequestPackage(old string, m requestManifest, files map[string][]byte) error {
	if err := os.MkdirAll(requestRoot(), 0700); err != nil {
		return err
	}
	if st, err := os.Lstat(requestRoot()); err != nil || !st.IsDir() {
		return os.ErrInvalid
	}
	dir, err := os.MkdirTemp(requestRoot(), "request-")
	if err != nil {
		return err
	}
	defer func() {
		if dir != "" {
			_ = os.RemoveAll(dir)
		}
	}()
	for name, data := range files {
		file := filepath.Join(dir, filepath.FromSlash(name))
		if err := os.MkdirAll(filepath.Dir(file), 0700); err != nil {
			return err
		}
		if err := os.WriteFile(file, data, 0600); err != nil {
			return err
		}
	}
	if err := plugin.InstallDisabledPath(old, dir, m.Magpie.Options); err != nil {
		return err
	}
	dir = ""
	if old != "" {
		return os.RemoveAll(old)
	}
	return nil
}

func manageLocalPlugin(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Name, Action string
		Options      map[string]any
	}
	b, err := io.ReadAll(http.MaxBytesReader(w, r.Body, maxLocalManage))
	if err != nil {
		localError(w, "too_large")
		return
	}
	if json.Unmarshal(b, &in) != nil || in.Action == "configure" && in.Options == nil {
		localError(w, "invalid_options")
		return
	}
	spec, err := localSpec(in.Name)
	if err != nil {
		localError(w, "store_failed")
		return
	}
	if spec == "" {
		localError(w, "not_found")
		return
	}
	switch in.Action {
	case "enable", "disable":
		if in.Action == "enable" && !allowedRequestPackage(spec) {
			localError(w, "unsupported_plugin")
			return
		}
		err = plugin.SetOff(spec, in.Action == "disable")
	case "configure":
		err = plugin.SetOptions(spec, in.Options)
	case "remove":
		if err = plugin.Remove(r.Context(), spec); err == nil {
			err = os.RemoveAll(spec)
		}
	default:
		localError(w, "invalid_action")
		return
	}
	if err != nil {
		localError(w, "store_failed")
		return
	}
	middleware.Reload()
	listLocalPlugins(w, r)
}
