package main

import (
	_ "embed"
	"encoding/json"
	"errors"
	"slices"
	"strings"
)

//go:embed catalog.json
var catalogBytes []byte

type Help struct {
	Name  string `json:"name"`
	Use   string `json:"use"`
	When  string `json:"when"`
	Rule  string `json:"rule"`
	Check string `json:"check"`
	Risk  string `json:"risk"`
}

var catalog = func() map[string]Help {
	var c map[string]Help
	if json.Unmarshal(catalogBytes, &c) != nil || len(c) != len(settings) {
		panic("配置说明缺失")
	}
	for _, s := range settings {
		h := c[s.key]
		if h.Name == "" || h.Check == "" || h.Rule == "" || h.Use == "" || h.When == "" || !slices.Contains([]string{"一般", "中", "高"}, h.Risk) {
			panic("配置说明不完整")
		}
	}
	return c
}()

func sources(root string) map[string]string {
	m := map[string]string{}
	p, e := readPair(root)
	if e != nil {
		return m
	}
	a, b := parseProps(p.prod), parseProps(p.secret)
	for _, f := range settings {
		_, u := a.values[f.key]
		_, v := b.values[f.key]
		switch {
		case a.status != "" || b.status != "":
			m[f.key] = "解析待核实"
		case u && v || u && f.private || v && !f.private:
			m[f.key] = "来源冲突"
		case u:
			m[f.key] = "主配置"
		case v:
			m[f.key] = "受限配置"
		default:
			m[f.key] = "文件未定义"
		}
	}
	return m
}
func keysOf(e edits) []string {
	var keys []string
	for _, f := range formFields {
		if f.key != javaKey && (e.prod[f.key] != "" || e.secret[f.key] != "") {
			keys = append(keys, f.key)
		}
	}
	return keys
}
func editableKeys() []string {
	out := []string{}
	for _, f := range formFields {
		if f.key != javaKey {
			out = append(out, f.key)
		}
	}
	return out
}
func validKeys(keys []string) bool {
	if len(keys) > len(formFields)-1 {
		return false
	}
	known := editableKeys()
	for n, k := range keys {
		if !slices.Contains(known, k) || slices.Contains(keys[:n], k) {
			return false
		}
	}
	return true
}
func namesOf(keys []string) string {
	var n []string
	for _, k := range keys {
		n = append(n, catalog[k].Name)
	}
	return strings.Join(n, "、")
}

var changeReasons = []string{"计划维护", "故障处理", "容量调整", "凭据轮换", "恢复配置"}

// Confirmation is independent of the Vue form. Metadata is removed before
// validating the editable allowlist and is never written to properties.
func changeReason(in values) (string, error) {
	reason := or(in["@reason"], "计划维护")
	delete(in, "@reason")
	if !slices.Contains(changeReasons, reason) {
		return "", errors.New("请选择预设的变更原因")
	}
	return reason, nil
}
