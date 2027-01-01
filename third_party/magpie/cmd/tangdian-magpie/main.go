// tangdian-magpie runs the Magpie gateway without its desktop or terminal interface.
package main

import (
	"context"
	"crypto/subtle"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"os"
	"os/signal"
	"path/filepath"
	"strings"
	"sync"
	"syscall"
	"time"

	"github.com/yetone/magpie/internal/catalog"
	"github.com/yetone/magpie/internal/gateway"
	"github.com/yetone/magpie/internal/gwmw"
	"github.com/yetone/magpie/internal/lazyre"
	"github.com/yetone/magpie/internal/masking"
	"github.com/yetone/magpie/internal/middleware"
	"github.com/yetone/magpie/internal/netproxy"
	"github.com/yetone/magpie/internal/pii"
	"github.com/yetone/magpie/internal/plugin"
	"github.com/yetone/magpie/internal/provider"
	"github.com/yetone/magpie/internal/redact"
	"github.com/yetone/magpie/internal/routes"
	"github.com/yetone/magpie/internal/settings"
)

// The parent passes secrets over a private pipe before this listener opens.
type startup struct {
	Management    string
	Model         string
	Storage       string
	Socket        string
	PrivacyConfig string
}

type preferences struct {
	Redact         bool     `json:"redact"`
	RedactPersonal bool     `json:"redactPersonal"`
	RedactWords    []string `json:"redactWords"`
	ImageGen       string   `json:"imageGen"`
}

type vendor struct {
	MagpieUserAgent *bool                                `json:"magpieUserAgent,omitempty"`
	OwnClient       bool                                 `json:"ownClient,omitempty"`
	ID              string                               `json:"id"`
	Name            string                               `json:"name"`
	Icon            *string                              `json:"icon,omitempty"`
	IconData        string                               `json:"iconData,omitempty"`
	IconURL         string                               `json:"iconURL,omitempty"`
	Abilities       map[string][]string                  `json:"abilities,omitempty"`
	Headers         map[string]string                    `json:"headers,omitempty"`
	Chat            string                               `json:"chat"`
	Responses       string                               `json:"responses"`
	Anthropic       string                               `json:"anthropic"`
	Gemini          string                               `json:"gemini"`
	Decide          string                               `json:"decide"`
	ModelsURL       string                               `json:"modelsURL"`
	MediaAPI        string                               `json:"mediaAPI"`
	BalanceURL      string                               `json:"balanceURL"`
	BalancePath     string                               `json:"balancePath"`
	BalanceMethod   string                               `json:"balanceMethod"`
	MediaURL        string                               `json:"mediaURL"`
	Models          []string                             `json:"models"`
	EnabledModels   *[]string                            `json:"enabledModels,omitempty"`
	ModelLimits     map[string]provider.MobileModelLimit `json:"modelLimits,omitempty"`
	Off             bool                                 `json:"off"`
	HasKey          bool                                 `json:"hasKey"`
	ImageModels     []string                             `json:"imageModels"`
	ManualModels    []string                             `json:"manualModels,omitempty"`
	MissingModels   []string                             `json:"missingModels,omitempty"`
	Routing         string                               `json:"routing"`
	// Plugin is set for a provider a plugin signs in to: its models come
	// from the plugin, so the phone doesn't offer its HTTP fields.
	Plugin  bool               `json:"plugin,omitempty"`
	Account bool               `json:"account,omitempty"`
	Keys    []provider.KeyInfo `json:"keys"`
}

func main() {
	if err := run(); err != nil {
		fmt.Fprintln(os.Stderr, "tangdian-magpie: startup or server failed")
		os.Exit(1)
	}
}

