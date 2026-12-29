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
	delay := 15 * time.Second
	if mode == "--watch-remind" {
		delay += 30 * time.Second
	}
	return plannedXML(file, mode, time.Now().Add(delay), false, "PT1M", "PT2M")
}
func plannedXML(file, mode string, when time.Time, daily bool, interval, limit string) []byte {
	return scheduledXML(file, mode, when, daily, interval, limit, 0)
}
func scheduledXML(file, mode string, when time.Time, daily bool, interval, limit string, weekday int) []byte {
	var buf bytes.Buffer
	xml.EscapeText(&buf, []byte(file))
	stamp := when.Format("2006-01-02T15:04:05")
	trigger := fmt.Sprintf("<TimeTrigger><Repetition><Interval>%s</Interval><StopAtDurationEnd>false</StopAtDurationEnd></Repetition><StartBoundary>%s</StartBoundary><Enabled>true</Enabled></TimeTrigger>", interval, stamp)
	if daily && weekday != 0 {
		if weekday < 1 || weekday > 7 {
			return nil
		}
		day := time.Weekday(weekday % 7).String()
		trigger = fmt.Sprintf("<CalendarTrigger><StartBoundary>%s</StartBoundary><Enabled>true</Enabled><ScheduleByWeek><WeeksInterval>1</WeeksInterval><DaysOfWeek><%s/></DaysOfWeek></ScheduleByWeek></CalendarTrigger>", stamp, day)
	} else if daily {
		trigger = fmt.Sprintf("<CalendarTrigger><StartBoundary>%s</StartBoundary><Enabled>true</Enabled><ScheduleByDay><DaysInterval>1</DaysInterval></ScheduleByDay></CalendarTrigger>", stamp)
	}
	body := fmt.Sprintf(`<?xml version="1.0" encoding="UTF-16"?>
<Task version="1.3" xmlns="http://schemas.microsoft.com/windows/2004/02/mit/task">
<RegistrationInfo><Description>MRR local watch %s</Description></RegistrationInfo>
<Triggers>%s</Triggers>
<Principals><Principal id="MRR"><UserId>S-1-5-18</UserId><RunLevel>HighestAvailable</RunLevel></Principal></Principals>
<Settings><MultipleInstancesPolicy>IgnoreNew</MultipleInstancesPolicy><DisallowStartIfOnBatteries>false</DisallowStartIfOnBatteries><StopIfGoingOnBatteries>false</StopIfGoingOnBatteries><StartWhenAvailable>true</StartWhenAvailable><Enabled>true</Enabled><Hidden>false</Hidden><ExecutionTimeLimit>%s</ExecutionTimeLimit></Settings>
<Actions Context="MRR"><Exec><Command>%s</Command><Arguments>%s</Arguments></Exec></Actions></Task>`, mode, trigger, limit, buf.String(), mode)
	out := bytes.NewBuffer([]byte{255, 254})
	_ = binary.Write(out, binary.LittleEndian, utf16.Encode([]rune(body)))
	return out.Bytes()
}
func ownsXML(b []byte, file, mode string) bool         { return matchesTask(b, file, mode, false) }
func ownedAndEnabled(b []byte, file, mode string) bool { return matchesTask(b, file, mode, true) }
func matchesTask(b []byte, file, mode string, active bool) bool {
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
		Disabled string `xml:"Settings>Enabled"`
		Hidden   string `xml:"Settings>Hidden"`
		Triggers struct {
			Items []struct {
				Enabled string `xml:"Enabled"`
				XMLName xml.Name
			} `xml:",any"`
		} `xml:"Triggers"`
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
	if active && (q.Disabled == "false" || q.Hidden == "true" || len(q.Triggers.Items) != 1 || q.Triggers.Items[0].Enabled == "false") {
		return false
	}
	return q.Actions.Exec[0].XMLName.Local == "Exec" && q.Desc == "MRR local watch "+mode && same(q.Actions.Exec[0].File, file) && q.Actions.Exec[0].Args == mode && (q.Account == "S-1-5-18" || strings.EqualFold(q.Account, "SYSTEM"))
}
