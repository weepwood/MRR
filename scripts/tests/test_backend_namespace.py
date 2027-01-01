import json
import re
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path


ROOT = Path(__file__).resolve().parents[2]
BACKEND = ROOT / 'backend-repo'
RESOURCES = BACKEND / 'src/main/resources'
MANAGER = ROOT / 'deploy/windows-manager'


class BackendNamespaceTest(unittest.TestCase):
    def setUp(self):
        pom = ET.parse(BACKEND / 'pom.xml')
        self.base = pom.findtext('{*}groupId') + '.' + pom.findtext('{*}artifactId')

    def test_java_packages_match_maven_and_source_paths(self):
        for scope in ('main', 'test'):
            root = BACKEND / 'src' / scope / 'java'
            files = list(root.rglob('*.java'))
            self.assertTrue(files, scope)
            for path in files:
                package = '.'.join(path.parent.relative_to(root).parts)
                self.assertTrue(package == self.base or package.startswith(self.base + '.'), path)
                self.assertRegex(path.read_text(encoding='utf-8'),
                                 rf'(?m)^package\s+{re.escape(package)};', str(path))

    def test_mapper_namespaces_resolve_to_interfaces(self):
        mappers = list((RESOURCES / 'mapper').glob('*.xml'))
        self.assertTrue(mappers)
        for path in mappers:
            name = ET.parse(path).getroot().attrib['namespace']
            self.assertEqual(name, f'{self.base}.mapper.{path.stem}')
            source = BACKEND / 'src/main/java' / Path(*name.split('.')).with_suffix('.java')
            self.assertTrue(source.is_file(), source)

    def test_logging_keys_match_backend_and_windows_manager(self):
        logback = ET.parse(RESOURCES / 'logback-spring.xml')
        catalog = json.loads((MANAGER / 'catalog.json').read_text(encoding='utf-8'))
        for name in (self.base, self.base + '.mapper'):
            self.assertIsNotNone(logback.find(f".//logger[@name='{name}']"))
            key = 'logging.level.' + name
            self.assertIn(key, catalog)
            for path in (RESOURCES / 'application.properties',
                         ROOT / 'deploy/windows/templates/application-prod.template.properties'):
                self.assertRegex(path.read_text(encoding='utf-8'), rf'(?m)^{re.escape(key)}=', str(path))
            for path in (MANAGER / 'config.go', MANAGER / 'fields.go'):
                self.assertIn(f'"{key}"', path.read_text(encoding='utf-8'), str(path))
