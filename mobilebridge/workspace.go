package mobilebridge

import (
	"encoding/json"
	"errors"
	"strings"
)

// A small vocabulary over the existing guarded Android session. No alias calls
// the provider directly or substitutes a user-supplied transport name.
type workflow struct{ name, commands string }

var workflows = []workflow{
	{"inspect", "frame_pick surface_pick surface_contact sculpt_sections brush_list uv_sheet view_closeup view_turntable"},
	{"create", "part_append sculpt_loft reference_add reference_set reference_calibrate reference_hull sculpt_lid tube_from_curve"},
	{"reshape", "sculpt_pin sculpt_handles sculpt_move surface_fit transform deform_relax place_parts tube_repath"},
	{"sculpt", "stroke stroke_reference stroke_sequence brush_create brush_save brush_load brush_use brush_set_alpha"},
	{"select", "part_select part_visibility part_solo part_show_all mask_clear mask_lasso mask_by_facegroup mask_invert"},
	{"separate", "part_detach part_bisect part_split_groups part_split_masked"},
	{"combine", "sculpt_merge_copy part_join_copy curve_bridge part_boolean solidify"},
	{"refine", "sculpt_branch workspace_trim remesh qremesh mesh_fix subdiv_divide subdiv_level dyntopo micro_divide"},
	{"detail", "surface_pattern detail_pass layer_add layer_set_weight micro_noise mane_lock mane_guide mane_groom"},
	{"paint", "uv_auto uv_unwrap uv_pack texture_views texture_project texture_import texture_create"},
	{"material", "material_recipe texture_channels texture_map_import mesh_maps bake micro_bake displace_map"},
	{"validate", "asset_check mesh_check uv_info skeleton_info mesh_info"},
	{"checkpoint", "sculpt_checkpoint sculpt_trial sculpt_stage sculpt_brief sculpt_card sculpt_landmark"},
	{"finish", "save_project export_glb export_lods texture_export skeleton_bind skeleton_weight skeleton_clip skeleton_pose"},
}

func workflowCommands(name string) []string {
	for _, w := range workflows {
		if name == w.name {
			return strings.Fields(w.commands)
		}
	}
	return nil
}
func init() {
	tools = append(tools, toolSpec{"observe", "SculptForge photo + clay + overlay sheet. focus adds a zoomed row. Omit references for model views.",
		`{"type":"object","properties":{"references":{"type":"string"},"focus":{"type":"integer","minimum":0,"maximum":2},"zoom":{"type":"number","minimum":1,"maximum":16},"u":{"type":"number"},"v":{"type":"number"},"markers":{"type":"boolean"},"silhouette":{"type":"boolean"},"opacity":{"type":"number"},"survey":{"type":"boolean"},"views":{"type":"string"},"size":{"type":"integer","minimum":256,"maximum":384}},"additionalProperties":false}`, true})
	for _, w := range workflows {
		choices, _ := json.Marshal(strings.Fields(w.commands))
		tools = append(tools, toolSpec{w.name, "SculptForge. Exact args via sculpt_help. Use a fresh batch_id and current version and part ID from sculpt_status.",
			`{"type":"object","properties":{"tool":{"type":"string","enum":` + string(choices) + `},"args":{"type":"object","additionalProperties":true},"batch_id":{"type":"string","pattern":"^[a-zA-Z0-9._-]{1,64}$"},"version":{"type":"string","minLength":1},"part_id":{"type":"integer","minimum":1,"maximum":4294967295},"brief":{"type":"boolean"}},"additionalProperties":false,"required":["tool","batch_id","version","part_id"]}`, false})
	}
}

func routeWorkspace(name string, raw []byte) (string, []byte, bool, error) {
	choices := workflowCommands(name)
	if name != "observe" && choices == nil {
		return name, raw, false, nil
	}
	var a map[string]any
	if json.Unmarshal(raw, &a) != nil || a == nil {
		return "", nil, false, errors.New("Invalid workspace request")
	}
	if name == "observe" {
		if _, ok := a["references"]; ok {
			a["workspace"] = true
		}
		a["compact"] = true
		data, e := json.Marshal(a)
		return "sculpt_review", data, false, e
	}
	valid := false
	for _, c := range choices {
		if c == a["tool"] {
			valid = true
			break
		}
	}
	if !valid || a["part_id"] == nil || a["version"] == nil || a["batch_id"] == nil {
		return "", nil, false, errors.New("Invalid command or missing scene guards")
	}
	step := map[string]any{"tool": a["tool"], "expected_part_id": a["part_id"]}
	if v, ok := a["args"]; ok {
		step["args"] = v
	}
	data, e := json.Marshal(map[string]any{"batch_id": a["batch_id"], "expected_version": a["version"], "steps": []any{step}, "compact": true})
	return "sculpt_batch", data, a["brief"] == true && name != "inspect" && name != "validate" && name != "checkpoint" && name != "finish", e
}

// Keep errors and the durable journal intact. Only shorten a confirmed successful action.
func shortAcknowledgement(raw string) string {
	var a struct {
		Progress struct {
			Completed int
			Finished  bool
			Version   string
		}
		Results []struct {
			State struct {
				OK      bool
				Active  int64 `json:"active_id"`
				Version string
			}
		}
	}
	if json.Unmarshal([]byte(raw), &a) != nil || !a.Progress.Finished || a.Progress.Completed != 1 || len(a.Results) != 1 {
		return raw
	}
	state := a.Results[0].State
	if !state.OK || state.Version == "" || state.Version != a.Progress.Version || state.Active < 1 {
		return raw
	}
	out, _ := json.Marshal([]any{"ok", state.Active, state.Version})
	return string(out)
}
