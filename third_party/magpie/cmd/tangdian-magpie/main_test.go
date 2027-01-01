package main

import (
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"slices"
	"strings"
	"sync"
	"testing"

	"github.com/yetone/magpie/internal/gateway"
	"github.com/yetone/magpie/internal/provider"
	"github.com/yetone/magpie/internal/settings"
)

func TestNativeCatalogKeepsMediaOutOfChatAndTitleChoices(t *testing.T) {
	useFixtureStore(t)
	checkNativeCatalog(t)
}

func TestMobileCodexProbe(t *testing.T) {
	useFixtureStore(t)
	const agent = "DSH-Android/1 deepseek-harness SugarDot/1"
	upstream := httptest.NewServer(http.HandlerFunc(func(reply http.ResponseWriter, request *http.Request) {
		var body map[string]any
		if json.NewDecoder(request.Body).Decode(&body) != nil || body["model"] != "fixture-chat" || request.Header.Get("X-Fixture") != "kept" {
			t.Error("lost model or custom header")
		}
		switch request.URL.Path {
		case "/v1/responses":
			if body["stream"] != true || body["store"] != false || request.UserAgent() == agent || request.UserAgent() == "" {
				t.Error("expected a Codex Responses test")
			}
		case "/v1/chat/completions":
			if request.UserAgent() != agent {
				t.Error("ordinary probe lost DSH User-Agent")
			}
		default:
			t.Errorf("unexpected URL %s", request.URL.Path)
		}
		http.Error(reply, "private-vendor-message", http.StatusForbidden)
	}))
	defer upstream.Close()
	draft := vendorEdit{vendor: vendor{Name: "Fixture", Chat: upstream.URL + "/v1", Responses: upstream.URL + "/v1",
		Headers: map[string]string{"user-agent": agent, "X-Fixture": "kept"}, Models: []string{"fixture-chat"}},
		Key: "fixture-only", ProbeEach: true, TestAs: provider.ClientCodex}
	probe := func(protocol string) {
		t.Helper()
		payload, err := json.Marshal(draft)
		if err != nil {
			t.Fatal(err)
		}
		reply := httptest.NewRecorder()
		probeVendor(reply, httptest.NewRequest(http.MethodPost, "/android/probe", strings.NewReader(string(payload))))
		text := reply.Body.String()
		if reply.Code != 200 || !strings.Contains(text, `"protocol":"`+protocol+`"`) || !strings.Contains(text, `"status":403`) || strings.Contains(text, "private-vendor-message") {
			t.Fatalf("unexpected result %d %s", reply.Code, text)
		}
	}
	probe("responses")
	draft.TestAs, draft.Responses = "", ""
	probe("chat")
	rows := mobileCodexTest(t.Context(), provider.Provider{Gemini: upstream.URL}, draft.Models)
	if rows[0].Results[0].Reason != "codex_unavailable" {
		t.Fatal("unsupported protocol was offered a Codex test")
	}
}

