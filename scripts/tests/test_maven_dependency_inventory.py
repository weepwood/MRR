import unittest

from scripts.maven_dependency_inventory import inventory, verify


class MavenDependencyInventoryTest(unittest.TestCase):
    def setUp(self):
        leaf = {'groupId': 'example', 'artifactId': 'leaf', 'version': '2.0', 'scope': 'test'}
        parent = {'groupId': 'example', 'artifactId': 'parent', 'version': '1.0', 'children': [leaf]}
        self.tree = {'children': [parent, leaf]}
        self.bom = inventory(self.tree)
        self.report = {'results': [{'packages': [
            {'package': {'ecosystem': 'Maven', 'purl': c['purl']}}
            for c in self.bom['components']
        ]}]}

    def test_transitive_and_test_dependencies_are_included_once(self):
        self.assertEqual(2, verify(self.bom, self.report))

    def test_missing_scan_results_fail_closed(self):
        self.report['results'][0]['packages'].pop()
        with self.assertRaisesRegex(ValueError, 'Incomplete scan'):
            verify(self.bom, self.report)

    def test_any_maven_advisory_blocks(self):
        self.report['results'][0]['packages'][0]['vulnerabilities'] = [{'id': 'SYNTHETIC-1'}]
        with self.assertRaisesRegex(ValueError, 'SYNTHETIC-1'):
            verify(self.bom, self.report)

    def test_empty_or_unresolved_tree_rejected(self):
        for tree in ({}, {'children': [{'groupId': 'g', 'artifactId': 'a', 'version': '${revision}'}]}):
            with self.assertRaises(ValueError):
                inventory(tree)
