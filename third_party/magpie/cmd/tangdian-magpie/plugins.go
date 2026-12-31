package main

import (
	"context"
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"slices"
	"strings"
	"time"

	"github.com/yetone/magpie/internal/lazyre"
	"github.com/yetone/magpie/internal/plugin"
	"github.com/yetone/magpie/internal/provider"
)

var npmPackageName = lazyre.New(`^(@[a-z0-9._-]+/)?[a-z0-9][a-z0-9._-]*$`)

const (
	webSearchPackage    = "@guotree/magpie-websearch"
	webSearchVersion    = "0.7.3"
	webSearchPluginSpec = webSearchPackage + "@" + webSearchVersion

	workBuddyPackage    = "@magpie-community/opencode-workbuddy-auth"
	workBuddyVersion    = "0.2.92"
	workBuddyPluginSpec = workBuddyPackage + "@" + workBuddyVersion
)

// mobilePlugin is a package the phone host runs itself. The search plugin
// adds upstreams to the built-in search; a provider plugin signs in to a
// plan whose models then show up with the other providers. Anything else
// (agent and page plugins) belongs to the desktop app.
type mobilePlugin struct {
	Package string `json:"package"`
	Version string `json:"version"` // installed and shown while none other is
}

var mobilePlugins = []mobilePlugin{
	{webSearchPackage, webSearchVersion},
	{workBuddyPackage, workBuddyVersion},
}

// mobilePluginSpecs are the only registry packages the host reads and runs.
// User-imported request modules have a separate path check and list.
func mobilePluginSpecs() []string {
	specs := make([]string, 0, len(mobilePlugins))
	for _, mp := range mobilePlugins {
		specs = append(specs, mp.Package+"@"+mp.Version)
	}
	return specs
}

func mobilePluginByPackage(pkg string) (mobilePlugin, bool) {
	for _, mp := range mobilePlugins {
		if mp.Package == pkg {
			return mp, true
		}
	}
	return mobilePlugin{}, false
}

type mobileSearchSource struct {
	ID          string `json:"id"`
	Name        string `json:"name"`
	KeyOptional bool   `json:"keyOptional"`
	NeedURL     bool   `json:"needUrl"`
	HasKey      bool   `json:"hasKey"`
	URL         string `json:"url,omitempty"`
	Enabled     bool   `json:"enabled"`
}

// mobileProvider is a provider a plugin signs in to, as the phone shows it:
// its ways to sign in, and the account in use.
type mobileProvider struct {
	ID       string         `json:"id"`
	Name     string         `json:"name"`
	Methods  []mobileMethod `json:"methods"`
	SignedIn bool           `json:"signedIn"`
	User     string         `json:"user,omitempty"`
	Plan     string         `json:"plan,omitempty"`
}

type mobileMethod struct {
	Type    string `json:"type"` // "oauth" or "api"
	Label   string `json:"label"`
	Keyless bool   `json:"keyless,omitempty"`
}

type mobilePluginState struct {
	Package   string               `json:"package"`
	Version   string               `json:"version"`
	Installed bool                 `json:"installed"`
	Sources   []mobileSearchSource `json:"sources,omitempty"`
	Providers []mobileProvider     `json:"providers,omitempty"`
}

func mobilePluginStateHandler(w http.ResponseWriter, r *http.Request) {
	writeMobilePluginState(r.Context(), w, "")
}

func writeMobilePluginState(ctx context.Context, w http.ResponseWriter, code string) {
	list, err := plugin.LoadNow()
	if err != nil {
		writeJSON(w, map[string]string{"error": "state_failed"})
		return
	}
	states := make([]mobilePluginState, 0, len(mobilePlugins))
	for _, mp := range mobilePlugins {
		state := mobilePluginState{Package: mp.Package, Version: mp.Version}
		if version, ok := installedVersion(list, mp.Package); ok {
			state.Installed = true
			if version != "" {
				state.Version = version
			}
		}
		if state.Installed {
			switch mp.Package {
			case webSearchPackage:
				state.Sources = mobileSearchSources()
			case workBuddyPackage:
				state.Providers = mobilePluginProviders(ctx, mp.Package)
			}
		}
		states = append(states, state)
	}
	writeJSON(w, map[string]any{"plugins": states, "supported": mobilePlugins, "error": code})
}

// installedVersion is the version the list has the package at: "" when it
// names none, and false when the plugin isn't installed.
func installedVersion(list plugin.List, pkg string) (string, bool) {
	for _, entry := range list.Plugins {
		if plugin.Name(entry.Spec) != pkg {
			continue
		}
		if i := strings.LastIndex(entry.Spec, "@"); i > 0 {
			return entry.Spec[i+1:], true
		}
		return "", true
	}
	return "", false
}

