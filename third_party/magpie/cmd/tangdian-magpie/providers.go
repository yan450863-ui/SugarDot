package main

import (
	"context"
	"encoding/json"
	"errors"
	"maps"
	"net/http"
	"slices"
	"strconv"
	"strings"
	"time"

	"github.com/yetone/magpie/internal/catalog"
	"github.com/yetone/magpie/internal/provider"
	"github.com/yetone/magpie/internal/settings"
)

type modelEntry struct {
	NativeCompaction bool `json:"nativeCompaction"`

	Free       bool                       `json:"free,omitempty"`
	Cost       *float64                   `json:"cost,omitempty"`
	Latency    float64                    `json:"latency,omitempty"`
	ID         string                     `json:"id"`
	Model      string                     `json:"model"`
	Name       string                     `json:"name"`
	Owner      string                     `json:"owner"`
	Context    int                        `json:"context"`
	Output     int                        `json:"output"`
	Efforts    []string                   `json:"efforts,omitempty"`
	Images     bool                       `json:"images"`
	ImageInput *bool                      `json:"imageInput,omitempty"`
	Limits     *provider.MobileModelLimit `json:"limits,omitempty"`
}

type vendorEdit struct {
	vendor
	KeyDraft          *provider.MobileKeyDraft `json:"keyDraft,omitempty"`
	Key               string                   `json:"key"`
	Base              string                   `json:"base"`
	Model             string                   `json:"model"`
	ProbeEach         bool                     `json:"probeEach"`
	TestAs            string                   `json:"testAs,omitempty"`
	BalanceToken      string                   `json:"balanceToken"`
	ClearBalanceToken bool                     `json:"clearBalanceToken"`
}

func vendorOf(p provider.Provider) vendor {
	models := p.Models
	if p.ModelChoices != nil {
		models = *p.ModelChoices
	}
	return vendor{
		ID: p.ID, Name: p.Name, Icon: &p.Icon, IconData: mobileIconData(p.Icon), Headers: p.Headers,
		IconURL: p.MobileIconURL, Abilities: p.MobileAbilities,
		MagpieUserAgent: &p.MagpieUserAgent, OwnClient: p.OwnClient() || p.Account != nil || p.IsPlugin(),
		Chat: p.Chat, Responses: p.Responses, Anthropic: p.Anthropic,
		Gemini: p.Gemini, Decide: p.Decide, ModelsURL: p.ModelsURL, MediaURL: p.MediaURL, MediaAPI: p.MediaAPI,
		BalanceURL: p.BalanceURL, BalancePath: p.BalancePath, BalanceMethod: p.BalanceMethod,
		Models: models, EnabledModels: &p.Models, ModelLimits: p.MobileModelLimits, Off: p.Off, HasKey: p.Key != "" || len(p.Keys) > 0,
		ManualModels: p.MobileManual, MissingModels: p.MobileMissing,
		ImageModels: p.KindModels(provider.KindImage), Routing: p.Routing, Keys: p.KeyList(),
		Plugin:  p.IsPlugin(),
		Account: p.Account != nil && mobileAccountAgent(p.Account.Agent),
	}
}

