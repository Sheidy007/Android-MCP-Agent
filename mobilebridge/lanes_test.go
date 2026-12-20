package mobilebridge

import "testing"

func TestStagingDoesNotBlockProject(t *testing.T) {
	var lanes commandLanes
	upload := lanes.acquire("adb_push")
	edit := lanes.acquire("sculpt_batch")
	if upload == nil || edit == nil {
		t.Fatal("independent operations blocked")
	}
	for _, s := range []string{"sculpt_review", "sculpt_batch", "adb_push", "adb_install", "adb_shell", "ui_batch"} {
		if lanes.acquire(s) != nil {
			t.Fatal("unsafe overlap", s)
		}
	}
	upload()
	if lanes.acquire("adb_install") != nil {
		t.Fatal("install during edit")
	}
	edit()
	stop := lanes.acquire("adb_install")
	if stop == nil || lanes.acquire("sculpt_batch") != nil || lanes.acquire("adb_push") != nil {
		t.Fatal("install not exclusive")
	}
	stop()
	if lanes.acquire("sculpt_status") == nil {
		t.Fatal("leaked busy lane")
	}
}

func TestOnlyTemporaryUploadsOverlap(t *testing.T) {
	if laneFor("adb_push", []byte(`{"path":"/data/local/tmp/sf28-518e550.zip"}`)) != "adb_push" {
		t.Fatal("staging blocked")
	}
	for _, args := range []string{`{}`, `{"path":"/data/local/tmp/../projects/file"}`, `{"path":"/sdcard/model.sfproj"}`, `{"path":"/data/local/tmp/."}`} {
		if laneFor("adb_push", []byte(args)) != "exclusive" {
			t.Fatal("unsafe upload", args)
		}
	}
}