func mobileSearchSources() []mobileSearchSource {
	sources := []mobileSearchSource{}
	stored := provider.StoredSearchAPIs()
	for _, v := range provider.AllSearchVendors() {
		if plugin.Name(v.Plugin) != webSearchPackage {
			continue
		}
		source := mobileSearchSource{ID: v.ID, Name: v.Name, KeyOptional: v.KeyOptional, NeedURL: v.NeedURL}
		if i := slices.IndexFunc(stored, func(a provider.SearchAPI) bool { return a.Vendor == v.ID }); i >= 0 {
			a := stored[i]
			source.HasKey, source.URL, source.Enabled = a.HasKeys(), a.URL, !a.Off && a.Ready()
		}
		sources = append(sources, source)
	}
	return sources
}

// mobilePluginProviders are the providers the package signs in to, each
// with the account already signed in when there is one.
func mobilePluginProviders(ctx context.Context, pkg string) []mobileProvider {
	listed, err := plugin.Providers(ctx)
	if err != nil {
		return nil
	}
	out := []mobileProvider{}
	for _, pp := range listed {
		if plugin.Name(pp.Spec) != pkg {
			continue
		}
		entry := mobileProvider{ID: pp.ID, Name: pp.Name, Methods: []mobileMethod{}}
		for _, m := range pp.Methods {
			label := m.Label
			if label == "" {
				label = m.Type
			}
			entry.Methods = append(entry.Methods, mobileMethod{Type: m.Type, Label: label, Keyless: m.Keyless})
		}
		if account, ok := signedInPlugin(pp.ID); ok {
			entry.SignedIn, entry.User, entry.Plan = true, account.User, account.Plan
		}
		out = append(out, entry)
	}
	return out
}

// signedInPlugin is the account a plugin provider is signed in with, when
// it is: one signed in shows up among the providers a request holds.
func signedInPlugin(id string) (provider.Account, bool) {
	for _, p := range provider.All() {
		if p.IsPlugin() && p.ID == id && p.Account != nil {
			return *p.Account, true
		}
	}
	return provider.Account{}, false
}

func mobilePluginMarket(w http.ResponseWriter, r *http.Request) {
	ctx, cancel := context.WithTimeout(r.Context(), 12*time.Second)
	defer cancel()
	writeJSON(w, map[string]any{"entries": plugin.Market(ctx)})
}

func mobilePluginReadme(w http.ResponseWriter, r *http.Request) {
	name := r.URL.Query().Get("name")
	if len(name) > 214 || !npmPackageName.MatchString(name) || plugin.IsPath(name) || plugin.IsGit(name) {
		writeJSON(w, map[string]string{"error": "readme_failed"})
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 12*time.Second)
	defer cancel()
	page, err := plugin.ReadmeIn(ctx, name, r.URL.Query().Get("lang"))
	if err != nil {
		writeJSON(w, map[string]string{"error": "readme_failed"})
		return
	}
	writeJSON(w, page)
}

func installMobilePlugin(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Package string `json:"package"`
	}
	_ = json.NewDecoder(io.LimitReader(r.Body, 4<<10)).Decode(&in)
	pkg := strings.TrimSpace(in.Package)
	if pkg == "" {
		pkg = webSearchPackage // the call the page made before it named a package
	}
	mp, ok := mobilePluginByPackage(pkg)
	if !ok {
		writeMobilePluginState(r.Context(), w, "package_unsupported")
		return
	}
	spec := mp.Package + "@" + mp.Version
	ctx, cancel := context.WithTimeout(r.Context(), 4*time.Minute)
	defer cancel()
	entry, err := plugin.AddExact(ctx, spec)
	if err != nil {
		writeMobilePluginState(r.Context(), w, "install_failed")
		return
	}
	if entry.Off {
		if err := plugin.SetOff(spec, false); err != nil {
			writeMobilePluginState(r.Context(), w, "load_failed")
			return
		}
	}
	if err := loadMobilePlugin(ctx, spec); err != nil {
		writeMobilePluginState(r.Context(), w, "load_failed")
		return
	}
	writeMobilePluginState(r.Context(), w, "")
}

// loadMobilePlugin makes sure the plugin is loaded and gives something the
// phone can use: search upstreams, providers, or tools. A plugin that
// registers nothing here isn't one this host can run.
func loadMobilePlugin(ctx context.Context, spec string) error {
	loaded, err := plugin.Plugins(ctx)
	if err != nil {
		return err
	}
	for _, item := range loaded {
		if plugin.Name(item.Spec) != plugin.Name(spec) {
			continue
		}
		if item.Error != "" {
			return errors.New(item.Error)
		}
		if len(item.Searches) > 0 || len(item.Provides) > 0 || len(item.Tools) > 0 {
			return nil
		}
		return errors.New("the plugin registered nothing this host serves")
	}
	return errors.New("the plugin did not load")
}

