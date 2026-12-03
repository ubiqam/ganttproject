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

# Builds GanttProject Ubiqam for Linux (x86-64) from the output of `./gradlew distbin`:
# - ganttproject-ubiqam-<VERSION>-amd64.deb: a package for Debian, Ubuntu, Linux Mint and other Debian-based systems,
#   installed in /opt/ganttproject-ubiqam, with an entry in the applications menu;
# - ganttproject-ubiqam-<VERSION>-linux-x64.tar.gz: the same app as a folder, for any distribution.
# Both include their Java runtime. The app is made like the official one (build-bin/package-lin.sh: jlink, then
# jpackage), with its own name, and it does not load the official updates from ~/.ganttproject.d/updates.
#
# Usage: ubiqam/package-lin.sh [output dir] [dist-bin dir]
# Needs jlink and jpackage of a JDK 21 with JavaFX (Liberica Full) on PATH, and dpkg-deb and fakeroot.

set -e

OUTPUT=${1:-"build"}
INPUT=${2:-"./ganttproject-builder/dist-bin"}
NAME="GanttProject Ubiqam"
PACKAGE="ganttproject-ubiqam"
VENDOR="Ubiqam"
COPYRIGHT="Copyright (C) 2003-2026 GanttProject Contributors, BarD Software s.r.o. Modifications Copyright (C) 2026 Ubiqam."
DESCRIPTION="Project scheduling and management with part-time resources: an unofficial edition of GanttProject"

# VERSION is <upstream version>.<edition number>, e.g. 3.4.3400.1; the package version is
# <major>.<minor>.<edition number>, e.g. 3.4.1, as on macOS and Windows.
VERSION=$(cat "${INPUT}/plugins/base/VERSION")
IFS=. read -r MAJOR MINOR UPSTREAM_BUILD EDITION <<< "${VERSION}"
if [ -z "${EDITION}" ]; then
  echo "VERSION must have four numbers, e.g. 3.4.3400.1, but it is ${VERSION}" >&2
  exit 1
fi
APP_VERSION="${MAJOR}.${MINOR}.${EDITION}"

WORK="${OUTPUT}/linux-work"
rm -rf "${WORK}"
mkdir -p "${WORK}/input"

echo "Building the Java runtime"
jlink \
  --add-modules java.base,java.datatransfer,java.desktop,java.logging,java.naming,java.net.http,java.security.jgss,java.sql,java.xml,jdk.charsets,jdk.crypto.ec,jdk.localedata,jdk.unsupported,jdk.unsupported.desktop,javafx.controls,javafx.swing,javafx.web \
  --no-header-files --no-man-pages --strip-debug \
  --output "${WORK}/runtime"
"${WORK}/runtime/bin/java" -version

# As in the official script, the plugins are added after jpackage.
tar -C "${INPUT}" --exclude=./plugins -cf - . | tar -C "${WORK}/input" -xf -