func TestAndroidModelLimitsRoundTripFromListingToCatalog(t *testing.T) {
	useFixtureStore(t)
	const id = "fixture-catalog-model"
	upstream := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/v1/models" {
			http.NotFound(w, r)
			return
		}
		w.Header().Set("Content-Type", "application/json")
		io.WriteString(w, `{"data":[{"id":"`+id+`","context_window":"98304","architecture":{"input_modalities":["text","image/jpeg"]},"top_provider":{"max_completion_tokens":8192}}]}`)
	}))
	defer upstream.Close()

	call := func(handler http.HandlerFunc, body any) []byte {
		t.Helper()
		payload, err := json.Marshal(body)
		if err != nil {
			t.Fatal(err)
		}
		response := httptest.NewRecorder()
		handler(response, httptest.NewRequest(http.MethodPost, "/", strings.NewReader(string(payload))))
		if response.Code != http.StatusOK {
			t.Fatalf("status %d: %s", response.Code, response.Body.String())
		}
		return response.Body.Bytes()
	}
	edit := vendorEdit{vendor: vendor{ID: "fixture", Name: "Fixture", Chat: upstream.URL + "/v1"}, Key: "fixture-only"}
	var listing vendor
	if err := json.Unmarshal(call(fetchVendorModels, edit), &listing); err != nil {
		t.Fatal(err)
	}
	limit := listing.ModelLimits[id]
	if !slices.Equal(listing.Models, []string{id}) || limit.DetectedContextWindow != 98304 || limit.DetectedMaxTokens != 8192 || limit.DetectedImages == nil || !*limit.DetectedImages {
		t.Fatalf("listing defaults not found: %+v", listing)
	}
	edit.Models, edit.EnabledModels, edit.ModelLimits = listing.Models, &listing.Models, listing.ModelLimits
	check := func(wantContext, wantOutput int, expectOverride bool) {
		t.Helper()
		call(saveVendor, edit)
		stored, err := provider.Find(edit.ID)
		if err != nil {
			t.Fatal(err)
		}
		if got := stored.MobileModelLimits[id]; got.DetectedContextWindow != 98304 || got.DetectedMaxTokens != 8192 || got.DetectedImages == nil || !*got.DetectedImages {
			t.Fatalf("defaults were lost on save: %+v", got)
		}
		for _, entry := range provider.Catalog() {
			if entry.ID == edit.ID+"/"+id {
				if entry.Context != wantContext || entry.Output != wantOutput || entry.OutputSet != expectOverride || entry.Images == expectOverride {
					t.Fatalf("unexpected catalog limits: %+v", entry)
				}
				return
			}
		}
		t.Fatal("saved model missing from catalog")
	}
	check(98304, 8192, false)
	limit.ContextWindow, limit.MaxTokens, limit.CompactionPercent = 32768, 4096, 70
	limit.Images = new(bool)
	edit.ModelLimits[id] = limit
	check(32768, 4096, true)
	limit.ContextWindow, limit.MaxTokens, limit.CompactionPercent = 0, 0, 0
	limit.Images = nil
	edit.ModelLimits[id] = limit
	check(98304, 8192, false)
}

func TestAndroidProviderKeepsNamesAndExplicitModelSelection(t *testing.T) {
	useFixtureStore(t)
	const id = "fixture-cn"
	callSave := func(enabled string) {
		t.Helper()
		body := `{"id":"` + id + `","name":"中文供应商","chat":"http://127.0.0.1:1/v1","models":["vendor/中文模型","vendor/second","draw"],"imageModels":["draw"],"enabledModels":` + enabled + `}`
		reply := httptest.NewRecorder()
		saveVendor(reply, httptest.NewRequest(http.MethodPost, "/android/provider", strings.NewReader(body)))
		if reply.Code != http.StatusOK {
			t.Fatalf("save returned %d: %s", reply.Code, reply.Body.String())
		}
		var result struct {
			Providers []vendor     `json:"providers"`
			Entries   []modelEntry `json:"entries"`
			Drawers   []string     `json:"drawers"`
		}
		if err := json.Unmarshal(reply.Body.Bytes(), &result); err != nil {
			t.Fatal(err)
		}
		for _, p := range result.Providers {
			if p.ID == id && (p.Name != "中文供应商" || len(p.Models) != 3) {
				t.Fatalf("provider name or catalog changed: %+v", p)
			}
		}
		for _, e := range result.Entries {
			if e.Owner == id && (enabled == `[]` || e.Model != "vendor/中文模型" || e.ID != id+"/vendor/中文模型") {
				t.Fatalf("unexpected enabled model: %+v", e)
			}
		}
		if slices.Contains(result.Drawers, id+"/draw") || slices.ContainsFunc(result.Entries, func(e modelEntry) bool { return e.Owner == id }) != (enabled != `[]`) {
			t.Fatalf("bad selection: %+v", result)
		}
	}
	callSave(`["vendor/中文模型"]`)
	callSave(`[]`)
}