func removeMobilePlugin(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Package string `json:"package"`
	}
	_ = json.NewDecoder(io.LimitReader(r.Body, 4<<10)).Decode(&in)
	pkg := strings.TrimSpace(in.Package)
	if pkg == "" {
		pkg = webSearchPackage
	}
	mp, ok := mobilePluginByPackage(pkg)
	if !ok {
		writeMobilePluginState(r.Context(), w, "package_unsupported")
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 30*time.Second)
	defer cancel()
	if err := plugin.Remove(ctx, mp.Package); err != nil {
		writeMobilePluginState(r.Context(), w, "remove_failed")
		return
	}
	writeMobilePluginState(r.Context(), w, "")
}

func saveMobileSearchSource(w http.ResponseWriter, r *http.Request) {
	var in struct {
		ID      string `json:"id"`
		Key     string `json:"key"`
		URL     string `json:"url"`
		Enabled bool   `json:"enabled"`
	}
	if err := json.NewDecoder(io.LimitReader(r.Body, 8<<10)).Decode(&in); err != nil {
		writeMobilePluginState(r.Context(), w, "source_invalid")
		return
	}
	v, ok := provider.SearchVendorOf(in.ID)
	if !ok || plugin.Name(v.Plugin) != webSearchPackage {
		writeMobilePluginState(r.Context(), w, "source_invalid")
		return
	}
	var err error
	if in.Enabled {
		url := ""
		if v.NeedURL {
			url = strings.TrimSpace(in.URL)
		}
		err = provider.SetSearchAPI(provider.SearchAPI{Vendor: v.ID, Key: strings.TrimSpace(in.Key), URL: url})
		if err == nil {
			err = provider.SwitchSearchAPI(v.ID, true)
		}
	} else {
		err = provider.SwitchSearchAPI(v.ID, false)
	}
	if err != nil {
		writeMobilePluginState(r.Context(), w, "source_invalid")
		return
	}
	writeMobilePluginState(r.Context(), w, "")
}

// startMobileSignIn begins a plugin sign-in: the page to open for an
// OAuth one, done at once for an API key.
func startMobileSignIn(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Provider string            `json:"provider"`
		Method   int               `json:"method"`
		Key      string            `json:"key"`
		Inputs   map[string]string `json:"inputs"`
	}
	if err := json.NewDecoder(io.LimitReader(r.Body, 8<<10)).Decode(&in); err != nil {
		writeJSON(w, map[string]string{"error": "signin_invalid"})
		return
	}
	pp, ok := mobileProviderOf(in.Provider)
	if !ok || in.Method < 0 || in.Method >= len(pp.Methods) {
		writeJSON(w, map[string]string{"error": "signin_invalid"})
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), time.Minute)
	defer cancel()
	if pp.Methods[in.Method].Type == "api" {
		account, err := provider.PluginAPIKey(ctx, in.Provider, in.Method, in.Inputs, in.Key)
		if err != nil {
			writeJSON(w, map[string]string{"error": err.Error()})
			return
		}
		writeJSON(w, map[string]any{"state": "done", "account": account})
		return
	}
	state, err := provider.StartPluginSignInWith(in.Provider, in.Method, in.Inputs, provider.SignInOptions{})
	if err != nil {
		writeJSON(w, map[string]string{"error": err.Error()})
		return
	}
	writeJSON(w, map[string]any{
		"id": state.ID, "state": state.State, "url": state.URL,
		"instructions": state.Instructions, "pasteCode": state.PasteCode,
	})
}

func mobileSignInStatus(w http.ResponseWriter, r *http.Request) {
	state, ok := provider.SignInStatus(r.URL.Query().Get("id"))
	if !ok {
		writeJSON(w, map[string]string{"state": "unknown"})
		return
	}
	writeJSON(w, state)
}

func cancelMobileSignIn(w http.ResponseWriter, r *http.Request) {
	var in struct {
		ID string `json:"id"`
	}
	_ = json.NewDecoder(io.LimitReader(r.Body, 4<<10)).Decode(&in)
	provider.CancelSignIn(in.ID)
	writeJSON(w, map[string]string{"state": "canceled"})
}

// mobileProviderOf is a provider one of the phone's plugins signs in to.
func mobileProviderOf(id string) (plugin.Provider, bool) {
	for _, pp := range plugin.Cached() {
		if pp.ID != id {
			continue
		}
		if _, ok := mobilePluginByPackage(plugin.Name(pp.Spec)); ok {
			return pp, true
		}
	}
	return plugin.Provider{}, false
}