echo "Building ${NAME} ${VERSION}"
jpackage --type app-image \
  --name "${NAME}" \
  --input "${WORK}/input" \
  --dest "${WORK}" \
  --java-options '-Xmx2048m
                  -Dfile.encoding=UTF-8
                  --add-exports javafx.controls/com.sun.javafx.scene.control.behavior=ALL-UNNAMED
                  --add-exports javafx.base/com.sun.javafx=ALL-UNNAMED
                  --add-exports javafx.base/com.sun.javafx.event=ALL-UNNAMED
                  --add-exports javafx.base/com.sun.javafx.logging=ALL-UNNAMED
                  --add-exports javafx.controls/com.sun.javafx.scene.control=ALL-UNNAMED
                  --add-exports javafx.controls/com.sun.javafx.scene.control.skin=ALL-UNNAMED
                  --add-exports javafx.controls/com.sun.javafx.scene.control.skin.resources=ALL-UNNAMED
                  --add-exports javafx.controls/com.sun.javafx.scene.control.inputmap=ALL-UNNAMED
                  --add-exports javafx.graphics/com.sun.javafx.application=ALL-UNNAMED
                  --add-exports javafx.graphics/com.sun.glass.ui=ALL-UNNAMED
                  --add-exports javafx.graphics/com.sun.javafx.scene.traversal=ALL-UNNAMED
                  --add-exports javafx.graphics/com.sun.javafx.scene=ALL-UNNAMED
                  --add-exports javafx.graphics/com.sun.javafx.tk=ALL-UNNAMED
                  --add-exports javafx.graphics/com.sun.javafx.util=ALL-UNNAMED
                  --add-opens java.desktop/sun.swing=ALL-UNNAMED
                  -classpath $APPDIR:$APPDIR/eclipsito.jar:$APPDIR/lib/slf4j-api-2.0.17.jar:$APPDIR/lib/logback-classic-1.5.18.jar:$APPDIR/lib/logback-core-1.5.18.jar
                  -Duser.dir=$APPDIR -DversionDirs=plugins
                  -Dapp=net.sourceforge.ganttproject.GanttProject
                  -Dorg.jooq.no-logo=true
                  -Dgpcloud=prod' \
  --arguments '--verbosity 4' \
  --arguments '--version-dirs plugins' \
  --arguments '--app net.sourceforge.ganttproject.GanttProject' \
  --copyright "${COPYRIGHT}" \
  --vendor "${VENDOR}" \
  --description "${DESCRIPTION}" \
  --app-version "${APP_VERSION}" \
  --runtime-image "${WORK}/runtime" \
  --icon build-cfg/ganttproject.png \
  --main-class com.bardsoftware.eclipsito.Launch --main-jar eclipsito.jar

APP="${WORK}/${NAME}"
cp -R "${INPUT}/plugins" "${APP}/lib/app/"
for jar in "${APP}"/lib/app/lib/slf4j-api-2.0.17.jar "${APP}"/lib/app/lib/logback-classic-1.5.18.jar \
           "${APP}"/lib/app/lib/logback-core-1.5.18.jar; do
  [ -f "${jar}" ] || { echo "${jar} is missing: update the -classpath above" >&2; exit 1; }
done

# ubiqam/linux holds the package's control file and scripts, in place of jpackage's own: its dependencies are
# the libraries the app uses, by names which exist on Debian and Ubuntu, old and new (jpackage would list every
# library of the build system, by its names there); its scripts add the app to the applications menu in a way
# which works on every desktop.
echo "Building the Debian package"
rm -f "${OUTPUT}"/${PACKAGE}_*.deb
jpackage --type deb \
  --app-image "${APP}" \
  --name "${NAME}" \
  --linux-package-name "${PACKAGE}" \
  --app-version "${APP_VERSION}" \
  --vendor "${VENDOR}" \
  --copyright "${COPYRIGHT}" \
  --description "${DESCRIPTION}" \
  --about-url https://github.com/ubiqam/ganttproject \
  --license-file ganttproject-builder/LICENSE \
  --icon build-cfg/ganttproject.png \
  --linux-shortcut \
  --linux-menu-group Office \
  --linux-app-category misc \
  --resource-dir ubiqam/linux \
  --verbose \
  --dest "${OUTPUT}"
DEB="${OUTPUT}/${PACKAGE}-${VERSION}-amd64.deb"
mv "${OUTPUT}"/${PACKAGE}_*.deb "${DEB}"
echo "Built ${DEB}"

echo "Building the archive"
FOLDER="${WORK}/${PACKAGE}-${VERSION}"
mv "${APP}" "${FOLDER}"
cp ganttproject-builder/LICENSE "${FOLDER}/LICENSE.txt"
cp ganttproject-builder/HouseBuildingSample.gan "${FOLDER}/"
TARBALL="${OUTPUT}/${PACKAGE}-${VERSION}-linux-x64.tar.gz"
tar -C "${WORK}" -czf "${TARBALL}" "${PACKAGE}-${VERSION}"
rm -rf "${WORK}"
echo "Built ${TARBALL}"
