package main

// No service probes or database calls in Mac rehearsal mode.
func simulateScan(r *Scan, in ScanRequest) {
	r.Fresh = !in.Installed
	r.permission(in.Scenario != "readonly")
	if r.Fresh {
		f := localFacts{path: true, volume: true, java: in.Java != "", available: true, task: "clear", idle: [3]bool{true, true, true}}
		f.ports, _ = installPorts(in.Ports)
		for i, v := range f.ports {
			f.idle[i] = v != "5432" && v != "8005" && !((in.Scenario == "conflict" || in.Scenario == "ports") && v == "80")
		}
		if in.Scenario == "conflict" {
			f.java = false

			f.task = "conflict"
		}
		var c candidate
		var db Finding
		if in.Package {
			c.Hash = "demo"
			c.Size = 640 << 20
		}
		if in.DBChecked {
			db = databaseFinding(nil)
		}
		r.installChecks(f, 148<<30, c, true, db)
		if in.Package {
			for i := range r.Items {
				if r.Items[i].Code == "PKG-01" {
					r.Items[i].Detail = "已选择演练用包，不代表真实文件检查结果"
				}
			}
		}
		return
	}
	s := snapshot{root: "demo", back: service{root: "demo", state: running}, gate: service{root: "demo", state: running}, health: "UP", identity: "一致", entry: "首页及探针可达", disk: 148 << 30}
	s.current.Version = "demo"
	s.config.maintenance = "关闭"
	if !in.Running {
		s.back.state = stopped
		s.gate.state = stopped
	}
	if in.Paused {
		s.config.maintenance = "开启"
		s.entry = "维护响应 503"
	}
	if in.Scenario == "upgradeFail" && in.Paused {
		s.health = "未就绪"
		s.identity = "未核实"
	}
	if in.Scenario == "fault" {
		s.identity = "不一致"
		s.entry = "探针未通过"
		s.health = "未就绪"
	}
	r.runtimeChecks(s)
	if !in.Running || in.Paused || in.Scenario == "fault" || in.Scenario == "interrupted" || in.Scenario == "single" {
		r.add("WEB-01", "网页启动资源", "skip", "演练服务未就绪或正在维护", "", "")
	} else if in.Scenario == "blank" {
		r.add("WEB-01", "网页启动资源", "fail", "首页可达，启动脚本加载异常", "可能出现白屏。核对静态资源路径、响应类型和最近部署记录，暂缓交付。", "logs")
	} else {
		r.add("WEB-01", "网页启动资源", "ok", "模拟首页及启动脚本检查通过", "", "")
	}
}