func draftProvider(in vendorEdit) (*provider.Provider, error) {
	p := &provider.Provider{ID: in.ID}
	if in.ID != "" {
		saved, err := provider.Find(in.ID)
		if err == nil {
			p = saved
		} else if provider.FileError() != nil {
			return nil, err
		}
	}
	p.Name, p.Chat, p.Responses, p.Anthropic = in.Name, in.Chat, in.Responses, in.Anthropic
	if in.Icon != nil {
		p.Icon = *in.Icon
		p.MobileIconURL = in.IconURL
	}
	if in.Abilities != nil {
		p.MobileAbilities = in.Abilities
	}
	if in.MagpieUserAgent != nil {
		p.MagpieUserAgent = *in.MagpieUserAgent
	}
	if in.Headers != nil {
		p.Headers = in.Headers
	}
	p.Gemini, p.Decide, p.ModelsURL = in.Gemini, in.Decide, in.ModelsURL
	p.MediaURL, p.MediaAPI, p.Models, p.Off = in.MediaURL, provider.MediaAPIOf(in.MediaAPI), in.Models, in.Off
	if in.EnabledModels != nil {
		choices := []string{}
		for _, id := range append(slices.Clone(in.Models), in.ImageModels...) {
			if id = strings.TrimSpace(id); id != "" && !slices.Contains(choices, id) {
				choices = append(choices, id)
			}
		}
		p.ModelChoices = &choices
		if in.ManualModels != nil {
			p.MobileManual = in.ManualModels
		}
		if in.MissingModels != nil {
			p.MobileMissing = in.MissingModels
		}
		p.Models = slices.DeleteFunc(slices.Clone(choices), func(id string) bool { return !slices.Contains(*in.EnabledModels, id) })
		p.NoModels = len(p.Models) == 0
	}
	if in.ModelLimits != nil {
		choices := make(map[string]bool, len(in.Models))
		for _, model := range in.Models {
			choices[model] = true
		}
		for id, limit := range in.ModelLimits {
			if !choices[id] || !limit.Valid() {
				return nil, errors.New("invalid model limits")
			}
		}
		p.MobileModelLimits = in.ModelLimits
	}
	p.BalanceURL, p.BalancePath, p.BalanceMethod = in.BalanceURL, in.BalancePath, in.BalanceMethod
	p.Routing = in.Routing
	if in.KeyDraft != nil {
		if err := p.ApplyMobileKeys(*in.KeyDraft); err != nil {
			return nil, err
		}
	} else if in.Key != "" {
		p.Key = in.Key
	}
	if in.BalanceToken != "" || in.ClearBalanceToken {
		p.BalanceToken = strings.TrimSpace(in.BalanceToken)
	}
	return p, nil
}

func probeVendor(w http.ResponseWriter, r *http.Request) {
	var in vendorEdit
	if !decodeInputSize(w, r, &in, 2<<20) {
		return
	}
	p, err := draftProvider(in)
	if err != nil {
		http.Error(w, "provider unavailable", http.StatusBadRequest)
		return
	}
	timeout := 25 * time.Second
	if in.ProbeEach {
		timeout = 2 * time.Minute
	}
	ctx, cancel := context.WithTimeout(r.Context(), timeout)
	defer cancel()
	var results []provider.Detection
	var models []provider.ModelDetection
	switch {
	case in.TestAs != "":
		if in.TestAs != provider.ClientCodex || !in.ProbeEach || len(in.Models) == 0 || len(in.Models) > provider.DetectMax {
			http.Error(w, "invalid model test", http.StatusBadRequest)
			return
		}
		models = mobileCodexTest(ctx, *p, in.Models)
	case strings.TrimSpace(p.Decide) != "":
		results = []provider.Detection{p.DetectDecide(ctx, in.Model)}
	case in.ProbeEach:
		models, results, err = p.DetectModels(ctx, in.Base, in.Models)
	default:
		results, err = p.Detect(ctx, in.Base, in.Model, in.Models...)
	}
	if err != nil {
		http.Error(w, "detection could not start", http.StatusBadRequest)
		return
	}
	// Upstream messages can contain vendor credentials; the native editor
	// needs protocol, status, time and normalized URL to apply the results.
	trim := func(rows []provider.Detection) {
		for i := range rows {
			rows[i].Error = ""
		}
	}
	trim(results)
	for _, model := range models {
		trim(model.Results)
	}
	writeJSON(w, map[string]any{"results": results, "models": models})
}

func mobileCodexTest(ctx context.Context, draft provider.Provider, ids []string) []provider.ModelDetection {
	rows := make([]provider.ModelDetection, len(ids))
	available := draft.TestsAs(provider.ClientCodex) == "" && !draft.IsPlugin()
	var models []string
	var positions []int
	for index, model := range ids {
		rows[index] = provider.ModelDetection{Model: model, Results: []provider.Detection{{Reason: "codex_unavailable"}}}
		if available && strings.TrimSpace(model) != "" && !draft.DecidesModel(model) && !catalog.ImagesAPI(model) {
			models = append(models, model)
			positions = append(positions, index)
		}
	}
	if len(models) == 0 {
		return rows
	}
	draft.Headers = maps.Clone(draft.Headers)
	for name := range draft.Headers {
		if strings.EqualFold(strings.TrimSpace(name), "User-Agent") {
			delete(draft.Headers, name)
		}
	}
	for index, result := range draft.TestModels(provider.TestAs(ctx, provider.ClientCodex), models) {
		rows[positions[index]].Results[0] = provider.Detection{Result: provider.Result{
			Protocol: result.Protocol, Model: models[index], OK: result.OK, Status: result.Status, Millis: result.Millis,
		}}
	}
	return rows
}

