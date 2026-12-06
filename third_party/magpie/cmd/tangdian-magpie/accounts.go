package main

import (
	"net/http"
	"slices"

	"github.com/yetone/magpie/internal/provider"
)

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
