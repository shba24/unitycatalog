import os, re, subprocess, tempfile, unittest

DOC = os.path.join(os.path.dirname(__file__), "..", "RELEASING.md")


class ReleaseInstructionsTest(unittest.TestCase):
    def test_failed_checksum_stops_publication(self):
        text = open(DOC).read()
        loop = re.search(r"^(?:\(set -e\n)?for image in .*?^done\)?$", text, re.S | re.M).group(0)
        with tempfile.TemporaryDirectory() as tmp:
            bindir, work = os.path.join(tmp, "bin"), os.path.join(tmp, "w")
            os.makedirs(bindir)
            skopeo = os.path.join(bindir, "skopeo")
            log = os.path.join(tmp, "pushed")
            with open(skopeo, "w") as f:
                f.write('#!/bin/sh\necho "$@" >> "%s"\n' % log)
            os.chmod(skopeo, 0o755)
            for image in ("unitycatalog", "unitycatalog-ui"):
                d = os.path.join(work, image + "-oci")
                os.makedirs(d)
                tar = os.path.join(d, image + ".oci.tar")
                open(tar, "w").write("good")
                subprocess.run("shasum -a 256 %s.oci.tar > %s.oci.tar.sha256" % (image, image),
                               shell=True, cwd=d, check=True)
                open(tar, "w").write("corrupted")
            env = dict(os.environ, PATH=bindir + os.pathsep + os.environ["PATH"])
            r = subprocess.run(["/bin/sh", "-c", loop], cwd=work, env=env,
                               capture_output=True, text=True)
            self.assertIn("FAILED", r.stdout + r.stderr)
            pushed = open(log).read() if os.path.exists(log) else ""
            self.assertEqual("", pushed)


if __name__ == "__main__":
    unittest.main()
