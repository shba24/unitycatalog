import fnmatch
import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]


class DockerignoreFixturesTest(unittest.TestCase):
    def test_every_etc_conf_ignore_rule_has_a_fixture(self):
        workflow = (ROOT / ".github/workflows/helm-chart-tests.yml").read_text()
        loop = re.search(r"for generated in ([^;]+); do\n\s+echo local >", workflow)
        fixtures = loop.group(1).split()
        rules = [
            line[len("etc/conf/"):]
            for line in (ROOT / ".dockerignore").read_text().splitlines()
            if line.startswith("etc/conf/")
        ]
        unexercised = [r for r in rules if not any(fnmatch.fnmatch(f, r) for f in fixtures)]
        self.assertEqual([], unexercised)


if __name__ == "__main__":
    unittest.main()