func run() error {
	var cfg startup
	if err := json.NewDecoder(io.LimitReader(os.Stdin, 4096)).Decode(&cfg); err != nil {
		return err
	}
	if len(cfg.Management) < 32 || len(cfg.Model) < 32 || cfg.Management == cfg.Model {
		return errors.New("invalid caller credentials")
	}
	key, err := base64.StdEncoding.DecodeString(cfg.Storage)
	if err != nil || len(key) != 32 {
		return errors.New("invalid storage key")
	}
	if err := provider.UsePrivateStore(key); err != nil {
		return err
	}
	// The Android launcher supplies HTTP(S)_PROXY from the device's default
	// network. Install Magpie's transport before any provider or plugin request.
	netproxy.Install()
	plugin.RestrictExternalTo(mobilePluginSpecs()...)
	plugin.AllowLocalRequests(allowedRequestPackage)
	plugin.ServePages(false)
	// The sidecar runs in PRoot, whose --link2symlink breaks Bun's cache
	// hardlinks: a later install has to copy the package out instead.
	plugin.UseCopyfileBackend()
	defer plugin.EndHosts()
	// Signing in a plugin's provider is an account, and magpie only starts
	// one while accounts are read (settings and provider/pluginsignin.go):
	// the phone has no agent sign-ins to read, and its plugin sign-ins are
	// its own.
	_ = os.Unsetenv("MAGPIE_NO_ACCOUNTS")
	release, err := directModelsOnly()
	if err != nil {
		return err
	}
	defer release()
	defer gwmw.Use(middleware.Chain{})()
	if err := settings.Edit(func(s *settings.Settings) error {
		retireGroupPicks(s)
		s.NoAccountDiscovery = false
		s.RedactModel = false
		s.RedactModelAuto = false
		s.RedactModelOff = true
		s.HideRequestText = true
		return nil
	}); err != nil {
		return err
	}
	catalog.Seed()
	defer gwmw.Mask(masking.Masker{})()
	for name, strategy := range routes.Builtin {
		defer routes.Register(name, strategy)()
	}
	if !strings.HasPrefix(cfg.Socket, "@dsh-magpie-") && !filepath.IsAbs(cfg.Socket) {
		return errors.New("private socket address required")
	}
	listener, err := net.Listen("unix", cfg.Socket)
	if err != nil {
		return err
	}
	defer listener.Close()
	core := gateway.New()
	// The mapping cache is optional. Never expose its contents or errors to callers.
	_ = redact.OpenPeerStore(filepath.Join(settings.Dir(), "peer-mappings.enc"), key)
	_ = redact.SavePeers() // purge expired mappings after downtime
	server := &http.Server{
		Handler:           surface(cfg, core.Handler(), http.HandlerFunc(core.MobileSearch), core),
		ReadHeaderTimeout: 5 * time.Second,
		IdleTimeout:       45 * time.Second,
	}
	ctx, stop := signal.NotifyContext(context.Background(), syscall.SIGTERM, syscall.SIGINT)
	defer stop()
	done := make(chan struct{})
	go func() {
		defer close(done)
		<-ctx.Done()
		drain, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer cancel()
		if server.Shutdown(drain) != nil {
			_ = server.Close()
		}
	}()
	fmt.Println("tangdian-magpie private")
	err = server.Serve(listener)
	stop()
	<-done
	if errors.Is(err, http.ErrServerClosed) {
		return nil
	}
	return err
}

