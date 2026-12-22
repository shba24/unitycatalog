#!/usr/bin/env python3
"""Checks that the shards of a CI test run together ran every suite once.

usage: check_test_shards.py <dir> <database>:<shards>[,...] [<suite that must run without skips> ...]

<dir> holds one directory per shard job, named test-shard-<database>-<i> for i from 1 to the
database's number of shards, each with the files the
job's TEST_SHARD run wrote (target/test-shard/<project>.all and .mine, see
project/TestParallelization.scala) and its JUnit reports (TEST-<suite>.xml). For each database, every
shard must list the same suites for a project, each suite must be in exactly one shard, and that
shard must have its report. Each named suite must have run tests and skipped none, on every database.
"""

import re
import sys
import xml.etree.ElementTree as ET
from collections import defaultdict
from pathlib import Path

SHARD_DIR = re.compile(r"test-shard-(.+)-(\d+)")


def read_suites(path):
    return {line.strip() for line in path.read_text().splitlines() if line.strip()}


def reports(shard):
    """The JUnit reports under the shard's directory, by suite."""
    found = {}
    for report in shard.rglob("TEST-*.xml"):
        found[report.name[len("TEST-"):-len(".xml")]] = report
    return found


def check(root, expected, required):
    """Returns the problems found under root, one line each; expected maps database to shards."""
    problems = []
    shards = defaultdict(list)
    for shard in sorted(path for path in root.iterdir() if path.is_dir()):
        match = SHARD_DIR.fullmatch(shard.name)
        if not match:
            problems.append(f"{shard.name}: not a test-shard-<database>-<i> directory")
            continue
        shards[match.group(1)].append(shard)
    for database, count in sorted(expected.items()):
        present = {SHARD_DIR.fullmatch(shard.name).group(2) for shard in shards.get(database, [])}
        for index in range(1, count + 1):
            if str(index) not in present:
                problems.append(f"{database}: shard {index} of {count} has no output")
    for database in sorted(set(shards) - set(expected)):
        problems.append(f"{database}: shards of a database that is not expected")

    for database, database_shards in sorted(shards.items()):
        everything = defaultdict(dict)  # project -> shard -> all suites
        owner = {}  # (project, suite) -> shard that ran it
        found = {}
        for shard in database_shards:
            found[shard.name] = reports(shard)
            for listing in shard.rglob("test-shard/*.all"):
                project = listing.name[: -len(".all")]
                everything[project][shard.name] = read_suites(listing)
                mine = listing.with_suffix(".mine")
                for suite in read_suites(mine) if mine.exists() else set():
                    if (project, suite) in owner:
                        problems.append(
                            f"{database}: {suite} ran in {owner[project, suite]} and {shard.name}")
                    owner[project, suite] = shard.name
                    if suite not in found[shard.name]:
                        problems.append(f"{database}: {suite} has no report in {shard.name}")

        names = {shard.name for shard in database_shards}
        for project, listings in sorted(everything.items()):
            if set(listings) != names:
                missing = ", ".join(sorted(names - set(listings)))
                problems.append(f"{database}: {project} has no suite list in {missing}")
            suites = set().union(*listings.values())
            if any(listed != suites for listed in listings.values()):
                problems.append(f"{database}: the shards list different suites for {project}")
            for suite in sorted(suites):
                if (project, suite) not in owner:
                    problems.append(f"{database}: {suite} ran in no shard")

        all_reports = {}
        for shard_reports in found.values():
            all_reports.update(shard_reports)
        for suite in required:
            report = all_reports.get(suite)
            if report is None:
                problems.append(f"{database}: {suite} did not run: no test report")
                continue
            testsuite = ET.parse(report).getroot()
            if int(testsuite.get("tests", "0")) == 0:
                problems.append(f"{database}: {suite} ran no tests")
            if int(testsuite.get("skipped", "0")) != 0:
                problems.append(
                    f"{database}: {suite} skipped tests; is UC_TEST_MIGRATION_CHECKS set?")
    return problems


def main(argv):
    if len(argv) < 3:
        print(__doc__, file=sys.stderr)
        return 2
    expected = {}
    for entry in argv[2].split(","):
        database, _, count = entry.partition(":")
        expected[database] = int(count)
    problems = check(Path(argv[1]), expected, argv[3:])
    for problem in problems:
        print(f"::error::{problem}")
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
