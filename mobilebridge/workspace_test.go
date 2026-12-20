package mobilebridge

import (
	"encoding/json"
	"fmt"
	"os"
	"strings"
	"testing"
)

func TestWorkspaceRoutes(t *testing.T) {
	if len(workflows) != 14 {
		t.Fatal("missing task")
	}
	seen := map[string]bool{}
	for _, spec := range tools {
		if seen[spec.name] || !json.Valid([]byte(spec.schema)) {
			t.Fatal(spec.name)
		}
		seen[spec.name] = true
	}
	for _, w := range workflows {
		if !seen[w.name] {
			t.Fatal(w.name)
		}
		for _, tool := range strings.Fields(w.commands) {
			name, b, _, err := routeWorkspace(w.name, []byte(fmt.Sprintf(`{"tool":%q,"version":"v1","part_id":5,"batch_id":"check"}`, tool)))
			if err != nil || name != "sculpt_batch" || !strings.Contains(string(b), `"expected_part_id":5`) || !strings.Contains(string(b), `"expected_version":"v1"`) {
				t.Fatal(w.name, tool)
			}
		}
		if _, _, _, err := routeWorkspace(w.name, []byte(`{"tool":"adb_shell","version":"v1","part_id":5,"batch_id":"x"}`)); err == nil {
			t.Fatal(w.name)
		}
	}
	name, b, _, err := routeWorkspace("observe", []byte(`{"references":"0 1 2","focus":1}`))
	if err != nil || name != "sculpt_review" || !strings.Contains(string(b), "workspace") {
		t.Fatal(string(b))
	}
	ok := `{"progress":{"completed":1,"finished":true,"version":"v2"},"results":[{"state":{"ok":true,"active_id":7,"version":"v2"}}]}`
	if shortAcknowledgement(ok) != `["ok",7,"v2"]` {
		t.Fatal(shortAcknowledgement(ok))
	}
	stop := strings.Replace(ok, "true", "false", 1)
	if shortAcknowledgement(stop) != stop {
		t.Fatal("lost progress")
	}
}

func TestWorkspaceHelpMatchesSchema(t *testing.T) {
	source, err := os.ReadFile("../app/src/main/java/dev/local/mcpagent/SculptClient.java")
	if err != nil {
		t.Fatal(err)
	}
	for _, w := range workflows {
		if !strings.Contains(string(source), `"@`+w.name+" "+w.commands+`"`) {
			t.Fatalf("Android help for %s differs from MCP schema", w.name)
		}
	}
}
