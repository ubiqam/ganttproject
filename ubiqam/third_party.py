#!/usr/bin/env python3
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
"""
Lists the third-party libraries bundled with GanttProject Ubiqam, with their licenses, and collects their
source code: several of these licenses (LGPL, AGPL, MPL, EPL, CDDL) oblige whoever distributes the binaries
to make the source available too.

Usage: python3 ubiqam/third_party.py <dist-bin dir> <output dir>

Run it after `gradlew distbin`, which leaves the libraries and their Maven POM files in the Gradle cache.
It writes
- <dist-bin dir>/THIRD-PARTY-NOTICES.md, which is then packaged into the app, and
- <output dir>/ganttproject-ubiqam-<VERSION>-third-party-sources.zip.
It fails if the source of a library under a copyleft license can't be found.
"""
import glob
import os
import re
import sys
import urllib.error
import urllib.request
import xml.etree.ElementTree as ET
import zipfile

REPOSITORIES = [
    "https://repo1.maven.org/maven2",
    "https://dl.google.com/dl/android/maven2",
    "https://sandec.jfrog.io/artifactory/repo",
]
GRADLE_CACHE = os.path.expanduser("~/.gradle/caches/modules-2/files-2.1")
COPYLEFT = re.compile(r"GPL|General Public|Affero|Mozilla|MPL|Eclipse Public|EPL|CDDL|Common Development", re.I)

# Libraries which are committed to the GanttProject repository as jar files rather than taken from a Maven
# repository: file name -> (name, license, project page, source: Maven coordinates, a URL or None).
VENDORED = {
    # The source is the last commit before the jar was committed to GanttProject (2025-06-16).
    "eclipsito.jar": (
        "Eclipsito (the launcher of GanttProject, by BarD Software; includes nanojson, MIT or Apache-2.0)",
        "Not stated by BarD Software, which distributes it with GanttProject",
        "https://github.com/bardsoftware/eclipsito",
        "https://github.com/bardsoftware/eclipsito/archive/5c666b466b82fc2463aa3a5192c8d695a98bb882.zip"),
    "javagalician.jar": (
        "JavaGalician 1.1", "Apache-2.0", "http://www.javagalician.org", None),
    "commons-csv.jar": (
        "Apache Commons CSV", "Apache-2.0", "https://commons.apache.org/proper/commons-csv/", None),
    "commons-net-ftpclient-3.0.1.jar": (
        "Apache Commons Net 3.0.1 (FTP client)", "Apache-2.0", "https://commons.apache.org/proper/commons-net/",
        "commons-net:commons-net:3.0.1"),
    "ganttproject-jxbusycomponent-1.2.2.jar": (
        "JBusyComponent 1.2.2 (a build by BarD Software)", "LGPL-3.0",
        "https://github.com/bardsoftware/ganttproject (biz.ganttproject.app.libs/lib)",
        "org.divxdede:jbusycomponent:1.2.2"),
    "mdfx-0.2.0-SNAPSHOT.jar": (
        "MDFX 0.2.0-SNAPSHOT", "Apache-2.0", "https://github.com/JPro-one/markdown-javafx-renderer", None),
    "milton-api-2.7.4.4.jar": (
        "Milton API 2.7.4.4", "Apache-2.0", "https://github.com/miltonio/milton2", None),
    "milton-client-2.7.4.4-bs.jar": (
        "Milton client 2.7.4.4 (a build by BarD Software)", "Apache-2.0", "https://github.com/miltonio/milton2", None),
    "org.bouncycastle.openpgp-1.67-with-deps.jar": (
        "Bouncy Castle OpenPGP 1.67", "Bouncy Castle License (MIT)", "https://www.bouncycastle.org",
        "org.bouncycastle:bcpg-jdk15on:1.67"),
    "swingx-1.6.4.jar": (
        "SwingX 1.6.4", "LGPL-2.1", "https://github.com/ebourg/swingx", "org.swinglabs.swingx:swingx-all:1.6.4"),
    "com.sun.jna_5.13.0.v20230812-1000.jar": (
        "JNA 5.13.0", "LGPL-2.1-or-later OR Apache-2.0", "https://github.com/java-native-access/jna",
        "net.java.dev.jna:jna:5.13.0"),
}


# Maven libraries whose POM doesn't state their license: group:artifact -> (license, source coordinates or None).
MAVEN_OVERRIDES = {
    # Byte-identical to com.sun.xml.bind:jaxb-impl:2.1, the JAXB reference implementation.
    "javax.xml:jaxb-impl": ("CDDL-1.0 OR GPL-2.0 with the Classpath Exception", "com.sun.xml.bind:jaxb-impl:2.1"),
    "com.sandec:mdfx": ("Apache-2.0", None),
}


def tag(element):
    return re.sub(r"\{.*?\}", "", element.tag)


def child(element, name):
    return next(((c.text or "").strip() for c in element if tag(c) == name), "")


def fetch(path):
    """Downloads <repository>/<path> from the first repository which has it."""
    for repository in REPOSITORIES:
        for attempt in range(3):
            try:
                with urllib.request.urlopen(f"{repository}/{path}", timeout=60) as response:
                    return response.read()
            except urllib.error.HTTPError as e:
                if e.code in (401, 403, 404):
                    break
            except Exception:
                pass
    return None


def maven_path(group, artifact, version, suffix):
    return f"{group.replace('.', '/')}/{artifact}/{version}/{artifact}-{version}{suffix}"


