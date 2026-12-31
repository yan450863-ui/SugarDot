package main

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"

	"github.com/yetone/magpie/internal/provider"
)

func TestAndroidProviderIconAndHeadersSurviveEditing(t *testing.T) {
	useFixtureStore(t)
	icon := "deepseek-color"
	p, err := draftProvider(vendorEdit{vendor: vendor{ID: "icon-fixture", Name: "Fixture", Chat: "https://example.test/v1",
		Icon: &icon, Headers: map[string]string{"X-Fixture": "local"}}, Key: "local-fixture-key"})
	if err != nil {
		t.Fatal(err)
	}
	if err := provider.Save(*p); err != nil {
		t.Fatal(err)
	}
	// An older client that omits both fields must leave the stored values intact.
	p, err = draftProvider(vendorEdit{vendor: vendor{ID: p.ID, Name: "Edited", Chat: p.Chat}})
	if err != nil || p.Icon != icon || p.Headers["X-Fixture"] != "local" {
		t.Fatal("editing lost the icon or request headers")
	}
	row := vendorOf(*p)
	if row.Icon == nil || *row.Icon != icon || row.Headers["X-Fixture"] != "local" {
		t.Fatal("settings snapshot omitted the saved fields")
	}
}

func TestAndroidUserAgentChoice(t *testing.T) {
	useFixtureStore(t)
	v := vendor{ID: "ua-fixture", Name: "Fixture", Chat: "https://example.test/v1", MagpieUserAgent: new(true)}
	p, err := draftProvider(vendorEdit{vendor: v, Key: "fixture"})
	if err != nil || p.PassesUserAgent() || !*vendorOf(*p).MagpieUserAgent {
		t.Fatal("Magpie not selected", err)
	}
	if err := provider.Save(*p); err != nil {
		t.Fatal(err)
	}
	v.MagpieUserAgent = nil
	p, err = draftProvider(vendorEdit{vendor: v})
	if err != nil || p.PassesUserAgent() {
		t.Fatal("omitted choice changed setting", err)
	}
	v.MagpieUserAgent = new(false)
	p, err = draftProvider(vendorEdit{vendor: v})
	if err != nil || !p.PassesUserAgent() {
		t.Fatal("client not selected", err)
	}
	if err := provider.Save(*p); err != nil {
		t.Fatal(err)
	}
	p, err = provider.Find(v.ID)
	if err != nil || !p.PassesUserAgent() {
		t.Fatal("client choice not saved", err)
	}
}

func TestAndroidIconImportAndTraversal(t *testing.T) {
	useFixtureStore(t)
	const png = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jRZkAAAAASUVORK5CYII="
	w := httptest.NewRecorder()
	mobileProviderIcon(w, httptest.NewRequest(http.MethodPost, "/android/icons", strings.NewReader(`{"data":"`+png+`"}`)))
	var result map[string]string
	if w.Code != http.StatusOK || json.Unmarshal(w.Body.Bytes(), &result) != nil || !strings.HasPrefix(result["icon"], "file:") || !strings.HasPrefix(result["iconData"], "data:image/") {
		t.Fatalf("icon was not stored and served: %d %s", w.Code, w.Body.String())
	}
	if mobileIconData("file:../../providers.json") != "" || mobileIconData("https://example.test/logo.png") != "" {
		t.Fatal("icon reads must stay within the validated cache")
	}
}

func TestAndroidIconRejectsNonImagesAndModelCredential(t *testing.T) {
	useFixtureStore(t)
	w := httptest.NewRecorder()
	mobileProviderIcon(w, httptest.NewRequest(http.MethodPost, "/", strings.NewReader(`{"data":"bm90IGFuIGltYWdl"}`)))
	if w.Code != http.StatusBadRequest {
		t.Fatal("non-image input was accepted")
	}
	handler := surface(startup{Management: "manage-fixture", Model: "model-fixture"}, http.NotFoundHandler(), http.NotFoundHandler())
	r := httptest.NewRequest(http.MethodPost, "/android/icons", strings.NewReader(`{"data":""}`))
	r.Host = "dsh-magpie.internal"
	r.Header.Set("Authorization", "Bearer model-fixture")
	w = httptest.NewRecorder()
	handler.ServeHTTP(w, r)
	if w.Code != http.StatusUnauthorized {
		t.Fatal("model credentials reached the management-only icon endpoint")
	}
}