func TestAndroidModelProtocolRoutesEachModel(t *testing.T) {
	useFixtureStore(t)
	var mu sync.Mutex
	var hits []string
	upstream := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		var body struct{ Model string }
		if err := json.NewDecoder(r.Body).Decode(&body); err != nil {
			http.Error(w, "invalid fixture request", http.StatusBadRequest)
			return
		}
		mu.Lock()
		hits = append(hits, r.URL.Path+" "+body.Model)
		mu.Unlock()
		w.Header().Set("Content-Type", "text/event-stream")
		switch r.URL.Path {
		case "/v1/responses":
			io.WriteString(w, `data: {"type":"response.created","response":{"id":"r","object":"response","status":"in_progress","model":"pinned","output":[]}}`+"\n\n"+
				`data: {"type":"response.output_text.delta","item_id":"m","output_index":0,"content_index":0,"delta":"fixture reply"}`+"\n\n"+
				`data: {"type":"response.completed","response":{"id":"r","object":"response","status":"completed","model":"pinned","output":[{"type":"message","id":"m","role":"assistant","content":[{"type":"output_text","text":"fixture reply"}]}]}}`+"\n\n")
		case "/v1/chat/completions":
			io.WriteString(w, `data: {"id":"c","object":"chat.completion.chunk","choices":[{"index":0,"delta":{"content":"fixture reply"},"finish_reason":"stop"}]}`+"\n\ndata: [DONE]\n\n")
		default:
			http.NotFound(w, r)
		}
	}))
	defer upstream.Close()
	edit := vendorEdit{vendor: vendor{ID: "protocol-fixture", Name: "Protocol Fixture",
		Chat: upstream.URL + "/v1", Responses: upstream.URL + "/v1", Models: []string{"pinned", "automatic"},
		ModelLimits: map[string]provider.MobileModelLimit{"pinned": {RequestProtocol: provider.Responses}}}, Key: "fixture-only"}
	save := func() {
		t.Helper()
		// Android includes modelLimits even when clearing its last override.
		body, err := json.Marshal(struct {
			vendorEdit
			ModelLimits map[string]provider.MobileModelLimit `json:"modelLimits"`
		}{edit, edit.ModelLimits})
		if err != nil {
			t.Fatal(err)
		}
		w := httptest.NewRecorder()
		saveVendor(w, httptest.NewRequest(http.MethodPost, "/android/provider", strings.NewReader(string(body))))
		if w.Code != http.StatusOK {
			t.Fatalf("could not save provider: %d %s", w.Code, w.Body.String())
		}
	}
	save()
	h := gateway.New().Handler()
	ask := func(model string, status int) {
		t.Helper()
		w := httptest.NewRecorder()
		body := `{"model":"protocol-fixture/` + model + `","stream":true,"messages":[{"role":"user","content":"hi"}]}`
		h.ServeHTTP(w, httptest.NewRequest(http.MethodPost, "/v1/chat/completions", strings.NewReader(body)))
		if w.Code != status || (status == http.StatusOK && !strings.Contains(w.Body.String(), "fixture reply")) ||
			(status == http.StatusBadRequest && !strings.Contains(w.Body.String(), "no responses endpoint configured")) {
			t.Fatalf("%s: %d %s", model, w.Code, w.Body.String())
		}
	}
	ask("pinned", http.StatusOK)
	ask("automatic", http.StatusOK)
	edit.Responses = ""
	save()
	ask("pinned", http.StatusBadRequest)
	edit.ModelLimits = map[string]provider.MobileModelLimit{}
	save()
	ask("pinned", http.StatusOK)
	mu.Lock()
	defer mu.Unlock()
	want := []string{"/v1/responses pinned", "/v1/chat/completions automatic", "/v1/chat/completions pinned"}
	if !slices.Equal(hits, want) {
		t.Fatalf("upstream requests = %v, want %v", hits, want)
	}
}