def pom(group, artifact, version):
    cached = glob.glob(f"{GRADLE_CACHE}/{group}/{artifact}/{version}/*/{artifact}-{version}.pom")
    data = open(cached[0], "rb").read() if cached else fetch(maven_path(group, artifact, version, ".pom"))
    try:
        return ET.fromstring(data) if data else None
    except ET.ParseError:
        return None


def license_of(group, artifact, version, depth=0):
    """The licenses in the POM of a Maven artifact, or of its nearest parent POM which has them."""
    root = pom(group, artifact, version)
    if root is None:
        return None
    licenses = [child(l, "name") or child(l, "url") for l in root.iter() if tag(l) == "license"]
    if licenses:
        return "; ".join(" ".join(l.split()) for l in licenses)
    parent = next((c for c in root if tag(c) == "parent"), None)
    if parent is not None and depth < 6:
        return license_of(child(parent, "groupId"), child(parent, "artifactId"), child(parent, "version"), depth + 1)
    return None


def maven_coordinates(file_name):
    """Finds a jar in the Gradle cache: (group, artifact, version) or None."""
    for path in glob.glob(f"{GRADLE_CACHE}/*/*/*/*/{file_name}"):
        group, artifact, version = os.path.relpath(path, GRADLE_CACHE).split(os.sep)[:3]
        return group, artifact, version
    return None


def own_modules(repository_root):
    """GanttProject's own modules, built from the source in this repository."""
    return {d for d in os.listdir(repository_root) if os.path.isfile(os.path.join(repository_root, d, "build.gradle"))}


def main(dist_bin, output):
    repository_root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
    version = open(os.path.join(dist_bin, "plugins", "base", "VERSION")).read().strip()
    modules = own_modules(repository_root)
    jars = sorted({re.sub(r"\.lib$", "", os.path.basename(p))
                   for p in glob.glob(f"{dist_bin}/**/*.jar", recursive=True) + glob.glob(f"{dist_bin}/**/*.jar.lib", recursive=True)})
    rows, sources, problems = [], {}, []
    for jar in jars:
        stem = re.sub(r"(-\d[\w.]*(-SNAPSHOT)?)?\.jar$", "", jar)
        if stem in modules:
            continue
        coordinates = maven_coordinates(jar)
        if jar in VENDORED:
            name, license, page, source = VENDORED[jar]
        elif coordinates:
            group, artifact, version_ = coordinates
            name, page, source = f"{group}:{artifact} {version_}", f"https://central.sonatype.com/artifact/{group}/{artifact}/{version_}", ":".join(coordinates)
            license = license_of(group, artifact, version_) or "Not stated in its Maven POM"
            override_license, override_source = MAVEN_OVERRIDES.get(f"{group}:{artifact}", (None, None))
            license, source = override_license or license, override_source or source
        else:
            problems.append(f"{jar}: unknown library; add it to VENDORED in {__file__}")
            continue
        source_file = None
        if source:
            if source.startswith("https://"):
                source_file = f"{os.path.splitext(jar)[0]}-sources{os.path.splitext(source)[1]}"
                download = lambda: urllib.request.urlopen(source, timeout=120).read()
            else:
                group, artifact, version_ = source.split(":")
                source_file = f"{artifact}-{version_}-sources.jar"
                download = lambda: fetch(maven_path(group, artifact, version_, "-sources.jar"))
            if source_file not in sources:
                try:
                    data = download()
                except Exception:
                    data = None
                if data:
                    sources[source_file] = data
                else:
                    source_file = None
        if source_file is None and (COPYLEFT.search(license) or "Not stated" in license) and "Apache" not in license:
            problems.append(f"{jar}: {license}, but its source code was not found")
        rows.append((name, license, page, source_file or "not included (its license doesn't require it)"))

    if problems:
        sys.exit("Third-party libraries:\n  " + "\n  ".join(problems))

    notices = os.path.join(dist_bin, "THIRD-PARTY-NOTICES.md")
    with open(notices, "w") as f:
        f.write(f"""# Third-party libraries in GanttProject Ubiqam {version}

GanttProject Ubiqam is distributed under the GNU General Public License v3 (see LICENSE). It includes the
libraries below, each under its own license; the license texts are in the libraries' jar files and on their
project pages. Their source code is in `ganttproject-ubiqam-{version}-third-party-sources.zip`, next to the
installers on https://github.com/ubiqam/ganttproject/releases. The Java runtime included in the installers is
BellSoft Liberica JDK Full (GPLv2 with the Classpath Exception); its source code is published there too.

| Library | License | Project | Source code in the archive |
|---|---|---|---|
""")
        for name, license, page, source_file in rows:
            f.write(f"| {name} | {license} | {page} | {source_file} |\n")

    os.makedirs(output, exist_ok=True)
    archive = os.path.join(output, f"ganttproject-ubiqam-{version}-third-party-sources.zip")
    with zipfile.ZipFile(archive, "w", zipfile.ZIP_STORED) as z:
        z.write(notices, "THIRD-PARTY-NOTICES.md")
        for source_file, data in sorted(sources.items()):
            z.writestr(source_file, data)
    print(f"{len(rows)} libraries, {len(sources)} source archives: {notices}, {archive}")


if __name__ == "__main__":
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    main(sys.argv[1], sys.argv[2])
