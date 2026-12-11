package main

import (
	"errors"
	"net/http"

	"github.com/yetone/magpie/internal/provider"
)

func changeGroup(w http.ResponseWriter, r *http.Request) {
	var edit struct {
		Action string         `json:"action"`
		ID     string         `json:"id"`
		Group  provider.Group `json:"group"`
		On     *bool          `json:"on"`
	}
	if !decodeInput(w, r, &edit) {
		return
	}
	var err error
	switch edit.Action {
	case "create", "save":
		id := edit.Group.ID
		if id == "" {
			id = provider.GroupSlug(edit.Group.Name)
		}
		exists := false
		for _, group := range provider.Groups() {
			if group.ID == id {
				exists = true
				break
			}
		}
		if exists != (edit.Action == "save") || (edit.Action == "save" && id != edit.ID) || id != provider.GroupSlug(id) || id == "" {
			http.Error(w, "group identity conflict", http.StatusConflict)
			return
		}
		edit.Group.ID = id
		err = provider.SaveGroup(edit.Group)
	case "switch":
		if edit.On == nil {
			err = errors.New("missing switch value")
		} else {
			err = provider.SwitchGroup(edit.ID, *edit.On)
		}
	case "remove":
		err = provider.DeleteGroup(edit.ID)
	case "restore":
		err = provider.ShowGroup(edit.ID)
	default:
		err = errors.New("unsupported action")
	}
	if err != nil {
		http.Error(w, "group change rejected", http.StatusBadRequest)
		return
	}
	snapshot(w, r)
}
