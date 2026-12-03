#!/bin/bash
# Copyright 2026 Ubiqam
#
# This file is part of GanttProject, an open-source project management tool.
#
# GanttProject is free software: you can redistribute it and/or modify
# it under the terms of the GNU General Public License as published by
# the Free Software Foundation, either version 3 of the License, or
# (at your option) any later version.
#
# GanttProject is distributed in the hope that it will be useful,
# but WITHOUT ANY WARRANTY; without even the implied warranty of
# MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
# GNU General Public License for more details.
#
# You should have received a copy of the GNU General Public License
# along with GanttProject.  If not, see <http://www.gnu.org/licenses/>.

# Builds "GanttProject Ubiqam.app" and its disk image from the output of `./gradlew distbin`.
#
# The app is built by the official build-bin/package-mac.sh, unchanged, and then made independent of the
# official GanttProject, so that both can be installed side by side:
# - its own name and bundle id;
# - it does not load the official updates from ~/.ganttproject.d/updates;
# - it opens .gan files but leaves the official app their default handler.
# The app is then signed ad hoc (there is no Apple Developer ID), because the official script moves the
# plugins into it after jpackage has signed it.
#
# Usage: ubiqam/package-mac.sh [output dir] [dist-bin dir]
# Needs jlink and jpackage of a JDK 21 with JavaFX (Liberica Full) on PATH, like build-bin/package-mac.sh, and
# dmgbuild (https://github.com/dmgbuild/dmgbuild), on PATH or named by the variable DMGBUILD.

set -e

OUTPUT=${1:-"build"}
INPUT=${2:-"./ganttproject-builder/dist-bin"}
NAME="GanttProject Ubiqam"
BUNDLE_ID="com.ubiqam.ganttproject"
COPYRIGHT="Copyright (C) 2003-2026 GanttProject Contributors, BarD Software s.r.o. Modifications Copyright (C) 2026 Ubiqam."

# VERSION is <upstream version>.<edition number>, e.g. 3.4.3400.1. macOS allows at most three numbers,
# so the app's technical version is <major>.<minor>.<edition number>, e.g. 3.4.1.
VERSION=$(cat "${INPUT}/plugins/base/VERSION")
IFS=. read -r MAJOR MINOR UPSTREAM_BUILD EDITION <<< "${VERSION}"
if [ -z "${EDITION}" ]; then
  echo "VERSION must have four numbers, e.g. 3.4.3400.1, but it is ${VERSION}" >&2
  exit 1
fi
APP_VERSION="${MAJOR}.${MINOR}.${EDITION}"

build-bin/package-mac.sh "${OUTPUT}" "${INPUT}" "${APP_VERSION}"

APP="${OUTPUT}/${NAME}.app"
rm -rf "${APP}"
mv "${OUTPUT}/GanttProject.app" "${APP}"

python3 - "${APP}/Contents/Info.plist" "${NAME}" "${BUNDLE_ID}" "${COPYRIGHT}" "${VERSION}" <<'EOF'
import plistlib, sys
path, name, bundle_id, copyright, version = sys.argv[1:]
with open(path, "rb") as f:
    plist = plistlib.load(f)
plist["CFBundleName"] = name
plist["CFBundleDisplayName"] = name
plist["CFBundleIdentifier"] = bundle_id
plist["NSHumanReadableCopyright"] = copyright
plist["CFBundleGetInfoString"] = f"{name} {version}"
# Open .gan files, but as an alternative to the official app, and declare their type as imported from it.
for doc_type in plist.get("CFBundleDocumentTypes", []):
    doc_type["LSHandlerRank"] = "Alternate"
if "UTExportedTypeDeclarations" in plist:
    plist["UTImportedTypeDeclarations"] = plist.pop("UTExportedTypeDeclarations")
with open(path, "wb") as f:
    plistlib.dump(plist, f)
EOF

python3 - "${APP}/Contents/app/GanttProject.cfg" "${NAME}" <<'EOF'
import sys
path, name = sys.argv[1:]
cfg = open(path).read()
for old, new in [
    ("plugins:~/.ganttproject.d/updates", "plugins"),
    ("-Xdock:name=GanttProject\n", f"-Xdock:name={name}\n"),
    ("apple.menu.about.name=GanttProject\n", f"apple.menu.about.name={name}\n"),
]:
    if old not in cfg:
        sys.exit(f"{path}: '{old.strip()}' not found")
    cfg = cfg.replace(old, new)
open(path, "w").write(cfg)
EOF

xattr -cr "${APP}"
codesign --force --deep --sign - "${APP}"
codesign --verify --deep --strict "${APP}"
echo "Built ${APP} (${VERSION}, technical version ${APP_VERSION})"

# Disk image, made like the official one with dmgbuild (layout in ubiqam/dmgbuild.py): a small window with the
# app, an arrow and the Applications folder, and the sample project and the license.
case "$(uname -m)" in
  arm64) ARCH=silicon ;;
  *) ARCH=intel ;;
esac
DMG="${OUTPUT}/ganttproject-ubiqam-${VERSION}-${ARCH}.dmg"
STAGE="${OUTPUT}/dmg-stage"
rm -rf "${STAGE}" "${DMG}"
mkdir -p "${STAGE}"
cp ganttproject-builder/LICENSE "${STAGE}/LICENSE.txt"
"${DMGBUILD:-dmgbuild}" -s ubiqam/dmgbuild.py -D app="${APP}" \
  -D sample=ganttproject-builder/HouseBuildingSample.gan -D license="${STAGE}/LICENSE.txt" \
  "${NAME} ${VERSION}" "${DMG}"
rm -rf "${STAGE}"
echo "Built ${DMG}"
