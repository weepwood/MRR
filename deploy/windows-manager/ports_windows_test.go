package main

import (
	w "golang.org/x/sys/windows"
	"net"
	"os"
	"strconv"
	"testing"
)

func TestWindowsSetupPortBind(t *testing.T) {
	pc := windowsPC{}
	for _, host := range []string{"127.0.0.1", "0.0.0.0"} {
		l, e := net.Listen("tcp4", host+":0")
		if e != nil {
			t.Fatal(e)
		}
		port := strconv.Itoa(l.Addr().(*net.TCPAddr).Port)
		for _, public := range []bool{true, false} {
			state := pc.testPort(port, public)
			if state != portBusy && state != portDenied {
				l.Close()
				t.Fatal("conflict not verified", host, state)
			}
		}
		l.Close()
		if pc.testPort(port, true) != portFree || pc.testPort(port, false) != portFree {
			t.Fatal("expected released port")
		}
	}
}

func TestLocalListenerTable(t *testing.T) {
	listener, e := net.Listen("tcp4", "127.0.0.1:0")
	if e != nil {
		t.Fatal(e)
	}
	defer listener.Close()
	port := strconv.Itoa(listener.Addr().(*net.TCPAddr).Port)
	table, ok := listenerTable(w.AF_INET)
	var found [3]bool
	if !ok || !matchListeners(table, false, portPlan{"", port, ""}, func(i int, p uint32) bool { return i == 1 && p == uint32(os.Getpid()) }, &found) || !found[1] {
		t.Fatal("test process listener not identified")
	}
}
