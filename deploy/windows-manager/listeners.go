package main

import (
	"encoding/binary"
	"net/netip"
	"strconv"
)

// Parse the two Windows MIB_TCP{,6}ROW_OWNER_PID layouts. A mapped
// IPv4 endpoint belongs to the same namespace as an IPv4 socket.
func visitIPv4Listeners(table []byte, ipv6 bool, visit func(string, netip.Addr, uint32) bool) bool {
	size, address, width, port, pid := 24, 4, 4, 8, 20
	if ipv6 {
		size, address, width, port, pid = 56, 0, 16, 20, 52
	}
	if len(table) < 4 {
		return false
	}
	n := int(binary.LittleEndian.Uint32(table))
	if n < 0 || n > (len(table)-4)/size {
		return false
	}
	for row := 0; row < n; row++ {
		b := table[4+row*size:]
		number := strconv.Itoa(int(binary.BigEndian.Uint16(b[port:])))
		addr, valid := netip.AddrFromSlice(b[address : address+width])
		if !valid {
			return false
		}
		addr = addr.Unmap()
		if addr.Is4() && !visit(number, addr, binary.LittleEndian.Uint32(b[pid:])) {
			return false
		}
	}
	return true
}

// Reject any other IPv4 listener on a proposed port. Ownership verification
// after service startup also requires that no other IPv4 address shares it.
func listenerPortState(table []byte, ipv6 bool, port string) string {
	state := portFree
	if !visitIPv4Listeners(table, ipv6, func(number string, _ netip.Addr, _ uint32) bool {
		if number == port {
			state = portBusy
		}
		return true
	}) {
		return portUnknown
	}
	return state
}

// Only check ownership at the configured ports. No unrelated endpoints or process IDs leave the local check.
func matchListeners(table []byte, ipv6 bool, plan portPlan, owner func(int, uint32) bool, found *[3]bool) bool {
	return visitIPv4Listeners(table, ipv6, func(number string, addr netip.Addr, pid uint32) bool {
		for i, expected := range plan {
			if number != expected {
				continue
			}
			if i == 0 && addr != netip.IPv4Unspecified() || i != 0 && addr.As4() != [4]byte{127, 0, 0, 1} || !owner(i, pid) {
				return false
			}
			found[i] = true
		}
		return true
	})
}
