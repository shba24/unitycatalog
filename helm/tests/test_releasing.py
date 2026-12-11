import os, re, subprocess, tempfile, unittest

DOC = os.path.join(os.path.dirname(__file__), "..", "RELEASING.md")


def publish_block():
    """The fenced sh block of RELEASING.md that publishes the images."""
    blocks = re.findall(r"```sh\n(.*?)```", open(DOC).read(), re.S)
    return next(b for b in blocks if "for image in" in b).replace("<run-id>", "1")


TAG_COMMIT = "abc123"


class ReleaseInstructionsTest(unittest.TestCase):
    def run_publish(self, tmp, download_ok, corrupt, leftover=False, conclusion="success", stale=None):
        """Runs the runbook block with `gh` and `skopeo` stubbed; returns (output, pushes)."""
        bindir, work, fixture = (os.path.join(tmp, d) for d in ("bin", "w", "fixture"))
        os.makedirs(bindir)
        os.makedirs(work)
        log = os.path.join(tmp, "pushed")
        stubs = {
            "skopeo": 'echo "$@" >> "%s"\n' % log,
            "gh": 'if [ "$2" = view ]; then echo %s; exit 0; fi\n' % conclusion
            + ('cp -r "%s/." "$7"\n' % fixture if download_ok else "exit 1\n"),
            "git": "echo %s\n" % TAG_COMMIT,
        }
        for name, body in stubs.items():
            path = os.path.join(bindir, name)
            with open(path, "w") as f:
                f.write("#!/bin/sh\n" + body)
            os.chmod(path, 0o755)
        for image in ("unitycatalog", "unitycatalog-ui"):
            d = os.path.join(fixture, image + "-oci")
            os.makedirs(d)
            tar = os.path.join(d, image + ".oci.tar")
            open(tar, "w").write("good")
            open(os.path.join(d, image + ".commit"), "w").write("old999" if image == stale else TAG_COMMIT)
            subprocess.run("shasum -a 256 %s.oci.tar > %s.oci.tar.sha256" % (image, image),
                           shell=True, cwd=d, check=True)
            if corrupt:
                open(tar, "w").write("corrupted")
        if leftover:
            subprocess.run(["cp", "-r", fixture, os.path.join(work, "release-images")], check=True)
        env = dict(os.environ, PATH=bindir + os.pathsep + os.environ["PATH"])
        r = subprocess.run(["/bin/sh", "-c", publish_block()], cwd=work, env=env,
                           capture_output=True, text=True)
        pushed = open(log).read() if os.path.exists(log) else ""
        return r.stdout + r.stderr, pushed

    def test_failed_checksum_stops_publication(self):
        with tempfile.TemporaryDirectory() as tmp:
            out, pushed = self.run_publish(tmp, download_ok=True, corrupt=True)
        self.assertIn("FAILED", out)
        self.assertEqual("", pushed)

    def test_failed_download_publishes_nothing_from_a_leftover_directory(self):
        with tempfile.TemporaryDirectory() as tmp:
            _, pushed = self.run_publish(tmp, download_ok=False, corrupt=False, leftover=True)
        self.assertEqual("", pushed)

    def test_failed_workflow_run_publishes_nothing(self):
        with tempfile.TemporaryDirectory() as tmp:
            _, pushed = self.run_publish(tmp, download_ok=True, corrupt=False, conclusion="failure")
        self.assertEqual("", pushed)

    def test_archives_built_from_another_commit_publish_nothing(self):
        for stale in ("unitycatalog", "unitycatalog-ui"):
            with self.subTest(stale=stale), tempfile.TemporaryDirectory() as tmp:
                _, pushed = self.run_publish(tmp, download_ok=True, corrupt=False, stale=stale)
                self.assertEqual("", pushed)

    def test_good_archives_are_both_published(self):
        with tempfile.TemporaryDirectory() as tmp:
            _, pushed = self.run_publish(tmp, download_ok=True, corrupt=False)
        self.assertEqual(2, len(pushed.splitlines()))


if __name__ == "__main__":
    unittest.main()
