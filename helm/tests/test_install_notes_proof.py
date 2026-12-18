"""Does the install-notes CI step notice a weaker create-users gate in NOTES.txt?"""
import os, re, shutil, subprocess, stat, textwrap
from pathlib import Path

ROOT = Path(subprocess.check_output(["git", "rev-parse", "--show-toplevel"], text=True).strip())
WORKFLOW = ROOT / ".github/workflows/helm-chart-tests.yml"

SHIM = r'''#!/usr/bin/env python3
import subprocess, sys, re
real, chart = sys.argv[1], sys.argv[2]
args = sys.argv[3:]
assert args[:4] == ["install", "uc", "helm", "--dry-run=client"], args
out = subprocess.run([real, "template", "uc", "helm"] + args[4:], capture_output=True, text=True)
if out.returncode: sys.stderr.write(out.stderr); sys.exit(1)
m = re.search(r"#NOTES-BEGIN\n(.*?)#NOTES-END", out.stdout, re.S)
print("NOTES:"); print(m.group(1).replace("\n#", "\n").lstrip("#"))
'''

def ci_script():
    text = WORKFLOW.read_text()
    i = text.index("- name: Check the install notes")
    j = text.index("run: |\n", i) + len("run: |\n")
    k = text.index("\n      - name:", j)
    return textwrap.dedent(text[j:k])

def run_ci(tmp, gate):
    chart = tmp / "helm"
    shutil.copytree(ROOT / "helm", chart, ignore=shutil.ignore_patterns("tests"))
    notes = chart / "templates/NOTES.txt"
    if gate:
        t = notes.read_text()
        assert "and .Values.auth.enabled .Values.auth.users" in t
        notes.write_text(t.replace("and .Values.auth.enabled .Values.auth.users", gate))
    # .Files cannot read templates/, so define the NOTES text as a helper and print it as a YAML comment block.
    (chart / "templates/_zz.tpl").write_text('{{- define "zz.notes" -}}' + notes.read_text() + '{{- end -}}')
    (chart / "templates/zz-notes.yaml").write_text(
        '# x\n#NOTES-BEGIN\n#{{ include "zz.notes" . | replace "\\n" "\\n#" }}\n#NOTES-END\n')
    bin_ = tmp / "bin"; bin_.mkdir()
    real = shutil.which("helm")
    shim = bin_ / "helm"
    shim.write_text(SHIM.replace("real, chart = sys.argv[1], sys.argv[2]", "real, chart = %r, 'helm'" % real).replace("args = sys.argv[3:]", "args = sys.argv[1:]"))
    shim.chmod(0o755)
    env = dict(os.environ, PATH=f"{bin_}:{os.environ['PATH']}")
    return subprocess.run(["bash", "-c", "set -e\n" + ci_script()], cwd=tmp, env=env, capture_output=True, text=True)

def test_ci_step_passes_on_head(tmp_path):
    r = run_ci(tmp_path, None)
    assert r.returncode == 0, r.stderr

def test_existing_ci_rejects_users_only_gate(tmp_path):
    r = run_ci(tmp_path, ".Values.auth.users")
    assert r.returncode != 0, "CI step still passes with the gate reduced to .Values.auth.users"
