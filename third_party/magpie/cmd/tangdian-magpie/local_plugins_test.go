package main

import (
	"archive/zip"
	"bytes"
	"encoding/binary"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"github.com/yetone/magpie/internal/gateway"
	"github.com/yetone/magpie/internal/gwmw"
	"github.com/yetone/magpie/internal/middleware"
	"github.com/yetone/magpie/internal/plugin"
	"github.com/yetone/magpie/internal/provider"
	"github.com/yetone/magpie/internal/testenv"
)

func requestZIP(t *testing.T, pairs ...string) []byte {
	t.Helper()
	var buf bytes.Buffer
	z := zip.NewWriter(&buf)
	for i := 0; i < len(pairs); i += 2 {
		h := &zip.FileHeader{Name: pairs[i]}
		if h.Name == "link" {
			h.SetMode(os.ModeSymlink | 0777)
		}
		w, err := z.CreateHeader(h)
		if err != nil {
			t.Fatal(err)
		}
		if _, err = w.Write([]byte(pairs[i+1])); err != nil {
			t.Fatal(err)
		}
	}
	if err := z.Close(); err != nil {
		t.Fatal(err)
	}
	return buf.Bytes()
}

func TestLocalRequests(t *testing.T) {
	useFixtureStore(t)
	plugin.RestrictExternalTo(mobilePluginSpecs()...)
	plugin.AllowLocalRequests(allowedRequestPackage)
	t.Cleanup(func() { plugin.AllowLocalRequests(nil); plugin.RestrictExternalTo(); middleware.Reload() })
	if err := os.MkdirAll(filepath.Dir(plugin.ListPath()), 0700); err != nil {
		t.Fatal(err)
	}
	seed := plugin.List{Plugins: []plugin.Entry{{Spec: webSearchPluginSpec, Off: true}, {Spec: workBuddyPluginSpec, Off: true}, {Spec: "outside@1"}}, Config: map[string]any{"keep": true}}
	data, _ := json.Marshal(seed)
	if err := os.WriteFile(plugin.ListPath(), data, 0600); err != nil {
		t.Fatal(err)
	}
	api := surface(startup{Management: "manage", Model: "model"}, http.NotFoundHandler(), http.NotFoundHandler())
	type reply struct {
		Error   string
		Plugin  localPlugin
		Plugins []localPlugin
	}
	call := func(route string, body []byte) reply {
		t.Helper()
		method := "POST"
		if route == "" {
			method = "GET"
		}
		r := httptest.NewRequest(method, "http://dsh-magpie.internal/android/plugins/local"+route, bytes.NewReader(body))
		r.Header.Set("Authorization", "Bearer model")
		w := httptest.NewRecorder()
		api.ServeHTTP(w, r)
		if w.Code != 401 {
			t.Fatalf("model token on %s: %d", route, w.Code)
		}
		r.Header.Set("Authorization", "Bearer manage")
		w = httptest.NewRecorder()
		api.ServeHTTP(w, r)
		var out reply
		if w.Code != 200 || json.Unmarshal(w.Body.Bytes(), &out) != nil {
			t.Fatalf("%s: %d %s", route, w.Code, w.Body.String())
		}
		return out
	}
	manage := func(action string) reply {
		return call("/manage", []byte(`{"name":"@test/fixture","action":"`+action+`","options":{"value":7}}`))
	}
	manifest := `{"name":"@test/fixture","version":"1","magpie":{"hooks":"./async.mjs","gateway":"src/test.js","page":{"file":"index.html"},"options":{"value":3}},"scripts":{"install":"ignored"}}`
	makeZip := func(pkg string) []byte {
		return requestZIP(t, "bundle/package.json", pkg,
			"bundle/async.mjs", "export async function onRequest(body,ctx) {body.messages[0].content += '/hook' + ctx.options.value; return body}",
			"bundle/src/test.js", "export function onRequest(body,ctx) {body.messages[0].content += '/mw' + ctx.options.value; return body}")
	}
	zipData := makeZip(manifest)
	p := call("/inspect", zipData).Plugin
	if !p.Hooks || !p.Middleware || p.Enabled || p.Options["value"] != float64(3) || len(call("", nil).Plugins) != 0 {
		t.Fatalf("inspect: %+v", p)
	}
	if _, err := os.Stat(requestRoot()); !os.IsNotExist(err) {
		t.Fatal("inspect wrote a directory")
	}
	installed := call("/install", zipData)
	if len(installed.Plugins) != 1 || installed.Plugins[0].Enabled || plugin.HasGateway() || middleware.On() != 0 {
		t.Fatalf("install: %+v", installed)
	}
	old, _ := localSpec(p.Name)
	if page, _ := plugin.Window(old); page != nil {
		t.Fatal("desktop page retained")
	}
	if got := manage("enable"); got.Error != "" || !plugin.HasGateway() || middleware.On() != 1 || len(plugin.Load().Plugins) != 3 {
		t.Fatalf("enable: %+v", got)
	}
	t.Run("Bun", func(t *testing.T) {
		t.Setenv("MAGPIE_BUN", testenv.Bun(t))
		t.Cleanup(plugin.Settle)
		check := localRequestUpstream(t)
		check("hello/hook3/mw3", "client/1")
		if got := manage("configure"); got.Error != "" {
			t.Fatal(got.Error)
		}
		check("hello/hook7/mw7", "client/1")
	})
	if got := manage("configure"); got.Error != "" {
		t.Fatal(got.Error)
	}
	// Keep synchronous coverage on machines without Bun.
	run := middleware.Begin(middleware.Info{})
	body, _ := run.Request([]byte(`{"messages":[{"content":"hello"}]}`))
	run.End()
	if !bytes.Contains(body, []byte("hello/mw7")) {
		t.Fatalf("middleware options: %s", body)
	}
	if got := call("/manage", []byte(`{"name":"@test/fixture","action":"configure","options":null}`)); got.Error != "invalid_options" {
		t.Fatal(got)
	}
	if got := call("/install", []byte("bad")); got.Error != "invalid_zip" || !plugin.HasGateway() {
		t.Fatal(got)
	}
	updated := call("/install", makeZip(strings.Replace(manifest, `"1"`, `"2"`, 1)))
	if len(updated.Plugins) != 1 || updated.Plugins[0].Version != "2" || updated.Plugins[0].Enabled || updated.Plugins[0].Options["value"] != float64(7) || plugin.HasGateway() || middleware.On() != 0 {
		t.Fatal(updated)
	}
	if _, err := os.Stat(old); !os.IsNotExist(err) {
		t.Fatal("stale package")
	}
	if got := manage("enable"); got.Error != "" {
		t.Fatal(got)
	}
	if got := manage("disable"); got.Error != "" || plugin.HasGateway() || middleware.On() != 0 {
		t.Fatal(got)
	}
	if got := manage("remove"); got.Error != "" || len(got.Plugins) != 0 {
		t.Fatal(got)
	}
	if got := call("/manage", []byte(`{"name":"`+webSearchPackage+`","action":"remove"}`)); got.Error != "not_found" {
		t.Fatal(got)
	}
	list, err := plugin.LoadNow()
	if err != nil || len(list.Plugins) != 3 || list.Config["keep"] != true || len(plugin.Load().Plugins) != 2 {
		t.Fatalf("existing list changed: %+v %v", list, err)
	}
}

