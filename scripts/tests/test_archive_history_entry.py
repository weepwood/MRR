from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[2]


class ArchiveHistoryEntryTest(unittest.TestCase):
    def test_retired_entry_stops_before_connection_and_docs_route_to_readonly_census(self):
        script = (ROOT / 'backend-repo/scripts/backfill-archive-links.ps1').read_text()
        self.assertNotIn('backfill_scan_archive_ids', script)
        self.assertNotIn('psql', script.lower())
        self.assertRegex(script, r"(?m)^throw .*scan-link-census\.sql")
        for file in ['backend.md', 'database.md', 'data-migration.md', 'data-import/mr-scan.md']:
            doc = (ROOT / 'vitepress-doc/internal' / file).read_text()
            self.assertNotIn('backfill-archive-links.ps1 -BatchSize', doc)
            self.assertIn('archive-link-coverage.sql', doc)
