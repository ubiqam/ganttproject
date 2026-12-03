#!/bin/bash
# Copyright 2026 Ubiqam. Part of GanttProject Ubiqam, distributed under the GNU General Public License v3.
#
# Checks a Linux build of GanttProject Ubiqam: prints its version, then opens a project with a part-time person
# and exports it to CSV, in a virtual screen (xvfb-run).
#
# Usage: ubiqam/smoke-test-lin.sh <launcher>, from the root of the repository.

set -e
LAUNCHER="$1"
"${LAUNCHER}" -version
OUT=$(mktemp -d)
# The launcher works in its own folder, so the paths must be absolute.
timeout 150 xvfb-run -a "${LAUNCHER}" -export csv -out "${OUT}/smoke.csv" \
  "${PWD}/ganttproject-tester/resources/parttime/stock-part-time-person.gan"
head -5 "${OUT}/smoke.csv"
test -s "${OUT}/smoke.csv"