func surface(cfg startup, core, search http.Handler, servers ...*gateway.Server) http.Handler {
	mux := http.NewServeMux()
	var edits sync.Mutex
	locked := func(pattern string, lock *sync.Mutex, handler http.HandlerFunc) {
		mux.Handle(pattern, authenticated(cfg.Management, http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			lock.Lock()
			defer lock.Unlock()
			handler(w, r)
		})))
	}
	manage := func(pattern string, handler http.HandlerFunc) { locked(pattern, &edits, handler) }
	manage("GET /android/settings", mobileSettings)
	mux.Handle("POST /android/privacy/peer", authenticated(cfg.Management, withMobilePrivacy(cfg.PrivacyConfig, http.HandlerFunc(mobilePeerPrivacy))))
	mux.Handle("POST /android/privacy/scan", authenticated(cfg.Model, withMobileImagePrivacy(cfg.PrivacyConfig, http.HandlerFunc(mobilePrivacyScan))))
	manage("POST /android/function", saveFunction)
	manage("POST /android/settings", updatePreferences)
	manage("POST /android/provider", saveVendor)
	manage("POST /android/provider/enabled", setVendorEnabled)

	manage("POST /android/probe", probeVendor)
	manage("POST /android/models", fetchVendorModels)
	manage("POST /android/model-facts", mobileModelFacts)
	mux.Handle("POST /android/key-rate", authenticated(cfg.Management, http.HandlerFunc(mobileKeyRate)))
	manage("POST /android/balance", vendorBalance)
	manage("POST /android/icons", mobileProviderIcon)
	manage("POST /android/provider/remove", removeVendor)
	manage("GET /android/usage", modelUsage)
	if len(servers) > 0 {
		mux.Handle("POST /android/vision", authenticated(cfg.Model, withMobilePrivacy(cfg.PrivacyConfig, http.HandlerFunc(servers[0].MobileVision))))
		mux.Handle("POST /android/session-meter", authenticated(cfg.Management, sessionMeter(servers[0])))
	}
	manage("GET /android/accounts", mobileAccounts)
	manage("POST /android/accounts", changeMobileAccount)
	manage("POST /android/accounts/models", refreshMobileAccountModels)
	manage("POST /android/accounts/signin", startMobileAccountSignIn)
	manage("GET /android/accounts/signin", mobileAccountSignInStatus)
	manage("POST /android/accounts/signin/cancel", cancelMobileAccountSignIn)
	manage("GET /android/plugins", mobilePluginStateHandler)
	mux.Handle("GET /android/plugins/market", authenticated(cfg.Management, http.HandlerFunc(mobilePluginMarket)))
	mux.Handle("GET /android/plugins/readme", authenticated(cfg.Management, http.HandlerFunc(mobilePluginReadme)))
	var plugins sync.Mutex
	locked("GET /android/plugins/local", &plugins, listLocalPlugins)
	locked("POST /android/plugins/local/inspect", &plugins, importLocalPlugin(false))
	locked("POST /android/plugins/local/install", &plugins, importLocalPlugin(true))
	locked("POST /android/plugins/local/manage", &plugins, manageLocalPlugin)
	locked("POST /android/plugins/install", &plugins, installMobilePlugin)
	locked("POST /android/plugins/remove", &plugins, removeMobilePlugin)
	manage("POST /android/plugins/search-source", saveMobileSearchSource)
	manage("POST /android/plugins/signin", startMobileSignIn)
	manage("GET /android/plugins/signin", mobileSignInStatus)
	manage("POST /android/plugins/signin/cancel", cancelMobileSignIn)
	models := authenticated(cfg.Model, withMobilePrivacy(cfg.PrivacyConfig, http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		// The wire request arrived on an authenticated local socket. Go gives
		// Unix peers a path rather than the TCP address the upstream guard uses.
		request := r.Clone(gateway.WithMobileCompaction(gateway.WithMobileVideoRouting(r.Context())))
		request.RemoteAddr, request.Host = "127.0.0.1:1", "localhost"
		request.Header.Del("Authorization")
		if directModelRequest(w, request) {
			serveMobileModel(w, request, core)
		}
	})))
	for _, pattern := range []string{
		"GET /v1/models", "POST /v1/chat/completions", "POST /v1/responses", "POST /v1/responses/compact",
		"POST /v1/messages", "POST /v1/images/generations", "POST /v1/images/edits",
		"POST /v1/videos", "GET /v1/videos/{id}", "GET /v1/videos/{id}/content",
	} {
		mux.Handle(pattern, models)
	}
	for _, pattern := range []string{"GET /android/search", "POST /android/search"} {
		mux.Handle(pattern, authenticated(cfg.Model, withMobilePrivacy(cfg.PrivacyConfig, search)))
	}
	return mux
}

var peerScopePattern = lazyre.New(`^(host|room):[A-Za-z0-9:+/_-]{1,123}$`)

func mobilePeerPrivacy(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Scope string `json:"scope"`
		Text  string `json:"text"`
		Reply bool   `json:"reply"`
	}
	if !decodeInput(w, r, &in) {
		return
	}
	if !peerScopePattern.MatchString(in.Scope) {
		http.Error(w, "invalid peer scope", http.StatusBadRequest)
		return
	}
	text, err := masking.PeerText(r.Context(), in.Scope, in.Text, in.Reply)
	if err != nil {
		http.Error(w, "peer privacy check failed", http.StatusServiceUnavailable)
		return
	}
	_ = redact.SavePeers()
	w.Header().Set("Content-Type", "application/json")
	_ = json.NewEncoder(w).Encode(map[string]string{"text": text})
}

