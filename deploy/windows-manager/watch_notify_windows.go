package main

import (
	w "golang.org/x/sys/windows"
	"time"
	"unsafe"
)

var terminalAPI = w.NewLazySystemDLL("wtsapi32.dll")
var queryInfo = terminalAPI.NewProc("WTSQuerySessionInformationW")
var sendDialog = terminalAPI.NewProc("WTSSendMessageW")

// WTSINFOEXW.Level / Data.WTSInfoExLevel1 prefix on Server 2022 x64.
// Session state and lock state are separate. Missing evidence is not consent.
type sessionPrefix struct{ Level, Padding, ID, State, Flags uint32 }

func unlocked(id uint32) bool {
	if id == 0 || unsafe.Sizeof(uintptr(0)) != 8 {
		return false
	}
	var record *sessionPrefix
	var size uint32
	ok, _, _ := queryInfo.Call(0, uintptr(id), 25, uintptr(unsafe.Pointer(&record)), uintptr(unsafe.Pointer(&size)))
	if ok == 0 || record == nil {
		return false
	}
	defer w.WTSFreeMemory(uintptr(unsafe.Pointer(record)))
	return size >= uint32(unsafe.Sizeof(*record)) && record.Level == 1 && record.ID == id && record.State == w.WTSActive && record.Flags == 1
}
func adminGroup(t w.Token) bool {
	groups, e := t.GetTokenGroups()
	if e != nil {
		return false
	}
	for _, g := range groups.AllGroups() {
		if g.Sid.IsWellKnown(w.WinBuiltinAdministratorsSid) && g.Attributes&w.SE_GROUP_ENABLED != 0 && g.Attributes&w.SE_GROUP_USE_FOR_DENY_ONLY == 0 {
			return true
		}
	}
	return false
}

// Inspect membership only. Never launch a process as the logged-on user.
func sessionAdmin(id uint32) string {
	if !unlocked(id) {
		return ""
	}
	var token w.Token
	if w.WTSQueryUserToken(id, &token) != nil {
		return ""
	}
	defer token.Close()
	u, e := token.GetTokenUser()
	if e != nil {
		return ""
	}
	if !adminGroup(token) {
		full, e := token.GetLinkedToken()
		if e != nil {
			return ""
		}
		defer full.Close()
		other, e := full.GetTokenUser()
		if e != nil || !other.User.Sid.Equals(u.User.Sid) || !adminGroup(full) {
			return ""
		}
	}
	return u.User.Sid.String()
}
func promptAdmin(id uint32) (string, bool) {
	sid := sessionAdmin(id)
	if sid == "" {
		return "", false
	}
	title, _ := w.UTF16FromString("MRR 本机提醒")
	body, _ := w.UTF16FromString("有运维提醒或接收测试。请打开本机 MRR 管理器，查看告警、本机物理备份、定时备份、异机备份或客户端检测。确认收到本次提醒吗？确认不会自动关闭故障。")
	var answer uint32
	ok, _, _ := sendDialog.Call(0, uintptr(id), uintptr(unsafe.Pointer(&title[0])), uintptr((len(title)-1)*2), uintptr(unsafe.Pointer(&body[0])), uintptr((len(body)-1)*2), 0x124, 35, uintptr(unsafe.Pointer(&answer)), 1)
	if ok == 0 || sessionAdmin(id) != sid {
		return "", false
	}
	return sid, answer == 6
}
func notifyDuty() (string, bool) {
	var list *w.WTS_SESSION_INFO
	var n uint32
	if w.WTSEnumerateSessions(0, 0, 1, &list, &n) != nil || list == nil {
		return "", false
	}
	defer w.WTSFreeMemory(uintptr(unsafe.Pointer(list)))
	type response struct {
		sid string
		ack bool
	}
	replies := make(chan response, n)
	active := 0
	for _, s := range unsafe.Slice(list, n) {
		if s.State != w.WTSActive || s.SessionID == 0 {
			continue
		}
		active++
		go func(id uint32) { sid, ok := promptAdmin(id); replies <- response{sid, ok} }(s.SessionID)
	}
	var shown string
	deadline := time.After(45 * time.Second)
	for i := 0; i < active; i++ {
		select {
		case result := <-replies:
			if result.ack {
				return result.sid, true
			}
			if result.sid != "" {
				shown = result.sid
			}
		case <-deadline:
			return shown, false
		}
	}
	return shown, false
}