// Never forward a provider URL, response body or credentials to the phone UI.
func listingFailure(err error) string {
	var aggregate catalog.ListsFailed
	var status *catalog.ListError
	if errors.As(err, &aggregate) {
		status = aggregate.Status
	} else {
		errors.As(err, &status)
	}
	if status != nil {
		switch status.Status {
		case 401, 403:
			return "listing_auth"
		case 404, 405:
			return "listing_address"
		case 407:
			return "listing_proxy"
		case 429:
			return "listing_rate"
		case 408, 504:
			return "listing_timeout"
		}
		if status.Status >= 500 {
			return "listing_upstream"
		}
	}
	msg := strings.ToLower(err.Error())
	switch {
	case strings.Contains(msg, "proxyconnect"), strings.Contains(msg, "proxy authentication"), strings.Contains(msg, "socks connect"):
		return "listing_proxy"
	case strings.Contains(msg, "no such host"), strings.Contains(msg, "lookup "):
		return "listing_dns"
	case strings.Contains(msg, "x509:"), strings.Contains(msg, "tls:"):
		return "listing_tls"
	case errors.Is(err, context.DeadlineExceeded), strings.Contains(msg, "timeout"), strings.Contains(msg, "deadline exceeded"):
		return "listing_timeout"
	case strings.Contains(msg, "unreachable"), strings.Contains(msg, "connection refused"), strings.Contains(msg, "connection reset"):
		return "listing_network"
	}
	return "listing_unknown"
}

// Only look up IDs in the local catalog, including disabled models and unsaved drafts.
func mobileModelFacts(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Models []string `json:"models"`
	}
	if !decodeInputSize(w, r, &in, 2<<20) {
		return
	}
	type facts struct {
		Vision   *bool `json:"vision,omitempty"`
		Tools    bool  `json:"tools,omitempty"`
		Thinking bool  `json:"thinking,omitempty"`
		Context  int   `json:"context,omitempty"`
	}
	out := make(map[string]facts, len(in.Models))
	for _, id := range in.Models {
		f := facts{Tools: catalog.CallsTools(id), Thinking: catalog.Thinks(id), Context: provider.ListedWindow(catalog.Model{ID: id})}
		if inputs := catalog.InputsOf(id); len(inputs) > 0 {
			vision := slices.Contains(inputs, "image") || catalog.SeesImages(id)
			f.Vision = &vision
		}
		out[id] = f
	}
	writeJSON(w, out)
}

func fetchVendorModels(w http.ResponseWriter, r *http.Request) {
	var in vendorEdit
	if !decodeInputSize(w, r, &in, 2<<20) {
		return
	}
	p, err := draftProvider(in)
	if err != nil {
		http.Error(w, "provider unavailable", http.StatusBadRequest)
		return
	}
	if len(p.Speaks()) == 0 && in.Base != "" {
		p.Chat = provider.DetectBase(in.Base, provider.Chat)
	}
	ctx, cancel := context.WithTimeout(r.Context(), 25*time.Second)
	defer cancel()
	models, err := p.ListAll(ctx)
	if err != nil {
		body, _ := json.Marshal(map[string]string{"message": listingFailure(err)})
		w.Header().Set("Content-Type", "application/json")
		w.Header().Set("Content-Length", strconv.Itoa(len(body)))
		w.WriteHeader(http.StatusBadGateway)
		_, _ = w.Write(body)
		return
	}
	ids := make([]string, 0, len(models))
	abilities := make(map[string][]string)
	prices, st := p.Pricer(), settings.Load()
	limits := make(map[string]provider.MobileModelLimit, len(models))
	for _, m := range models {
		ids = append(ids, m.ID)
		switch {
		case m.Films:
			abilities[m.ID] = []string{"video"}
		case m.Draws || catalog.ImagesAPI(m.ID):
			abilities[m.ID] = []string{"image"}
		case m.Serves != "":
			abilities[m.ID] = []string{m.Serves}
		default:
			abilities[m.ID] = []string{"chat"}
		}
		if m.WebSearch != "" {
			abilities[m.ID] = append(abilities[m.ID], "search")
		}
		if m.ToolCall != nil && !*m.ToolCall {
			abilities[m.ID] = append(abilities[m.ID], "noTools")
		} else if m.ToolCall != nil || m.DynamicTools {
			abilities[m.ID] = append(abilities[m.ID], "tools")
		}
		if m.ReasoningDeclared != nil && !*m.ReasoningDeclared {
			abilities[m.ID] = append(abilities[m.ID], "noThinking")
		} else if m.ReasoningDeclared != nil || m.Reasoning || m.AlwaysThinks || len(m.Efforts) > 0 {
			abilities[m.ID] = append(abilities[m.ID], "thinking")
		}
		if prices.ListsFree(st, m) {
			abilities[m.ID] = append(abilities[m.ID], "free")
		}
		image := m.ImageInput
		if image == nil && (m.Images || catalog.SeesImages(m.ID)) {
			yes := true
			image = &yes
		}
		output := m.Output
		if output == 0 {
			output = catalog.OutputOf(m.ID)
		}
		limits[m.ID] = provider.MobileModelLimit{
			DetectedContextWindow: provider.ListedWindow(m),
			DetectedMaxTokens:     output,
			DetectedImages:        image,
		}
	}
	writeJSON(w, map[string]any{"models": ids, "modelLimits": limits, "abilities": abilities})
}