func mobilePrivacyScan(w http.ResponseWriter, r *http.Request) {
	const maxPrivacyScanBytes = 8 * 1024 * 1024
	const maxPrivacyScanTexts = 4096
	var request struct {
		Model string   `json:"model"`
		Texts []string `json:"texts"`
	}
	if r.ContentLength > maxPrivacyScanBytes || json.NewDecoder(http.MaxBytesReader(w, r.Body, maxPrivacyScanBytes)).Decode(&request) != nil || len(request.Texts) > maxPrivacyScanTexts {
		http.Error(w, "invalid privacy scan", http.StatusBadRequest)
		return
	}
	if request.Model != pii.AstrLinkGuard && request.Model != pii.PrivacyFilter {
		http.Error(w, "unknown privacy model", http.StatusBadRequest)
		return
	}
	model := pii.Of(request.Model)
	if !model.Installed() {
		http.Error(w, "selected privacy model is not installed", http.StatusServiceUnavailable)
		return
	}
	found, err := pii.MobileFind(r.Context(), request.Model, request.Texts, pii.MobileResultRetentionDays)
	if err != nil {
		http.Error(w, "local privacy scan failed", http.StatusServiceUnavailable)
		return
	}
	minimum := pii.Threshold(settings.Shared().RedactModelScore, model)
	spans := imageSpans(request.Texts, found, minimum)
	if spans == nil {
		http.Error(w, "incomplete local privacy scan", http.StatusServiceUnavailable)
		return
	}
	w.Header().Set("Content-Type", "application/json")
	_ = json.NewEncoder(w).Encode(map[string]any{"spans": spans})
}

// Keep every UTF-8 byte range. A clean line must encode as [] rather than null.
func imageSpans(texts []string, found [][]redact.Found, minimum float64) [][][2]int {
	if len(found) != len(texts) {
		return nil
	}
	result := make([][][2]int, len(found))
	for i, hits := range found {
		result[i] = redact.ImageRanges(texts[i], hits, minimum)
	}
	return result
}

func withMobileImagePrivacy(path string, next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		data, err := os.ReadFile(path)
		var privacy struct {
			Version      int   `json:"version"`
			Enabled      *bool `json:"enabled"`
			ImageEnabled *bool `json:"imageEnabled"`
		}
		if err != nil || len(data) > 4096 || json.Unmarshal(data, &privacy) != nil ||
			privacy.Version < 1 || privacy.Version > 3 || privacy.Enabled == nil {
			http.Error(w, "privacy settings unavailable", http.StatusServiceUnavailable)
			return
		}
		if !*privacy.Enabled || privacy.ImageEnabled == nil || !*privacy.ImageEnabled {
			http.Error(w, "image privacy protection is disabled", http.StatusForbidden)
			return
		}
		next.ServeHTTP(w, r)
	})
}

func withMobilePrivacy(path string, next http.Handler) http.Handler {
	if path == "" {
		return next
	}
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		// Read one atomic configuration snapshot for the entire outgoing request.
		data, err := os.ReadFile(path)
		var p struct {
			Version         int   `json:"version"`
			Enabled         *bool `json:"enabled"`
			Personal        *bool `json:"personal"`
			ProtectionLevel int   `json:"protectionLevel"`
		}
		if err != nil || len(data) > 4096 || json.Unmarshal(data, &p) != nil || p.Version < 1 || p.Version > 3 || p.Enabled == nil || p.Personal == nil || p.ProtectionLevel < 0 || p.ProtectionLevel > 3 {
			http.Error(w, "privacy settings unavailable", http.StatusServiceUnavailable)
			return
		}
		level := p.ProtectionLevel
		if level == 0 {
			level = 2
		}
		next.ServeHTTP(w, r.WithContext(masking.WithMobilePrivacy(r.Context(), *p.Enabled, *p.Personal, level)))
	})
}

func authenticated(token string, next http.Handler) http.Handler {
	expected := []byte("Bearer " + token)
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Cache-Control", "no-store")
		if r.Host != "dsh-magpie.internal" || r.Header.Get("Origin") != "" || r.Header.Get("Sec-Fetch-Site") != "" {
			http.Error(w, "forbidden", http.StatusForbidden)
			return
		}
		if subtle.ConstantTimeCompare(expected, []byte(r.Header.Get("Authorization"))) != 1 {
			http.Error(w, "authorization required", http.StatusUnauthorized)
			return
		}
		next.ServeHTTP(w, r)
	})
}

func snapshot(w http.ResponseWriter, _ *http.Request) {
	accountSnapshot(w, nil)
}

