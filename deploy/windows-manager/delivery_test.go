package main

import (
	"encoding/json"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestManagedAcceptance(t *testing.T) {
	pc, q := installedFixture(t)
	l := bridge(q)
	for _, pair := range []values{{poolMax: "42", poolMin: "7", "@reason": "容量调整"}, {dbPass: "synthetic-test-secret"}} {
		f, e := l.Edit()
		if e != nil {
			t.Fatal(e)
		}
		if _, e = l.Run("save", q.root, "", f.Token, pair); e != nil {
			t.Fatal(e)
		}
	}
	v, _ := l.Status()
	if v.Pending == "" || v.Review.State != "restart" || len(v.Review.Keys) != 3 {
		t.Fatal("merged checklist", v.Review)
	}
	if _, e := l.AcceptConfig(q.root, v.Review.ID, v.Review.Keys); e == nil {
		t.Fatal("accepted before restart")
	}
	if _, e := l.Run("restart", q.root, "", "", nil); e != nil {
		t.Fatal(e)
	}
	l = bridge(q)
	v, _ = l.Status()
	if v.Review.State != "review" || v.Pending != "" || !strings.Contains(v.Denied["deploy"], "验收") {
		t.Fatal("upgrade gate", v.Review, v.Denied)
	}
	for _, bad := range [][]string{nil, {poolMax, poolMin}, {poolMax, poolMax, dbPass}, {poolMax, poolMin, "JWT_SECRET_KEY"}} {
		if _, e := l.AcceptConfig(q.root, v.Review.ID, bad); e == nil {
			t.Fatal("partial accepted")
		}
	}
	pc.mismatch = true
	if _, e := l.AcceptConfig(q.root, v.Review.ID, v.Review.Keys); e == nil {
		t.Fatal("version mismatch")
	}
	pc.mismatch = false
	if _, e := l.AcceptConfig(q.root, v.Review.ID, v.Review.Keys); e != nil {
		t.Fatal(e)
	}
	if _, e := l.AcceptConfig(q.root, v.Review.ID, v.Review.Keys); e == nil {
		t.Fatal("approval replay")
	}
	if reviewStatus(q.root).State != "accepted" {
		t.Fatal("missing approval")
	}
	history, e := l.History(q.root, "", "保存配置", "ok", 0)
	if e != nil || history.Count != 2 {
		t.Fatal(history, e)
	}
	for _, x := range history.Rows {
		b, _ := json.Marshal(x)
		if strings.Contains(string(b), "synthetic") || x.Backup == "" || x.Operator == "" {
			t.Fatal("history data")
		}
		d := Desktop{live: l}
		preview, e := d.OperationReport(q.root, x.ID)
		if e != nil || preview.Text == "" || strings.Contains(preview.Text, q.root) || strings.Contains(preview.Text, "spring.") || strings.Contains(preview.Text, "synthetic") {
			t.Fatal("report", e)
		}
	}
	pc.denied = true
	if _, e := l.History(q.root, "", "", "", 0); e == nil {
		t.Fatal("read without administrator")
	}
}
func TestHistoryFailureAndInterruption(t *testing.T) {
	pc, q := installedFixture(t)
	pc.calls = nil
	h, e := beginEvent(q.root, stop, "", nil)
	if e != nil {
		t.Fatal(e)
	}
	if e = h.step("排空与停服"); e != nil {
		t.Fatal(e)
	}
	page, e := bridge(q).History(q.root, "", "", "running", 0)
	if e != nil || page.Count != 1 || page.Rows[0].Phase != "排空与停服" {
		t.Fatal(e, page)
	}
	file := filepath.Join(h.dir, "op-"+h.ID+".json")
	if e = os.WriteFile(file, []byte("{\"task\":\"patient-record\"}"), 0600); e != nil {
		t.Fatal(e)
	}
	page, e = bridge(q).History(q.root, "", "", "", 0)
	if e != nil || page.Bad != 1 {
		t.Fatal("unsafe event")
	}
	if e = os.Rename(h.dir, h.dir+".test"); e != nil {
		t.Fatal(e)
	}
	mustWrite(t, h.dir, "obstruct")
	if _, e = bridge(q).Run("stop", q.root, "", "", nil); e == nil || len(pc.calls) > 0 {
		t.Fatal("unlogged operation")
	}
}

func TestReviewDriftAtConfirmationAndMissingRecord(t *testing.T) {
	_, q := installedFixture(t)
	l := bridge(q)
	form, e := l.Edit()
	if e != nil {
		t.Fatal(e)
	}
	if _, e = l.Run("save", q.root, "", form.Token, values{poolMax: "41", poolMin: "3"}); e != nil {
		t.Fatal(e)
	}
	if _, e = l.Run("restart", q.root, "", "", nil); e != nil {
		t.Fatal(e)
	}
	review := reviewStatus(q.root)
	original := l.job.confirm
	l.job.confirm = func(string) bool {
		f := filepath.Join(q.root, prodFile)
		s, err := os.ReadFile(f)
		if err != nil {
			t.Fatal(err)
		}
		if err = os.WriteFile(f, append(s, []byte("\n# independent change\n")...), 0600); err != nil {
			t.Fatal(err)
		}
		return true
	}
	if _, e = l.AcceptConfig(q.root, review.ID, review.Keys); e == nil || reviewStatus(q.root).State != "drift" {
		t.Fatal("accepted changed file")
	}
	l.job.confirm = original
	if e = os.Remove(filepath.Join(q.root, "secrets", reviewFile)); e != nil {
		t.Fatal(e)
	}
	if !reviewBlocked(q.root) {
		t.Fatal("lost record unlocked deployment")
	}
	if _, e = l.Run("restart", q.root, "", "", nil); e != nil {
		t.Fatal(e)
	}
	v := reviewStatus(q.root)
	if v.State != "review" || len(v.Keys) != 19 {
		t.Fatal("missing conservative review", v)
	}
}
func TestCredentialScopeAndRedactedHandover(t *testing.T) {
	db := pgTarget{"example", "5432", "test", "mrr_ops_read", filepath.Join(t.TempDir(), "secret")}
	const ok = "example:5432:test:mrr_ops_read:synthetic"
	for _, raw := range []string{"*:5432:test:mrr_ops_read:test\n" + ok, ok + "\n" + ok, "example:5432:other:mrr_ops_read:test", ok} {
		if e := os.WriteFile(db.passfile, []byte(raw), 0600); e != nil {
			t.Fatal(e)
		}
		if exactPass(db) != (raw == ok) {
			t.Fatal("unexpected credential match")
		}
	}
	d := Desktop{}
	if _, e := d.DemoOperationReport(stop, "核对现场", "failed", "invalid"); e == nil {
		t.Fatal("invalid timestamp")
	}
	const stamp = "2026-12-01 14:02:30"
	s, e := d.DemoOperationReport(stop, "核对现场", "failed", stamp)
	if e != nil || !strings.Contains(s.Text, stamp) {
		t.Fatal("wrong event time", e)
	}
	dest := filepath.Join(t.TempDir(), "report.txt")
	d.saveAs = func(string) (string, error) { return dest, nil }
	if ok, e := d.SaveReport(s.ID); !ok || e != nil {
		t.Fatal("export", e)
	}
	if data, e := os.ReadFile(dest); e != nil || string(data) != s.Text {
		t.Fatal("export differs from preview")
	}
}
func TestHistoryFiltersAndAdminRecheck(t *testing.T) {
	pc, q := installedFixture(t)
	l := bridge(q)
	for n := 0; n < 32; n++ {
		a, e := beginEvent(q.root, stop, "", nil)
		if e != nil {
			t.Fatal(e)
		}
		a.finish(&e)
		if e != nil {
			t.Fatal(e)
		}
	}
	first, e := l.History(q.root, "", stop, "ok", 0)
	if e != nil || first.Count != 32 || len(first.Rows) != 30 {
		t.Fatal("page one", e)
	}
	last, e := l.History(q.root, "", stop, "ok", 1)
	if e != nil || last.Count != 32 || len(last.Rows) != 2 {
		t.Fatal("page two", e)
	}
	if x, e := l.History(q.root, "2000-01-01", "", "", 0); e != nil || x.Count != 0 {
		t.Fatal("date filter")
	}
	if _, e = l.History(q.root, "", "unknown", "", 0); e == nil {
		t.Fatal("invalid action")
	}
	d := Desktop{live: l}
	x, e := d.OperationReport(q.root, last.Rows[0].ID)
	if e != nil {
		t.Fatal(e)
	}
	dest := filepath.Join(t.TempDir(), "report.txt")
	d.saveAs = func(string) (string, error) { pc.denied = true; return dest, nil }
	if ok, e := d.SaveReport(x.ID); ok || e == nil {
		t.Fatal("permission revoked while choosing destination")
	}
	if _, e = os.Stat(dest); !os.IsNotExist(e) {
		t.Fatal("unexpected file")
	}
}
