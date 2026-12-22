#!/usr/bin/env python3
"""Check project/scripts/check_test_shards.py against made-up shard outputs."""

import subprocess
import sys
import tempfile
from pathlib import Path


UC_ROOT = Path(__file__).resolve().parents[2]
SCRIPT = UC_ROOT / "project" / "scripts" / "check_test_shards.py"
REQUIRED = "io.uc.MigrationChecksTest"


def shard(root: Path, name: str, everything: list, mine: list, reports: dict) -> None:
    """Writes a shard job's suite lists and its reports, {suite: (tests, skipped)}."""
    listing = root / name / "target" / "test-shard"
    listing.mkdir(parents=True)
    (listing / "server.all").write_text("\n".join(everything) + "\n")
    (listing / "server.mine").write_text("".join(suite + "\n" for suite in mine))
    for suite, (tests, skipped) in reports.items():
        report = root / name / "server" / "target" / "test-reports" / f"TEST-{suite}.xml"
        report.parent.mkdir(parents=True, exist_ok=True)
        report.write_text(f'<testsuite name="{suite}" tests="{tests}" skipped="{skipped}"/>')


def run(root: Path, expected: str) -> subprocess.CompletedProcess:
    return subprocess.run([sys.executable, "-I", str(SCRIPT), str(root), expected, REQUIRED],
                          capture_output=True, text=True)


def two_shards(root: Path, second_mine=None, second_reports=None, second_all=None) -> None:
    everything = ["io.uc.ATest", "io.uc.BTest", REQUIRED]
    shard(root, "test-shard-MYSQL_8-1", everything, ["io.uc.ATest", REQUIRED],
          {"io.uc.ATest": (3, 0), REQUIRED: (2, 0)})
    shard(root, "test-shard-MYSQL_8-2", second_all or everything,
          ["io.uc.BTest"] if second_mine is None else second_mine,
          {"io.uc.BTest": (1, 0)} if second_reports is None else second_reports)


def expect(setup, code: int, message: str, expected: str = "MYSQL_8:2") -> None:
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        setup(root)
        result = run(root, expected)
        assert result.returncode == code and message in result.stdout, (
            f"expected exit {code} with {message!r}, got {result.returncode}:\n{result.stdout}")


def main() -> None:
    expect(two_shards, 0, "")
    expect(lambda root: two_shards(root, second_mine=[], second_reports={}), 1,
           "io.uc.BTest ran in no shard")
    expect(lambda root: two_shards(root, second_mine=["io.uc.BTest", "io.uc.ATest"],
                                   second_reports={"io.uc.BTest": (1, 0), "io.uc.ATest": (3, 0)}),
           1, "io.uc.ATest ran in test-shard-MYSQL_8-1 and test-shard-MYSQL_8-2")
    expect(lambda root: two_shards(root, second_reports={}), 1,
           "io.uc.BTest has no report in test-shard-MYSQL_8-2")
    expect(lambda root: two_shards(root, second_all=["io.uc.BTest"]), 1,
           "the shards list different suites for server")

    def skipped(root: Path) -> None:
        shard(root, "test-shard-H2-1", ["io.uc.ATest", REQUIRED], ["io.uc.ATest", REQUIRED],
              {"io.uc.ATest": (3, 0), REQUIRED: (2, 2)})
    expect(skipped, 1, f"H2: {REQUIRED} skipped tests", "H2:1")

    def not_listed(root: Path) -> None:
        shard(root, "test-shard-H2-1", ["io.uc.ATest"], ["io.uc.ATest"], {"io.uc.ATest": (3, 0)})
    expect(not_listed, 1, f"H2: {REQUIRED} did not run: no test report", "H2:1")
    expect(lambda root: (root / "other").mkdir(), 1, "other: not a test-shard-<database>-<i>")
    expect(lambda root: None, 1, "MYSQL_8: shard 1 of 2 has no output")
    expect(two_shards, 1, "H2: shard 1 of 1 has no output", "MYSQL_8:2,H2:1")
    expect(two_shards, 1, "MYSQL_8: shards of a database that is not expected", "H2:0")
    print("PASS: check_test_shards.py fails on suites run in no shard or two, missing reports, "
          "differing suite lists, missing shards and skipped required suites")


if __name__ == "__main__":
    main()