func accountSnapshot(w http.ResponseWriter, modelErrors map[string]string) {
	st, err := settings.LoadChecked()
	if err != nil || provider.FileError() != nil {
		http.Error(w, "settings unavailable", http.StatusServiceUnavailable)
		return
	}
	vendors, draw := []vendor{}, []string{}
	accountModelsPending := false
	for _, p := range provider.All() {
		vendors = append(vendors, vendorOf(p))
		if p.On() {
			if p.Account != nil && mobileAccountAgent(p.Account.Agent) {
				if _, listed := p.Listed(); !listed {
					accountModelsPending = true
				}
			}
			for _, model := range gateway.Drawers(p) {
				draw = append(draw, p.ID+"/"+model.ID)
			}
		}
	}
	text := []string{}
	entries := []modelEntry{}
	priceOf := provider.EntryPricer(st, nil)
	latency := gateway.MobileLatencies()
	for _, entry := range provider.Catalog() {
		if entry.Group != "" || entry.Provider == nil || groupRef(entry.ID) {
			continue
		}
		kind := entry.Provider.ModelKind(entry.Model)
		if kind == provider.KindImage || kind == provider.KindVideo {
			continue
		}
		owner := entry.Provider.ID
		text = append(text, entry.ID)
		record := modelEntry{ID: entry.ID, Model: entry.Model, Name: entry.Name, Owner: owner, Context: entry.Context, Output: entry.Output, Efforts: entry.Efforts, Images: entry.Images, ImageInput: entry.ImageInput}
		record.Free = entry.Provider.PricedFree(st, entry.Model)
		record.NativeCompaction = gateway.MobileNativeCompaction(*entry.Provider, entry.Model)
		record.Latency = latency[entry.ID]
		if price, known := priceOf(entry); known {
			cost := price.Input + price.Output
			record.Cost = &cost
		}
		if limit, ok := entry.Provider.MobileModelLimits[entry.Model]; ok {
			record.Limits = &limit
		}
		entries = append(entries, record)
	}
	_, imageManaged := st.MobileRoutes["image"]
	features := map[string]settings.MobileRoute{}
	for kind, selected := range map[string]string{"vision": st.Vision, "image": st.ImageGen, "video": st.VideoGen, "search": st.Searcher} {
		refs := gateway.MobileModels(kind)
		plan, exists := st.MobileRoutes[kind]
		if !exists {
			plan.Auto = true
			if selected == "" {
				switch kind {
				case "vision":
					selected = gateway.AutoVision()
				case "image":
					selected = gateway.Drawer()
				case "video":
					selected = gateway.MobileVideomaker()
				}
			} else {
				plan.Auto = false
			}
			if selected != "" && selected != "off" {
				id, _, _ := strings.Cut(selected, "/")
				plan.Vendors = []settings.MobileVendor{{ID: id, On: true, Models: []settings.MobileModel{{ID: selected, On: true}}}}
			}
			auto := plan.Auto
			plan.Auto = true
			plan = gateway.MobilePlan(plan, refs)
			plan.Auto = auto
			// Paid-only catalogs can list models while Automatic deliberately picks none.
			// Keep them available for explicit selection, without claiming the tool is on.
			if kind == "video" && selected == "" {
				plan.Disabled = true
			}
			if selected == "off" {
				for i := range plan.Vendors {
					plan.Vendors[i].On = false
				}
			}
		} else {
			plan = gateway.MobilePlan(plan, refs)
		}
		features[kind] = plan
	}
	writeJSON(w, struct {
		VisionReady  bool                            `json:"visionReady"`
		Videomaker   string                          `json:"videomaker"`
		ImageManaged bool                            `json:"imageManaged"`
		Features     map[string]settings.MobileRoute `json:"features"`
		preferences
		Providers            []vendor          `json:"providers"`
		Models               []string          `json:"models"`
		Drawers              []string          `json:"drawers"`
		Drawer               string            `json:"drawer"`
		Entries              []modelEntry      `json:"entries"`
		AccountModelsPending bool              `json:"accountModelsPending"`
		AccountModelErrors   map[string]string `json:"accountModelErrors,omitempty"`
		CodexUserAgent       string            `json:"codexUserAgent"`
	}{provider.Described(), gateway.MobileVideomaker(), imageManaged, features, preferences{st.Redact, st.RedactPersonal, st.RedactWords, st.ImageGen}, vendors, text, draw, gateway.Drawer(), entries, accountModelsPending, modelErrors, provider.MobileCodexUserAgent()})
}

func decodeInput(w http.ResponseWriter, r *http.Request, value any) bool {
	return decodeInputSize(w, r, value, 64<<10)
}

func decodeInputSize(w http.ResponseWriter, r *http.Request, value any, limit int64) bool {
	r.Body = http.MaxBytesReader(w, r.Body, limit)
	decoder := json.NewDecoder(r.Body)
	decoder.DisallowUnknownFields()
	if decoder.Decode(value) != nil || !errors.Is(decoder.Decode(new(any)), io.EOF) {
		http.Error(w, "invalid request", http.StatusBadRequest)
		return false
	}
	return true
}

