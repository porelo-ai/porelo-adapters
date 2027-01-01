#!/usr/bin/env python3
"""Refuses a run of the acceptance suite in which not exactly one scenario ran and passed.

Maven is green when a tag selects nothing, so its exit code alone does not say that a scenario ran.

usage: scenario-ran.py <folder of failsafe's reports>
"""
import pathlib
import sys
import xml.etree.ElementTree

if len(sys.argv) != 2:
    sys.exit(__doc__)
reports = sorted(pathlib.Path(sys.argv[1]).glob("TEST-*.xml"))
if not reports:
    sys.exit(f"::error::no scenario ran: {sys.argv[1]} holds no report")
passed, others = [], []
for report in reports:
    for case in xml.etree.ElementTree.parse(report).getroot().iter("testcase"):
        skip = case.find("skipped")
        # Cucumber reports the scenarios the tag leaves out as skipped, in these words; any other skip is refused.
        if skip is not None and skip.get("message", "").endswith("did not match this scenario"):
            continue
        wrong = [e.tag for e in case if e.tag in ("skipped", "failure", "error")]
        (others if wrong else passed).append(f"{case.get('name')} {' '.join(wrong)}".strip())
if others or len(passed) != 1:
    sys.exit(f"::error::exactly one scenario must run and pass; passed: {passed}, not passed: {others}")
print(f"one scenario ran and passed: {passed[0]}")
