package main

import (
	"context"
	"errors"
	"net"
	"net/http"
	"slices"
	"strings"
	"time"

	"github.com/yetone/magpie/internal/provider"
)

// The phone serves Handler on its own socket, without ListenAndServe's model
// maintenance. Wait for the official discovery before publishing the catalog;
// its saved lists and failed-list retry gate also cover upgrades and restarts.
func mobileSettings(w http.ResponseWriter, r *http.Request) {
	provider.FetchNew(8 * time.Second)
	snapshot(w, r)
}

// A user-requested check or completed sign-in can retry immediately, even when
// automatic discovery is backing off. Fetch persists the account's own list.
func refreshMobileAccountModels(w http.ResponseWriter, r *http.Request) {
	var in struct{ Agent string }
	if !decodeInput(w, r, &in) {
		return
	}
	if !mobileAccountAgent(in.Agent) {
		http.Error(w, "unsupported account", http.StatusBadRequest)
		return
	}
	p, err := provider.Find(in.Agent)
	if err != nil || p.Account == nil || !p.Ready() || p.Off {
		accountSnapshot(w, map[string]string{in.Agent: "unavailable"})
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 20*time.Second)
	defer cancel()
	models, err := p.Fetch(ctx)
	modelErrors := map[string]string{}
	if err != nil {
		modelErrors[in.Agent] = mobileModelError(err)
	} else if len(models) == 0 {
		modelErrors[in.Agent] = "empty"
	}
	accountSnapshot(w, modelErrors)
}

// Return only stable categories. Upstream errors may contain credentials,
// signed URLs or account details and must never be sent to the phone verbatim.
func mobileModelError(err error) string {
	var network net.Error
	text := strings.ToLower(err.Error())
	switch {
	case errors.Is(err, context.DeadlineExceeded):
		return "timeout"
	case errors.Is(err, provider.ErrSIWCSignIn), strings.Contains(text, "401"),
		strings.Contains(text, "invalid_grant"), strings.Contains(text, "revoked"):
		return "auth"
	case strings.Contains(text, "403"):
		return "denied"
	case strings.Contains(text, "429"), strings.Contains(text, "402"):
		return "quota"
	case errors.As(err, &network):
		return "network"
	case strings.Contains(text, "listed no"), strings.Contains(text, "lists no"):
		return "empty"
	default:
		return "failed"
	}
}

// Only the phone's own OpenAI sign-ins are exposed, without their credentials.
func mobileAccountAgent(agent string) bool {
	return agent == "codex" || agent == provider.ChatGPTAPIID
}

func mobileAccounts(w http.ResponseWriter, _ *http.Request) {
	accounts := []provider.Login{}
	for _, agent := range []string{provider.ChatGPTAPIID, "codex"} {
		accounts = append(accounts, provider.Logins(agent)...)
	}
	writeJSON(w, map[string]any{"accounts": accounts})
}

func startMobileAccountSignIn(w http.ResponseWriter, r *http.Request) {
	var in struct{ Agent, Site, User string }
	if !decodeInput(w, r, &in) {
		return
	}
	if !mobileAccountAgent(in.Agent) || in.Site != "" && (in.Agent != "codex" || in.Site != provider.CodexDeviceSite) {
		http.Error(w, "unsupported account sign-in", http.StatusBadRequest)
		return
	}
	if in.User != "" && !hasMobileAccount(in.Agent, in.User) {
		http.Error(w, "account not found", http.StatusNotFound)
		return
	}
	state, err := provider.StartSignInWith(in.Agent, provider.SignInOptions{Site: in.Site, User: in.User})
	if err != nil {
		writeJSON(w, map[string]string{"state": "failed", "error": "signin_unavailable"})
		return
	}
	writeJSON(w, state)
}

func mobileAccountSignInStatus(w http.ResponseWriter, r *http.Request) {
	state, ok := provider.SignInStatus(r.URL.Query().Get("id"))
	if !ok || !mobileAccountAgent(state.Agent) {
		http.Error(w, "sign-in not found", http.StatusNotFound)
		return
	}
	// Upstream error bodies can contain account details. The UI uses a local message.
	if state.Error != "" {
		state.Error = "signin_failed"
	}
	writeJSON(w, state)
}

func cancelMobileAccountSignIn(w http.ResponseWriter, r *http.Request) {
	var in struct{ ID string }
	if !decodeInput(w, r, &in) {
		return
	}
	state, ok := provider.SignInStatus(in.ID)
	if !ok || !mobileAccountAgent(state.Agent) {
		http.Error(w, "sign-in not found", http.StatusNotFound)
		return
	}
	provider.CancelSignIn(in.ID)
	writeJSON(w, map[string]string{"state": "canceled"})
}

func hasMobileAccount(agent, user string) bool {
	return slices.ContainsFunc(provider.Logins(agent), func(l provider.Login) bool { return l.User == user })
}

func changeMobileAccount(w http.ResponseWriter, r *http.Request) {
	var in struct{ Agent, User, Action string }
	if !decodeInput(w, r, &in) {
		return
	}
	if !mobileAccountAgent(in.Agent) || in.User == "" || !hasMobileAccount(in.Agent, in.User) {
		http.Error(w, "account not found", http.StatusNotFound)
		return
	}
	var err error
	switch in.Action {
	case "use":
		err = provider.SwitchLogin(in.Agent, in.User)
	case "remove":
		err = provider.ForgetLogin(in.Agent, in.User)
	default:
		http.Error(w, "unsupported account action", http.StatusBadRequest)
		return
	}
	if err != nil {
		writeJSON(w, map[string]string{"error": "account_update_failed"})
		return
	}
	mobileAccounts(w, r)
}
