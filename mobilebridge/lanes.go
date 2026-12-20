package mobilebridge

import (
	"encoding/json"
	"regexp"
	"sync"
)

var temporaryFile = regexp.MustCompile(`^/data/local/tmp/[A-Za-z0-9_-][A-Za-z0-9_.-]*$`)

func laneFor(name string, payload []byte) string {
	if name == "adb_push" {
		var upload struct {
			Path string `json:"path"`
		}
		if json.Unmarshal(payload, &upload) != nil || !temporaryFile.MatchString(upload.Path) {
			return "exclusive"
		}
	}
	return name
}

// One project writer. Only file staging may overlap it. In particular,
// installs, arbitrary shell and UI commands still exclude project work.
type commandLanes struct {
	mu                          sync.Mutex
	project, staging, exclusive bool
}

func (l *commandLanes) acquire(name string) func() {
	l.mu.Lock()
	defer l.mu.Unlock()
	if l.exclusive {
		return nil
	}
	slot := &l.exclusive
	switch name {
	case "adb_push":
		slot = &l.staging
	case "sculpt_batch", "sculpt_review", "sculpt_status", "sculpt_help", "sculpt_timelapse":
		slot = &l.project
	default:
		if l.project || l.staging {
			return nil
		}
	}
	if *slot {
		return nil
	}
	*slot = true
	return func() { l.mu.Lock(); *slot = false; l.mu.Unlock() }
}
