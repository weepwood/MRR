package main

import (
	"context"
	"errors"
	"io"
	"net"
	"net/http"
	"net/netip"
	"net/url"
	"regexp"
	"strings"
	"time"
)

type ClientCheck struct {
	Address string    `json:"address"`
	Time    string    `json:"time"`
	Steps   []Finding `json:"steps"`
	Millis  int64     `json:"millis"`
	OK      bool      `json:"ok"`
}

var badEndpoint = errors.New("请输入医院内网完整首页地址，仅支持 HTTP 或 HTTPS、内网 IPv4 或院内域名和可选端口")
var hostLabel = regexp.MustCompile(`^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$`)

func clientURL(raw string) (*url.URL, error) {
	raw = strings.TrimSpace(raw)
	if len(raw) > 280 || strings.ContainsAny(raw, "?#%\\@") {
		return nil, badEndpoint
	}
	u, e := url.Parse(raw)
	if e != nil || u.User != nil || (u.Scheme != "http" && u.Scheme != "https") || u.Host == "" || u.Path != "" && u.Path != "/" || strings.HasSuffix(u.Host, ":") || u.Port() != "" && !validPort(u.Port()) {
		return nil, badEndpoint
	}
	u.Host = strings.ToLower(u.Host)
	u.Path = ""
	h := u.Hostname()
	if ip, e := netip.ParseAddr(h); e == nil {
		if !ip.Is4() || !ip.IsPrivate() {
			return nil, badEndpoint
		}
	} else {
		parts := strings.Split(h, ".")
		if len(h) > 253 || len(parts) < 2 || h == "localhost" || strings.HasSuffix(h, ".localhost") || strings.Trim(parts[len(parts)-1], "0123456789") == "" {
			return nil, badEndpoint
		}
		for _, part := range parts {
			if !hostLabel.MatchString(part) {
				return nil, badEndpoint
			}
		}
	}
	return u, nil
}

// Freeze the approved destination, including DNS resolution, for this installation.
// The URL host remains unchanged for Host and normal HTTPS certificate verification.
func destination(ctx context.Context, h string) (string, error) {
	ips, e := net.DefaultResolver.LookupNetIP(ctx, "ip4", h)
	if e != nil || len(ips) != 1 || !ips[0].Unmap().IsPrivate() {
		return "", badEndpoint
	}
	ip := ips[0].Unmap()
	local, e := net.InterfaceAddrs()
	if e != nil {
		return "", badEndpoint
	}
	for _, addr := range local {
		if a, ok := addr.(*net.IPNet); ok && a.IP.Equal(net.IP(ip.AsSlice())) {
			return "", badEndpoint
		}
	}
	return ip.String(), nil
}

type clientTarget struct{ address, ip string }

func (t clientTarget) approved(input string, age time.Duration) bool {
	u, err := clientURL(input)
	return err == nil && t.address == u.String() && t.ip != "" && age >= 0 && age <= 5*time.Minute
}

func resolveClient(raw string) (clientTarget, error) {
	u, e := clientURL(raw)
	if e != nil {
		return clientTarget{}, e
	}
	ctx, cancel := context.WithTimeout(context.Background(), 4*time.Second)
	defer cancel()
	ip, e := destination(ctx, u.Hostname())
	if e != nil {
		return clientTarget{}, errors.New("请在另一台院内电脑运行，使用可解析到单个非本机内网 IPv4 的地址")
	}
	return clientTarget{u.String(), ip}, nil
}
func clientTransport(ip string) *http.Transport {
	return &http.Transport{Proxy: nil, DisableKeepAlives: true, MaxResponseHeaderBytes: 32768,
		DialContext: func(ctx context.Context, network, address string) (net.Conn, error) {
			_, port, e := net.SplitHostPort(address)
			if e != nil || !validPort(port) {
				return nil, badEndpoint
			}
			return (&net.Dialer{Timeout: 3 * time.Second}).DialContext(ctx, "tcp4", net.JoinHostPort(ip, port))
		}}
}
func newCheck(address string) ClientCheck {
	r := ClientCheck{Address: address, Time: time.Now().Format(time.DateTime)}
	for i, name := range []string{"院内地址", "网页入口", "网关探针", "启动脚本"} {
		r.Steps = append(r.Steps, Finding{Code: []string{"ADDR", "PAGE", "GATE", "SCRIPT"}[i], Name: name, Level: "skip", Detail: "未检查"})
	}
	return r
}
func (r *ClientCheck) step(index int, ok bool, detail string) {
	row := &r.Steps[index]
	row.Level = "ok"
	if !ok {
		row.Level = "fail"
	}
	row.Detail = detail
}
func checkClient(t clientTarget) ClientCheck {
	current, e := resolveClient(t.address)
	if e != nil || current != t {
		r := newCheck(t.address)
		r.step(0, false, "地址不可用或解析结果已变化，核对后重新授权")
		return r
	}
	return probeClient(t.address, clientTransport(t.ip))
}
func probeClient(address string, transport http.RoundTripper) (r ClientCheck) {
	start := time.Now()
	defer func() { r.Millis = time.Since(start).Milliseconds() }()
	r = newCheck(address)
	r.step(0, true, "已核对院内目标")
	c := http.Client{Transport: transport, Timeout: 5 * time.Second, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}
	get := func(path string) (int, []byte) {
		res, e := c.Get(address + path)
		if e != nil {
			return 0, nil
		}
		defer res.Body.Close()
		if path == "/healthz.txt" {
			b, e := io.ReadAll(io.LimitReader(res.Body, 65))
			if e != nil || len(b) > 64 {
				return res.StatusCode, nil
			}
			return res.StatusCode, b
		}
		return res.StatusCode, webContent(res, path != "/")
	}
	code, home := get("/")
	script := pageModule(home)
	msg := "未识别 MRR 首页，请核对网址与网关"
	switch {
	case code == 0:
		msg = "连接未完成，请检查网络、端口或证书"
	case code == 503:
		msg = "维护中或服务暂不可用，请核对维护安排"
	case code >= 300 && code < 400:
		msg = "网址要求跳转，请填写最终首页地址"
	case script != "":
		msg = "已识别 MRR 首页"
	}
	r.step(1, script != "", msg)
	if code == 0 || code == 503 || code >= 300 && code < 400 {
		return r
	}
	status, b := get("/healthz.txt")
	gate := status == 200 && strings.TrimSpace(string(b)) == "ok"
	r.step(2, gate, map[bool]string{true: "入口探针正常", false: "探针异常，请检查网关与代理规则"}[gate])
	if script != "" {
		_, body := get(script)
		r.step(3, len(body) > 0, map[bool]string{true: "脚本类型与开头内容通过检查", false: "可能白屏，请核对静态资源"}[len(body) > 0])
		r.OK = gate && len(body) > 0
	}
	return r
}