func TestAndroidTogglingProviderPreservesItsConfiguration(t *testing.T) {
	useFixtureStore(t)
	const id = "toggle-fixture"
	const model = "fixture-model"
	const url = "http://127.0.0.1:1/v1"
	if err := provider.Save(provider.Provider{ID: id, Name: "Fixture", Key: "fixture-only", Chat: url,
		Models: []string{model}, MobileModelLimits: map[string]provider.MobileModelLimit{model: {RequestProtocol: provider.Chat}}}); err != nil {
		t.Fatal(err)
	}
	for _, step := range []struct {
		payload string
		on      bool
	}{
		{`{"id":"toggle-fixture","enabled":false}`, false},
		{`{"id":"toggle-fixture","enabled":true}`, true},
	} {
		w := httptest.NewRecorder()
		setVendorEnabled(w, httptest.NewRequest(http.MethodPost, "/android/provider/enabled", strings.NewReader(step.payload)))
		if w.Code != http.StatusOK {
			t.Fatalf("status %d: %s", w.Code, w.Body.String())
		}
		p, err := provider.Find(id)
		if err != nil {
			t.Fatal(err)
		}
		if p.Off == step.on || p.Chat != url || p.Key != "fixture-only" ||
			!slices.Equal(p.Models, []string{model}) || p.MobileModelAPI(model) != provider.Chat {
			t.Fatal("provider state or saved configuration changed unexpectedly")
		}
		listed := slices.ContainsFunc(provider.Catalog(), func(entry provider.Entry) bool { return entry.ID == id+"/"+model })
		if listed != step.on {
			t.Fatalf("model listed = %v, want %v", listed, step.on)
		}
	}
}

func TestAndroidResponsesDetectionUsesStreaming(t *testing.T) {
	useFixtureStore(t)
	upstream := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/v1/responses" {
			http.NotFound(w, r)
			return
		}
		var request struct {
			Stream bool
			Model  string
		}
		if json.NewDecoder(r.Body).Decode(&request) != nil || !request.Stream ||
			r.Header.Get("Accept") != "text/event-stream" || request.Model != "og/gpt-fixture" {
			http.Error(w, "streaming required", http.StatusBadRequest)
			return
		}
		w.Header().Set("Content-Type", "text/event-stream")
		io.WriteString(w, "data: {\"type\":\"response.output_text.delta\",\"delta\":\"ok\"}\n\n")
	}))
	defer upstream.Close()
	edit := vendorEdit{vendor: vendor{ID: "probe-fixture", Name: "Fixture", Responses: upstream.URL + "/v1",
		Models: []string{"gpt-other", "og/gpt-fixture"}}, Key: "fixture-only", Model: "og/gpt-fixture"}
	payload, err := json.Marshal(edit)
	if err != nil {
		t.Fatal(err)
	}
	w := httptest.NewRecorder()
	probeVendor(w, httptest.NewRequest(http.MethodPost, "/android/probe", strings.NewReader(string(payload))))
	var reply struct{ Results []provider.Detection }
	if w.Code != http.StatusOK || json.Unmarshal(w.Body.Bytes(), &reply) != nil ||
		!slices.ContainsFunc(reply.Results, func(d provider.Detection) bool {
			return d.Protocol == provider.Responses && d.OK && d.Model == "og/gpt-fixture"
		}) {
		t.Fatalf("streaming Responses detection failed: %d %s", w.Code, w.Body.String())
	}
}

func useFixtureStore(t *testing.T) {
	t.Helper()
	home := t.TempDir()
	for name, value := range map[string]string{
		"HOME": home, "USERPROFILE": home,
		"XDG_CONFIG_HOME":    filepath.Join(home, "config"),
		"XDG_DATA_HOME":      filepath.Join(home, "data"),
		"XDG_CACHE_HOME":     filepath.Join(home, "cache"),
		"MAGPIE_NO_ACCOUNTS": "1",
	} {
		t.Setenv(name, value)
	}
	if err := provider.UsePrivateStore(make([]byte, 32)); err != nil {
		t.Fatal(err)
	}
}

