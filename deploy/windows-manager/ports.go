package main

import (
	"errors"
	"fmt"
	"slices"
)

// Install-only metadata. These keys never enter the installed-instance editor.
type portPlan [3]string

var setupPorts = portPlan{"80", "18045", "18046"}
var portKeys = [3]string{"@webPort", "@appPort", "@managementPort"}
var portNames = [3]string{"浏览器访问端口", "业务端口", "管理端口"}

func installPorts(v values) (portPlan, error) {
	var p portPlan
	n := 0
	for i, k := range portKeys {
		if s, ok := v[k]; ok {
			n++
			p[i] = s
		}
	}
	if n == 0 {
		return setupPorts, nil
	}
	if n != len(p) {
		return p, errors.New("请完整填写三个首装端口")
	}
	for i, s := range p {
		if !validPort(s) {
			return p, fmt.Errorf("%s需要填写 1 到 65535 的整数，不加前导零", portNames[i])
		}
		if slices.Contains(p[:i], s) {
			return p, errors.New("三个首装端口不能重复")
		}
	}
	return p, nil
}
func (p portPlan) url() string {
	if p[0] == "80" {
		return "http://127.0.0.1/"
	}
	return "http://127.0.0.1:" + p[0] + "/"
}
func (p portPlan) summary() string {
	return fmt.Sprintf("\n浏览器访问    %s\n仅本机使用    业务 %s，管理 %s\n本机测试地址    %s", p[0], p[1], p[2], p.url())
}

type PortFinding struct {
	Port       string `json:"port"`
	State      string `json:"state"`
	Suggestion string `json:"suggestion"`
}

const portFree = "可用"
const portBusy = "已占用"
const portDenied = "被占用或受系统限制"
const portUnknown = "无法核实"

var errInstallPort = errors.New("请调整该端口并重新检查，尚未安装")

func (p portPlan) requireFree(pc machine) error {
	for i, port := range p {
		if state := pc.testPort(port, i == 0); state != portFree {
			return fmt.Errorf("%s %s %s。%w", portNames[i], port, state, errInstallPort)
		}
	}
	return nil
}

// Use a short, predictable list. Do not scan ranges or reserve a listener.
func (p portPlan) check(pc machine) []PortFinding {
	return p.checkAgainst(pc, portPlan{})
}
func (p portPlan) checkAgainst(pc machine, current portPlan) []PortFinding {
	result := make([]PortFinding, len(p))
	used := slices.Clone(p[:])
	choices := [3][]string{{"8080", "8081", "8088", "18080"}, {"18047", "18049", "28045"}, {"18048", "18050", "28046"}}
	for i, port := range p {
		if port == current[i] {
			result[i] = PortFinding{Port: port, State: "保持不变"}
			continue
		}
		state := pc.testPort(port, i == 0)
		result[i] = PortFinding{Port: port, State: state}
		if state != portBusy && state != portDenied {
			continue
		}
		for _, candidate := range choices[i] {
			if !slices.Contains(current[:], candidate) && !slices.Contains(used, candidate) && pc.testPort(candidate, i == 0) == portFree {
				result[i].Suggestion = candidate
				used = append(used, candidate)
				break
			}
		}
	}
	return result
}

func (l *Live) CheckInstallPorts(root string, input map[string]string) ([]PortFinding, error) {
	if !l.busy.TryLock() {
		return nil, errBusy
	}
	defer l.busy.Unlock()
	t := l.job
	if !t.pc.admin() || !same(t.root, root) || !noServices(t.pc) {
		return nil, errors.New("仅允许管理员为未安装 MRR 的本机检查首装端口，请核实安装目录")
	}
	if len(input) != len(portKeys) {
		return nil, errors.New("请只提供三个首装端口")
	}
	for _, k := range portKeys {
		if _, ok := input[k]; !ok {
			return nil, errors.New("首装端口不完整")
		}
	}
	p, err := installPorts(input)
	if err != nil {
		return nil, err
	}
	return p.check(t.pc), nil
}
