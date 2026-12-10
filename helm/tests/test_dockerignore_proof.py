import os, pathlib, subprocess, tempfile, unittest

ROOT = pathlib.Path(__file__).resolve().parents[2]


class DockerIgnoreProofTest(unittest.TestCase):
    def test_configured_old_der_key_is_kept(self):
        with tempfile.TemporaryDirectory() as d:
            d = pathlib.Path(d)
            (d / "etc/conf").mkdir(parents=True)
            (d / ".dockerignore").write_text((ROOT / ".dockerignore").read_text())
            for n in ["private_key.der.old.der", "public_key.der.2025.der"]:
                (d / "etc/conf" / n).write_text("x")
            (d / "Dockerfile").write_text(
                "FROM busybox\nCOPY etc /etc2\n"
                "RUN test -e /etc2/conf/private_key.der.old.der "
                "&& test -e /etc2/conf/public_key.der.2025.der\n")
            r = subprocess.run(["docker", "build", "--no-cache", "-q", str(d)],
                               capture_output=True, text=True)
            self.assertEqual(r.returncode, 0, r.stderr[-400:])


if __name__ == "__main__":
    unittest.main()
