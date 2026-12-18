import pathlib
import re
import subprocess

import pytest

ROOT = pathlib.Path(__file__).resolve().parents[2]
CHART = ROOT / "helm"
DOCS = [ROOT / "docs/server/helm.md", CHART / "values.yaml", CHART / "README.md"]


def render(*sets):
    args = ["helm", "template", "uc", str(CHART),
            "--set", "server.jwtKeypairSecret.create=false",
            "--set", "server.jwtKeypairSecret.name=ci-key"]
    for s in sets:
        args += ["--set", s]
    return subprocess.run(args, check=True, capture_output=True, text=True).stdout


def test_no_create_users_job_without_auth_enabled():
    out = render("auth.enabled=false", "auth.users[0].email=admin@example.com")
    assert "create-users" not in out


@pytest.mark.parametrize("doc", DOCS, ids=lambda p: p.name)
def test_users_without_auth_documented_timeout(doc):
    text = re.sub(r"[\s#]+", " ", doc.read_text())
    m = re.search(r"with `auth\.users`[^.]*?create-users job", text)
    assert m, "sentence not found"
    assert "auth.enabled" in m.group(0), m.group(0)
