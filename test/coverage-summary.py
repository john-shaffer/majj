"""Prints the line coverage of each source file in a JaCoCo XML report."""

import sys
import xml.etree.ElementTree as ET


def lines(element):
    for counter in element.findall("counter"):
        if counter.get("type") == "LINE":
            missed, covered = int(counter.get("missed")), int(counter.get("covered"))
            return covered, missed + covered
    return 0, 0


def row(name, covered, total):
    percent = 100 * covered / total if total else 100
    return f"{percent:5.1f}%  {covered:5}/{total:<5}  {name}"


report = ET.parse(sys.argv[1]).getroot()
for package in sorted(report.findall("package"), key=lambda p: p.get("name")):
    for source in sorted(package.findall("sourcefile"), key=lambda s: s.get("name")):
        print(row(f"{package.get('name')}/{source.get('name')}", *lines(source)))
print(row("total", *lines(report)))
