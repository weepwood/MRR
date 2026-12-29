package main

import (
	w "golang.org/x/sys/windows"
	"strconv"
	"unsafe"
)

// Bind, never listen. Match the shipped Nginx IPv4 wildcard and Spring loopback.
// Winsock SO_EXCLUSIVEADDRUSE is defined as ~SO_REUSEADDR in Winsock2.h.
func (windowsPC) testPort(port string, public bool) string {
	if !validPort(port) {
		return portUnknown
	}
	n, _ := strconv.Atoi(port)
	var data w.WSAData
	if w.WSAStartup(0x0202, &data) != nil {
		return portUnknown
	}
	defer w.WSACleanup()
	fd, e := w.Socket(w.AF_INET, w.SOCK_STREAM, w.IPPROTO_TCP)
	if e != nil {
		return portUnknown
	}
	defer w.Closesocket(fd)
	if w.SetsockoptInt(fd, w.SOL_SOCKET, ^int(w.SO_REUSEADDR), 1) != nil {
		return portUnknown
	}
	addr := w.SockaddrInet4{Port: n}
	if !public {
		addr.Addr = [4]byte{127, 0, 0, 1}
	}
	switch w.Bind(fd, &addr) {
	case nil:
		// Winsock may accept a specific bind over a wildcard listener
		// owned by the same account. Check while still holding our bind.
		for _, family := range []int{w.AF_INET, w.AF_INET6} {
			table, ok := listenerTable(family)
			if !ok {
				return portUnknown
			}
			if state := listenerPortState(table, family == w.AF_INET6, port); state != portFree {
				return state
			}
		}
		return portFree
	case w.WSAEADDRINUSE:
		return portBusy
	case w.WSAEACCES:
		return portDenied
	default:
		return portUnknown
	}
}

// Microsoft GetExtendedTcpTable, TCP_TABLE_OWNER_PID_LISTENER = 3.
// Hold the service process trees throughout both reads to limit PID reuse.
var listenersAPI = w.NewLazySystemDLL("iphlpapi.dll").NewProc("GetExtendedTcpTable")

func listenerTable(family int) ([]byte, bool) {
	if listenersAPI.Find() != nil {
		return nil, false
	}
	var n uint32 = 16384
	for tries := 0; tries < 4 && n > 0 && n <= 8<<20; tries++ {
		buf := make([]byte, n)
		code, _, _ := listenersAPI.Call(uintptr(unsafe.Pointer(&buf[0])), uintptr(unsafe.Pointer(&n)), 0, uintptr(family), 3, 0)
		if code == 0 {
			return buf, true
		}
		if code != uintptr(w.ERROR_INSUFFICIENT_BUFFER) {
			return nil, false
		}
	}
	return nil, false
}
func (pc windowsPC) portsOwned(s snapshot) bool {
	if !s.belongs() || !s.running() || s.gate.pid == s.back.pid {
		return false
	}
	trees := [2]map[uint32]w.Handle{}
	for i, svc := range []service{s.gate, s.back} {
		handles, e := processTree(svc.pid, w.PROCESS_QUERY_LIMITED_INFORMATION)
		if e != nil {
			return false
		}
		defer closeAll(handles)
		trees[i] = map[uint32]w.Handle{}
		for _, h := range handles {
			pid, e := w.GetProcessId(h)
			if e != nil {
				return false
			}
			trees[i][pid] = h
		}
	}
	owner := func(idx int, pid uint32) bool {
		h, ok := trees[min(idx, 1)][pid]
		if !ok {
			return false
		}
		n, e := w.WaitForSingleObject(h, 0)
		return e == nil && n == uint32(w.WAIT_TIMEOUT)
	}
	var found [3]bool
	for _, family := range []int{w.AF_INET, w.AF_INET6} {
		b, ok := listenerTable(family)
		if !ok || !matchListeners(b, family == w.AF_INET6, planOf(s.config), owner, &found) {
			return false
		}
	}
	return found == [3]bool{true, true, true} && pc.service(backend) == s.back && pc.service(gateway) == s.gate
}