func checkNativeCatalog(t *testing.T) {
	t.Helper()
	if err := provider.Save(provider.Provider{
		ID: "fixture", Name: "Fixture", Chat: "http://127.0.0.1:1/v1",
		MediaURL: "http://127.0.0.1:1/v1", Models: []string{"text", "picture", "clip"},
	}); err != nil {
		t.Fatal(err)
	}
	if err := settings.Edit(func(st *settings.Settings) error {
		st.ModelKinds = map[string]string{"fixture/picture": provider.KindImage, "fixture/clip": provider.KindVideo}
		return nil
	}); err != nil {
		t.Fatal(err)
	}
	reply := httptest.NewRecorder()
	snapshot(reply, httptest.NewRequest("GET", "/android/settings", nil))
	if reply.Code != 200 {
		t.Fatalf("snapshot status %d: %s", reply.Code, reply.Body.String())
	}
	var body struct {
		Models  []string     `json:"models"`
		Entries []modelEntry `json:"entries"`
		Drawers []string     `json:"drawers"`
	}
	if err := json.Unmarshal(reply.Body.Bytes(), &body); err != nil {
		t.Fatal(err)
	}
	if !slices.Equal(body.Models, []string{"fixture/text"}) || len(body.Entries) != 1 || body.Entries[0].ID != "fixture/text" {
		t.Fatalf("chat and title catalog contains media: %+v", body)
	}
	if !slices.Equal(body.Drawers, []string{"fixture/picture"}) {
		t.Fatalf("image route was lost: %v", body.Drawers)
	}
}

func TestAndroidRoutingGroup(t *testing.T) {
	useFixtureStore(t)
	models := make(chan string, 1)
	upstream := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		var req struct{ Model string }
		if r.URL.Path != "/v1/chat/completions" || json.NewDecoder(r.Body).Decode(&req) != nil {
			http.Error(w, "unexpected request", 400)
			return
		}
		if r.Header.Get("Authorization") != "Bearer fixture-only" {
			t.Error("direct key changed")
		}
		models <- req.Model
		w.Header().Set("Content-Type", "application/json")
		io.WriteString(w, `{"id":"chat-1","object":"chat.completion","model":"text","choices":[{"index":0,"message":{"role":"assistant","content":"direct"},"finish_reason":"stop"}]}`)
	}))
	defer upstream.Close()
	for _, id := range []string{"local", "other"} {
		if err := provider.Save(provider.Provider{ID: id, Name: id, Chat: upstream.URL + "/v1", Key: "fixture-only", Models: []string{"text"}}); err != nil {
			t.Fatal(err)
		}
	}
	if err := provider.SaveGroup(provider.Group{ID: "daily", Name: "Daily", Members: []string{"local/text", "group/auto-text"}}); err != nil {
		t.Fatal(err)
	}
	if len(provider.Groups()) < 2 {
		t.Fatal("fixture requires both manual and discovered groups")
	}
	release, err := directModelsOnly()
	if err != nil {
		t.Fatal(err)
	}
	defer release()
	if provider.AutoGroupsOn() || provider.GroupsServed() || len(provider.Groups()) != 0 {
		t.Fatal("routing groups still enabled")
	}
	stored, err := provider.StoredGroups()
	if err != nil || len(stored) != 1 || stored[0].ID != "daily" || !slices.Contains(stored[0].Members, "group/auto-text") {
		t.Fatal("lost saved group")
	}
	core := gateway.New()
	handler := surface(startup{Management: "manage", Model: "model"}, core.Handler(), http.HandlerFunc(core.MobileSearch))
	call := func(path, token, body string, status int) []byte {
		t.Helper()
		method := "POST"
		if body == "" {
			method = "GET"
		}
		req := httptest.NewRequest(method, "http://dsh-magpie.internal"+path, strings.NewReader(body))
		req.Header.Set("Authorization", "Bearer "+token)
		req.Header.Set("Content-Type", "application/json")
		res := httptest.NewRecorder()
		handler.ServeHTTP(res, req)
		if res.Code != status {
			t.Fatalf("%s %s got %d: %s", path, body, res.Code, res.Body.String())
		}
		return res.Body.Bytes()
	}
	call("/android/group", "manage", `{"action":"restore","id":"daily"}`, 404)
	call("/android/function", "manage", `{"kind":"vision","plan":{"auto":true,"vendors":[{"id":"group","on":true,"models":[{"id":"group/daily","on":true}]}]}}`, 400)
	call("/android/settings", "manage", `{"imageGen":"auto/text"}`, 400)
	for _, payload := range [][]byte{call("/android/settings", "manage", "", 200), call("/v1/models", "model", "", 200)} {
		list := string(payload)
		for _, forbidden := range []string{`"groups"`, "group/", "auto/"} {
			if strings.Contains(list, forbidden) {
				t.Fatalf("group leaked in model directory: %s", list)
			}
		}
		if !strings.Contains(list, "local/text") || !strings.Contains(list, "other/text") {
			t.Fatalf("missing direct models: %s", list)
		}
	}
	for _, id := range []string{"group/daily", "group/auto-text", "auto/text", "auto/text:high", "daily", "text", "group~daily", "magpie-core-group/daily"} {
		call("/v1/chat/completions", "model", `{"model":"`+id+`","messages":[{"role":"user","content":"hi"}]}`, 400)
	}
	for _, path := range []string{"/v1/responses", "/v1/responses/compact", "/v1/messages", "/v1/images/generations", "/v1/images/edits", "/v1/videos"} {
		call(path, "model", `{"model":"group/auto-text","input":"hello","messages":[{"role":"user","content":"hi"}]}`, 400)
	}
	if len(models) != 0 {
		t.Fatal("group request reached upstream")
	}
	call("/v1/chat/completions", "model", `{"model":"local/text","messages":[{"role":"user","content":"hello"}]}`, 200)
	select {
	case got := <-models:
		if got != "text" {
			t.Fatalf("upstream model %q", got)
		}
	default:
		t.Fatal("direct model unreachable")
	}
}