func localRequestUpstream(t *testing.T) func(string, string) {
	t.Helper()
	upstream := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		var body struct{ Messages []struct{ Content string } }
		if json.NewDecoder(r.Body).Decode(&body) != nil || len(body.Messages) == 0 {
			http.Error(w, "no message", 400)
			return
		}
		w.Header().Set("Content-Type", "application/json")
		message := map[string]string{"role": "assistant", "content": body.Messages[0].Content + " " + r.UserAgent()}
		choice := map[string]any{"index": 0, "message": message, "finish_reason": "stop"}
		writeJSON(w, map[string]any{"model": "text", "choices": []any{choice}})
	}))
	t.Cleanup(upstream.Close)
	if err := provider.Save(provider.Provider{ID: "local", Name: "local", Chat: upstream.URL + "/v1", Key: "fixture-only", Models: []string{"text"}}); err != nil {
		t.Fatal(err)
	}
	release, err := directModelsOnly()
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(release)
	t.Cleanup(gwmw.Use(middleware.Chain{}))
	h := surface(startup{Model: "model", Management: "manage"}, gateway.New().Handler(), http.NotFoundHandler())
	return func(want, ua string) {
		t.Helper()
		r := httptest.NewRequest("POST", "http://dsh-magpie.internal/v1/chat/completions", strings.NewReader(`{"model":"local/text","messages":[{"role":"user","content":"hello"}]}`))
		r.Header.Set("Authorization", "Bearer model")
		r.Header.Set("User-Agent", ua)
		w := httptest.NewRecorder()
		h.ServeHTTP(w, r)
		if w.Code != 200 || !strings.Contains(w.Body.String(), want+" "+ua) {
			t.Fatalf("upstream: %d %s", w.Code, w.Body.String())
		}
	}
}

func TestLocalRequestZIP(t *testing.T) {
	// A small archive with a large declared expansion must fail before opening the file.
	large := requestZIP(t, "package.json", "{}")
	central := bytes.Index(large, []byte("PK\x01\x02"))
	binary.LittleEndian.PutUint32(large[central+24:], maxLocalBytes+1)
	if _, _, code := inspectRequestZIP(bytes.NewReader(large)); code != "too_large" {
		t.Fatalf("expansion limit: %q", code)
	}
	const head = `{"name":"test","version":"1",`
	const hooks = `"magpie":{"hooks":"./entry.mjs"}}`
	for _, tc := range []struct{ pkg, extra, want string }{
		{head + hooks, "", ""},
		{head + `"magpie":{"middleware":"entry.mjs"}}`, "", ""},
		{head + `"magpie":{"gateway":"entry.mjs"}}`, "", ""},
		{head + `"magpie":{"hooks":"../entry.mjs"}}`, "", "unsafe_path"},
		{head + `"magpie":{"gateway":"missing.js"}}`, "", "invalid_manifest"},
		{head + `"main":"entry.mjs",` + hooks, "", "unsupported_plugin"},
		{head + `"exports":{".":"entry.mjs"},` + hooks, "", "unsupported_plugin"},
		{head + `"magpie":{"provider":"x","hooks":"entry.mjs"}}`, "", "unsupported_plugin"},
		{head + hooks, "index.js", "unsupported_plugin"},
		{head + hooks, "../outside", "unsafe_path"}, {head + hooks, "/abs", "unsafe_path"},
		{head + hooks, "C:\\abs", "unsafe_path"}, {head + hooks, "link", "unsafe_path"},
		{head + hooks, "entry.mjs", "unsafe_path"}, {head + hooks, "nested/package.json", "invalid_manifest"},
	} {
		pairs := []string{"package.json", tc.pkg, "entry.mjs", "static fixture"}
		if tc.extra != "" {
			pairs = append(pairs, tc.extra, "payload")
		}
		if _, _, code := inspectRequestZIP(bytes.NewReader(requestZIP(t, pairs...))); code != tc.want {
			t.Errorf("%s %s: %q, want %q", tc.pkg, tc.extra, code, tc.want)
		}
	}
}
