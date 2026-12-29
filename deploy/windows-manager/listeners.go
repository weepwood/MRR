package main

import (
	"encoding/binary"
	"net/netip"
	"strconv"
)

// Windows MIB_TCP{,6}ROW_OWNER_PID. Only inspect listeners at the configured
// ports. No unrelated endpoints or process IDs leave the local check.
func matchListeners(table []byte, ipv6 bool, plan portPlan, owner func(int, uint32) bool, found *[3]bool) bool {
	size, address, port, pid := 24, 4, 8, 20
	if ipv6 {
		size, address, port, pid = 56, 0, 20, 52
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
		for i, expected := range plan {
			if number != expected {
				continue
			}
			addr, valid := netip.AddrFromSlice(b[address : address+map[bool]int{false: 4, true: 16}[ipv6]])
			if !valid {
				return false
			}
			addr = addr.Unmap()
			if !addr.Is4() {
				continue
			}
			if i == 0 && addr != netip.IPv4Unspecified() || i != 0 && addr.As4() != [4]byte{127, 0, 0, 1} || !owner(i, binary.LittleEndian.Uint32(b[pid:])) {
				return false
			}
			found[i] = true
		}
	}
	return true
}
