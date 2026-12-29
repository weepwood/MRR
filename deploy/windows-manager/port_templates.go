package main

import (
	"errors"
	"fmt"
	"path/filepath"
	"strings"
)

const frontHealthKey = "app.status.frontend-health-url"

func (p portPlan) renderGateway(body string) (string, error) {
	return p.gatewayFrom(body, setupPorts)
}
func (p portPlan) gatewayFrom(body string, old portPlan) (string, error) {
	// Render only the two directives in a supported single-site template.
	lines := strings.Split(body, "\n")
	upstream, listenerCount, targets, group := false, 0, 0, 0
	for i, s := range lines {
		directive := strings.TrimSpace(strings.SplitN(s, "#", 2)[0])
		f := strings.Fields(directive)
		if len(f) == 0 {
			continue
		}
		switch {
		case f[0] == "upstream":
			if directive != "upstream mrr_backend {" {
				return "", errors.New("非标准网关上游")
			}
			group++
			upstream = true
		case upstream && directive == "}":
			upstream = false
		case upstream && f[0] == "server":
			if directive != "server 127.0.0.1:"+old[1]+";" {
				return "", errors.New("非标准业务转发")
			}
			targets++
			lines[i] = strings.Replace(s, directive, "server 127.0.0.1:"+p[1]+";", 1)
		case f[0] == "listen":
			if directive != "listen "+old[0]+" default_server;" {
				return "", errors.New("非标准入口监听")
			}
			listenerCount++
			lines[i] = strings.Replace(s, directive, "listen "+p[0]+" default_server;", 1)
		}
	}
	if listenerCount != 1 || targets != 1 || group != 1 || upstream {
		return "", errors.New("需要唯一入口和业务上游")
	}
	return strings.Join(lines, "\n"), nil
}

func (p portPlan) renderProduction(body string, updates values) (string, error) {
	return p.productionFrom(body, updates, setupPorts)
}
func (p portPlan) productionFrom(body string, updates values, old portPlan) (string, error) {
	cfg := parseProps(body)
	if cfg.status != "" || cfg.values["server.address"] != "127.0.0.1" || cfg.values["management.server.address"] != "127.0.0.1" ||
		cfg.values["server.port"] != old[1] || cfg.values["management.server.port"] != old[2] || cfg.values[frontHealthKey] != old.url()+"healthz.txt" {
		return "", errors.New("首装模板监听范围、端口或健康地址需核实")
	}
	updates["server.port"] = p[1]
	updates["management.server.port"] = p[2]
	updates[frontHealthKey] = p.url() + "healthz.txt"
	return rewrite(body, updates)
}

// Keep the original ZIP intact. Only adapt literal port references in the
// operational copies of known scripts. Do not execute any package script.
func (p portPlan) copyTool(src, dst string) error {
	name := filepath.Base(src)
	if p == setupPorts || !strings.HasSuffix(name, ".ps1") || name == "rotate-nginx-logs.ps1" {
		return copyNew(src, dst)
	}
	raw, err := readRegular(src, 1<<20)
	if err != nil {
		return err
	}
	raw, err = p.toolFrom(raw, name, setupPorts)
	if err != nil {
		return err
	}
	return writeNew(dst, raw)
}
func (p portPlan) toolFrom(raw, name string, from portPlan) (string, error) {
	var err error
	replace := func(old, next string) {
		if err != nil {
			return
		}
		if strings.Count(raw, old) != 1 {
			err = fmt.Errorf("%s 与标准首装脚本不符，无法同步端口", name)
			return
		}
		raw = strings.Replace(raw, old, next, 1)
	}
	if name == "mrrctl.ps1" || name == "mrr-manager.ps1" {
		replace("127.0.0.1:"+from[2]+"/actuator/health", "127.0.0.1:"+p[2]+"/actuator/health")
	}
	switch name {
	case "mrrctl.ps1":
		replace("127.0.0.1:"+from[2]+"/actuator/info", "127.0.0.1:"+p[2]+"/actuator/info")
		replace("in "+strings.Join(from[:], ",")+",5432)", "in "+strings.Join(p[:], ",")+",5432)")
	case "nginxctl.ps1":
		replace("-LocalPort "+from[0]+" -State Listen", "-LocalPort "+p[0]+" -State Listen")
	case "mrr-manager.ps1":
		replace("Start-Process '"+from.url()+"'", "Start-Process '"+p.url()+"'")
	default:
		return raw, nil
	}
	return raw, err
}
