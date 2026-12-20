package mobilebridge

import "encoding/json"

// Status and batch always carry JSON. A review can also return a plain-text
// caption (older builds or historical frames), so do not promise a schema there.
func sculptOutput(name string) any {
	switch name {
	case "sculpt_status":
		return json.RawMessage(`{"type":"object","required":["active_id"],"properties":{"active_id":{"type":"integer"},"review":{"type":"object"},"background":{"type":"boolean"},"part_count":{"type":"integer"}}}`)
	case "sculpt_batch":
		return json.RawMessage(`{"type":"object","required":["progress","results"],"properties":{"progress":{"type":"object"},"results":{"type":"array","items":{"type":"object"}}}}`)
	}
	return nil
}

func sculptResult(name, message string) (any, bool) {
	if sculptOutput(name) == nil && name != "sculpt_review" {
		return nil, true
	}
	var result map[string]any
	if json.Unmarshal([]byte(message), &result) != nil || result == nil {
		return nil, name == "sculpt_review"
	}
	switch name {
	case "sculpt_status":
		id, ok := result["active_id"].(float64)
		if !ok || id < 1 || id > 4294967295 || float64(uint32(id)) != id {
			return nil, false
		}
	case "sculpt_batch":
		_, ok := result["progress"].(map[string]any)
		rows, valid := result["results"].([]any)
		if !ok || !valid || len(rows) == 0 {
			return nil, false
		}
		for _, row := range rows {
			if _, ok := row.(map[string]any); !ok {
				return nil, false
			}
		}
	}
	return result, true
}