func vendorBalance(w http.ResponseWriter, r *http.Request) {
	var in vendorEdit
	if !decodeInputSize(w, r, &in, 2<<20) {
		return
	}
	p, err := draftProvider(in)
	if err != nil {
		http.Error(w, "provider unavailable", http.StatusBadRequest)
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 15*time.Second)
	defer cancel()
	if p.BalanceURL == "" && p.Chat == "" && p.Responses == "" && p.Anthropic == "" && p.Gemini == "" && in.Base != "" {
		p.Chat = provider.DetectBase(in.Base, provider.Chat)
	}
	if p.BalanceURL == "" {
		provider.ForgetBalanceProbe(*p)
	}
	amount, ok, err := provider.Balance(ctx, *p)
	result := map[string]any{"ok": ok && err == nil && amount != "", "amount": amount}
	if err != nil {
		// The upstream error can contain a token or a URL containing one.
		result["failed"] = true
	}
	if address, field, looked := provider.BalanceFound(*p); looked {
		result["looked"], result["found"], result["foundField"] = true, address, field
	}
	writeJSON(w, result)
}

func removeVendor(w http.ResponseWriter, r *http.Request) {
	var in struct {
		ID string `json:"id"`
	}
	if !decodeInput(w, r, &in) {
		return
	}
	if in.ID == "" || provider.Delete(in.ID) != nil {
		http.Error(w, "provider could not be removed", http.StatusBadRequest)
		return
	}
	snapshot(w, r)
}

func writeJSON(w http.ResponseWriter, value any) {
	body, err := json.Marshal(value)
	if err != nil {
		http.Error(w, "response unavailable", http.StatusInternalServerError)
		return
	}
	w.Header().Set("Content-Type", "application/json")
	w.Header().Set("Content-Length", strconv.Itoa(len(body)))
	_, _ = w.Write(body)
}

func saveImageModels(id string, models []string) error {
	return settings.Edit(func(st *settings.Settings) error {
		if st.ModelKinds == nil {
			st.ModelKinds = make(map[string]string)
		}
		prefix := id + "/"
		for ref, kind := range st.ModelKinds {
			if kind == provider.KindImage && strings.HasPrefix(ref, prefix) {
				delete(st.ModelKinds, ref)
			}
		}
		for _, name := range models {
			if name = strings.TrimSpace(name); name != "" {
				st.ModelKinds[prefix+name] = provider.KindImage
			}
		}
		return nil
	})
}

func mobileKeyRate(w http.ResponseWriter, r *http.Request) {
	var in struct{ ID string }
	if !decodeInput(w, r, &in) {
		return
	}
	out := map[string]float64{}
	if p, err := provider.Find(in.ID); err == nil {
		ctx, cancel := context.WithTimeout(r.Context(), 6*time.Second)
		defer cancel()
		if rate, known := p.MobileKeyRate(ctx); known {
			out["rate"] = rate
		}
	}
	writeJSON(w, out)
}
