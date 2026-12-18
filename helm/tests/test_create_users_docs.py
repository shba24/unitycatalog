import pathlib
import subprocess

ROOT = pathlib.Path(__file__).resolve().parents[2]
USER = "auth.users[0].email=a@example.com"


def render(auth_enabled):
    out = subprocess.run(
        ["helm", "template", "uc", str(ROOT / "helm"),
         "--set", f"auth.enabled={auth_enabled}", "--set", USER,
         "--set", "auth.users[0].role=admin"],
        capture_output=True, text=True)
    return out.stdout + out.stderr


def test_create_users_timeout_warning_names_auth_enabled():
    assert "create-users" not in render("false")
    for f in ["docs/server/helm.md", "helm/values.yaml", "helm/README.md"]:
        text = " ".join((ROOT / f).read_text().replace("#", " ").split())
        i = text.index("times out waiting for the create-users job")
        assert "auth.enabled" in text[max(0, i - 200):i] or "authentication is enabled" in text[max(0, i - 200):i], f
