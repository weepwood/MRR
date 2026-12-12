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

    def test_statistics_guide_uses_guarded_import_and_read_only_summary(self):
        guide = (ROOT / 'vitepress-doc/internal/data-import/mr-statistics.md').read_text()
        self.assertNotIn('import-mr-statistics.sql', guide)
        self.assertNotRegex(guide, r'(?im)^\s*(?:UPDATE|INSERT INTO)\s+app\.mr_statistics\b')
        self.assertIn('数据交换中心', guide)
        self.assertIn('archive-source-reconciliation.sql', guide)
        self.assertIn('summary=1', guide)
