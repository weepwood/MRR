package main

import (
	w "golang.org/x/sys/windows"
	"strconv"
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
		return portFree
	case w.WSAEADDRINUSE:
		return portBusy
	case w.WSAEACCES:
		return portDenied
	default:
		return portUnknown
	}
}