func saveFunction(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Kind string               `json:"kind"`
		Plan settings.MobileRoute `json:"plan"`
	}
	if !decodeInputSize(w, r, &in, 2<<20) {
		return
	}
	if in.Kind != "vision" && in.Kind != "image" && in.Kind != "video" {
		http.Error(w, "unknown capability", 400)
		return
	}
	for _, v := range in.Plan.Vendors {
		if groupRef(v.ID) {
			http.Error(w, "routing groups disabled", 400)
			return
		}
		for _, m := range v.Models {
			if groupRef(m.ID) {
				http.Error(w, "routing groups disabled", 400)
				return
			}
		}
	}
	plan := gateway.MobilePlan(in.Plan, gateway.MobileModels(in.Kind))
	if len(in.Plan.Targets()) > 0 && len(plan.Targets()) == 0 {
		http.Error(w, "catalog changed", 409)
		return
	}
	selected := "off"
	if refs := plan.Targets(); len(refs) > 0 {
		selected = refs[0]
	}
	if err := settings.Edit(func(s *settings.Settings) error {
		if s.MobileRoutes == nil {
			s.MobileRoutes = map[string]settings.MobileRoute{}
		}
		s.MobileRoutes[in.Kind] = plan
		switch in.Kind {
		case "image":
			s.ImageGen = selected
		case "vision":
			s.Vision = selected
		case "video":
			// MobileRoutes carries the off state. VideoGen accepts only an ID or empty.
			s.VideoGen = ""
			if selected != "off" {
				s.VideoGen = selected
			}
		}
		return nil
	}); err != nil {
		http.Error(w, "could not save route", 400)
		return
	}
	snapshot(w, r)
}

func updatePreferences(w http.ResponseWriter, r *http.Request) {
	var in preferences
	if !decodeInput(w, r, &in) {
		return
	}
	if groupRef(in.ImageGen) || (in.ImageGen != settings.Shared().ImageGen && in.ImageGen != "" && in.ImageGen != "off" &&
		gateway.DrawerMissingOf(in.ImageGen) != "") {
		http.Error(w, "image model unavailable", http.StatusBadRequest)
		return
	}
	err := settings.Edit(func(s *settings.Settings) error {
		s.Redact, s.RedactPersonal, s.RedactWords = in.Redact, in.RedactPersonal, in.RedactWords
		if s.ImageGen != in.ImageGen {
			delete(s.MobileRoutes, "image")
		}
		s.ImageGen = in.ImageGen
		return nil
	})
	if err != nil {
		http.Error(w, "settings could not be saved", http.StatusBadRequest)
		return
	}
	snapshot(w, r)
}

func setVendorEnabled(w http.ResponseWriter, r *http.Request) {
	var in struct {
		ID      string `json:"id"`
		Enabled *bool  `json:"enabled"`
	}
	if !decodeInput(w, r, &in) {
		return
	}
	if in.ID == "" || in.Enabled == nil {
		http.Error(w, "provider and enabled state required", http.StatusBadRequest)
		return
	}
	if err := provider.SetOff(in.ID, !*in.Enabled); err != nil {
		http.Error(w, "provider could not be updated", http.StatusBadRequest)
		return
	}
	snapshot(w, r)
}

func saveVendor(w http.ResponseWriter, r *http.Request) {
	var in vendorEdit
	if !decodeInputSize(w, r, &in, 2<<20) {
		return
	}
	if strings.TrimSpace(in.Name) == "" || (in.Chat == "" && in.Responses == "" && in.Anthropic == "" && in.Gemini == "" && in.Decide == "") {
		http.Error(w, "name and endpoint required", http.StatusBadRequest)
		return
	}
	if provider.FileError() != nil {
		http.Error(w, "settings unavailable", http.StatusServiceUnavailable)
		return
	}
	if in.ID == "" {
		in.ID = provider.Slug(in.Name)
		if in.ID == "" {
			in.ID = "provider"
		}
		base := in.ID
		for n := 2; ; n++ {
			if _, err := provider.Find(in.ID); err != nil {
				break
			}
			in.ID = fmt.Sprintf("%s-%d", base, n)
		}
	}
	p, err := draftProvider(in)
	if err != nil {
		http.Error(w, "provider could not be read", http.StatusBadRequest)
		return
	}
	if err := provider.Save(*p); err != nil {
		http.Error(w, "provider could not be saved", http.StatusBadRequest)
		return
	}
	if err := saveImageModels(p.ID, in.ImageModels); err != nil {
		http.Error(w, "image model settings could not be saved", http.StatusBadRequest)
		return
	}
	snapshot(w, r)
}
