package main

import (
	"fmt"
	"strconv"
	"strings"
)

type DBHealth struct {
	Port      string `json:"port"`
	Listener  bool   `json:"listener"`
	Connected bool   `json:"connected"`
	Version   string `json:"version"`
	Sessions  int    `json:"sessions"`
	Max       int    `json:"max"`
	Waiting   int    `json:"waiting"`
	Long      int    `json:"long"`
	Free      uint64 `json:"free"`
	Capacity  uint64 `json:"capacity"`
	Problem   string `json:"problem"`
}

const healthSQL = `BEGIN READ ONLY;
SELECT (pg_control_system()).system_identifier,oid,current_setting('server_version_num'),
 (SELECT count(*) FROM pg_stat_activity WHERE backend_type='client backend'), current_setting('max_connections'),
 (SELECT count(*) FROM pg_stat_activity WHERE datname=current_database() AND wait_event_type='Lock'),
 (SELECT count(*) FROM pg_stat_activity WHERE datname=current_database() AND xact_start<now()-interval '5 minutes')
 FROM pg_database WHERE datname=current_database() AND NOT pg_is_in_recovery()
 AND inet_server_addr()='127.0.0.1' AND current_user='mrr_local_replica'
 AND to_regclass('app.mr_patient') IS NOT NULL AND to_regclass('app.flyway_schema_history') IS NOT NULL;
COMMIT;`

func healthMatches(text string, b localBinding, h *DBHealth) bool {
	a := strings.Split(text, "|")
	if len(a) != 7 || a[0] != b.System || a[1] != b.OID {
		return false
	}
	n := make([]int, 5)
	for i, s := range a[2:] {
		v, e := strconv.Atoi(s)
		if e != nil || v < 0 {
			return false
		}
		n[i] = v
	}
	if n[0]/10000 != 16 || n[2] == 0 {
		return false
	}
	h.Version = fmt.Sprintf("16.%d", n[0]%10000)
	h.Sessions = n[1]
	h.Max = n[2]
	h.Waiting = n[3]
	h.Long = n[4]
	return true
}