func TestRetireGroupPicks(t *testing.T) {
	useFixtureStore(t)
	st := settings.Settings{Vision: "group/daily", ImageGen: "local/picture", MobileRoutes: map[string]settings.MobileRoute{"video": {Auto: true, Vendors: []settings.MobileVendor{{ID: "auto", On: true, Models: []settings.MobileModel{{ID: "auto/clip", On: true}}}}}}}
	retireGroupPicks(&st)
	retireGroupPicks(&st)
	for _, kind := range []string{"vision", "video"} {
		plan := gateway.MobilePlan(st.MobileRoutes[kind], []string{"other/new"})
		if !plan.Disabled || len(plan.Targets()) != 0 {
			t.Fatalf("retired %s route migrated to another provider", kind)
		}
	}
	if st.ImageGen != "local/picture" || st.Vision != "off" || st.VideoGen != "" {
		t.Fatal("wrong media selection")
	}
}

func TestLegacyAutoVendor(t *testing.T) {
	useFixtureStore(t)
	if _, _, err := provider.Restore([]provider.Provider{{ID: "auto", Name: "Legacy", Chat: "http://127.0.0.1:1/v1", Key: "fixture-only", Models: []string{"text"}}}); err != nil {
		t.Fatal(err)
	}
	release, err := directModelsOnly()
	if err != nil {
		t.Fatal(err)
	}
	defer release()
	st := settings.Settings{Vision: "auto/text"}
	retireGroupPicks(&st)
	if st.Vision != "auto/text" || groupRef("auto") || !directModel("auto/text") || !groupRef("group/auto-text") || groupRef("local/group/foo") {
		t.Fatal("legacy direct provider mistaken for a group")
	}
}

func TestMobileKeyRateManagementOnly(t *testing.T) {
	useFixtureStore(t)
	core := gateway.New()
	handler := surface(startup{Management: "manage", Model: "model"}, core.Handler(), http.HandlerFunc(core.MobileSearch))
	for token, want := range map[string]int{"manage": 200, "model": 401} {
		req := httptest.NewRequest("POST", "http://dsh-magpie.internal/android/key-rate", strings.NewReader(`{"id":"missing"}`))
		req.Header.Set("Authorization", "Bearer "+token)
		req.Header.Set("Content-Type", "application/json")
		res := httptest.NewRecorder()
		handler.ServeHTTP(res, req)
		if res.Code != want || (want == 200 && strings.TrimSpace(res.Body.String()) != "{}") {
			t.Fatalf("unexpected key-rate response: %d %s", res.Code, res.Body.String())
		}
	}
}
