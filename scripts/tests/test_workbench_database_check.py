"""Keep the application and standalone kit on the same aggregate query."""
import unittest
from pathlib import Path


class WorkbenchDatabaseCheckTest(unittest.TestCase):
    def test_same_summary_and_shared_guard_definitions(self):
        root = Path(__file__).resolve().parents[2]
        kit = root / "mrr-db/diagnostics/governance"
        app = root / "backend-repo/src/main/resources/governance"
        report = (kit / "02-summary.sql").read_text(encoding="utf-8")
        select = report[report.index("WITH sources"):report.index(";\nCOMMIT")].strip()
        self.assertEqual(select, (app / "summary.sql").read_text(encoding="utf-8").strip())

        # App uses its pooled role in an explicitly read-only transaction.
        # Tables, resolver functions and FK/trigger definitions must still match.
        single = (kit / "01-readiness.sql").read_text(encoding="utf-8")
        runtime = (app / "readiness.sql").read_text(encoding="utf-8")
        for begin, end in (("WITH required", "), checks"), ("SELECT 'shelf_ledger'", "), safeguards"),
                           ("SELECT 'fk.'", "ORDER BY 2 DESC,1")):
            self.assertEqual(single[single.index(begin):single.index(end)],
                             runtime[runtime.index(begin):runtime.index(end)])
