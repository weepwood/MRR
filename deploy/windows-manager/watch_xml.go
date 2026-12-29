package main

import (
	"bytes"
	"encoding/binary"
	"encoding/xml"
	"fmt"
	"strings"
	"time"
	"unicode/utf16"
)

func dutyXML(file, mode string) []byte {
	var buf bytes.Buffer
	xml.EscapeText(&buf, []byte(file))
	delay := 15 * time.Second
	if mode == "--watch-remind" {
		delay += 30 * time.Second
	}
	body := fmt.Sprintf(`<?xml version="1.0" encoding="UTF-16"?>
<Task version="1.3" xmlns="http://schemas.microsoft.com/windows/2004/02/mit/task">
<RegistrationInfo><Description>MRR local watch %s</Description></RegistrationInfo>
<Triggers><TimeTrigger><Repetition><Interval>PT1M</Interval><StopAtDurationEnd>false</StopAtDurationEnd></Repetition><StartBoundary>%s</StartBoundary><Enabled>true</Enabled></TimeTrigger></Triggers>
<Principals><Principal id="MRR"><UserId>S-1-5-18</UserId><RunLevel>HighestAvailable</RunLevel></Principal></Principals>
<Settings><MultipleInstancesPolicy>IgnoreNew</MultipleInstancesPolicy><DisallowStartIfOnBatteries>false</DisallowStartIfOnBatteries><StopIfGoingOnBatteries>false</StopIfGoingOnBatteries><StartWhenAvailable>true</StartWhenAvailable><Enabled>true</Enabled><Hidden>false</Hidden><ExecutionTimeLimit>PT2M</ExecutionTimeLimit></Settings>
<Actions Context="MRR"><Exec><Command>%s</Command><Arguments>%s</Arguments></Exec></Actions></Task>`, mode, time.Now().Add(delay).Format("2006-01-02T15:04:05"), buf.String(), mode)
	out := bytes.NewBuffer([]byte{255, 254})
	_ = binary.Write(out, binary.LittleEndian, utf16.Encode([]rune(body)))
	return out.Bytes()
}
func ownsXML(b []byte, file, mode string) bool {
	if len(b) > 128<<10 {
		return false
	}
	if len(b) > 2 && (b[1] == 0 || b[0] == 255 && b[1] == 254) {
		if len(b)%2 != 0 {
			return false
		}
		codes := make([]uint16, len(b)/2)
		if binary.Read(bytes.NewReader(b), binary.LittleEndian, codes) != nil {
			return false
		}
		b = []byte(string(utf16.Decode(codes)))
	}
	i := bytes.Index(b, []byte("<Task "))
	if i < 0 {
		return false
	}
	var q struct {
		Desc    string `xml:"RegistrationInfo>Description"`
		Account string `xml:"Principals>Principal>UserId"`
		Actions struct {
			Exec []struct {
				XMLName xml.Name
				File    string `xml:"Command"`
				Args    string `xml:"Arguments"`
			} `xml:",any"`
		} `xml:"Actions"`
	}
	if xml.Unmarshal(b[i:], &q) != nil || len(q.Actions.Exec) != 1 {
		return false
	}
	return q.Actions.Exec[0].XMLName.Local == "Exec" && q.Desc == "MRR local watch "+mode && same(q.Actions.Exec[0].File, file) && q.Actions.Exec[0].Args == mode && (q.Account == "S-1-5-18" || strings.EqualFold(q.Account, "SYSTEM"))
}
