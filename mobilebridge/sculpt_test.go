package mobilebridge

import (
	"encoding/json"
	"strings"
	"testing"
)

func TestSculptTools(t *testing.T) {
	seen := map[string]bool{}
	for _, spec := range tools {
		if !strings.HasPrefix(spec.name, "sculpt_") {
			continue
		}
		if seen[spec.name] || !json.Valid([]byte(spec.schema)) || spec.readOnly == (spec.name == "sculpt_batch" || spec.name == "sculpt_timelapse") {
			t.Fatal(spec.name)
		}
		seen[spec.name] = true
	}
	if len(seen) != 5 {
		t.Fatal(seen)
	}
	for tool, expected := range map[string]string{"get_screen_sequence": "image/jpeg", "sculpt_review": "image/png", "sculpt_batch": "image/png", "adb_shell": "", "sculpt_help": ""} {
		if mime, _ := frameLimits(tool); mime != expected {
			t.Fatal(tool, mime)
		}
	}
}

func TestSculptResult(t *testing.T) {
	for _, tc := range []struct {
		name, message string
		ok            bool
	}{
		{"sculpt_status", `{"active_id":7}`, true},
		{"sculpt_status", `{"active_id":"7"}`, false},
		{"sculpt_review", "Historical frames", true},
		{"sculpt_batch", `{"progress":{},"results":[{"state":{"version":"v1"}}]}`, true},
		{"sculpt_batch", `{"progress":{},"results":[]}`, false},
		{"sculpt_batch", `null`, false},
	} {
		if _, ok := sculptResult(tc.name, tc.message); ok != tc.ok {
			t.Fatal(tc)
		}
	}
}
