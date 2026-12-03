@ECHO OFF
REM Copyright 2026 Ubiqam
REM
REM This file is part of GanttProject, an open-source project management tool.
REM
REM GanttProject is free software: you can redistribute it and/or modify
REM it under the terms of the GNU General Public License as published by
REM the Free Software Foundation, either version 3 of the License, or
REM (at your option) any later version.
REM
REM GanttProject is distributed in the hope that it will be useful,
REM but WITHOUT ANY WARRANTY; without even the implied warranty of
REM MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
REM GNU General Public License for more details.
REM
REM You should have received a copy of the GNU General Public License
REM along with GanttProject.  If not, see <http://www.gnu.org/licenses/>.

REM Builds the Windows installer (MSI) of GanttProject Ubiqam from the output of `gradlew distbin`,
REM with the official build-bin\package-win.bat. It installs side by side with the official GanttProject,
REM for the current user only (no administrator rights needed), and does not load the official updates
REM from ~/.ganttproject.d/updates. Needs jlink and jpackage of a JDK 21 with JavaFX (Liberica Full) on PATH,
REM and WiX for the MSI, as build-bin\package-win.bat does.
REM The result is build\ganttproject-ubiqam-<VERSION>.msi.

SETLOCAL
REM VERSION is <upstream version>.<edition number>, e.g. 3.4.3400.1. An MSI allows at most three numbers
REM (and only they decide which installer is newer), so its version is <major>.<minor>.<edition number>, e.g. 3.4.1.
SET /P FULL_VERSION=<ganttproject-builder\dist-bin\plugins\base\VERSION
FOR /F "tokens=1-4 delims=." %%a IN ("%FULL_VERSION%") DO (
  SET "VERSION=%%a.%%b.%%d"
  IF "%%d"=="" (
    ECHO VERSION must have four numbers, e.g. 3.4.3400.1, but it is %FULL_VERSION%
    EXIT /B 1
  )
)

SET "WINDOWS_APP_FOLDER_NAME=GanttProject Ubiqam"
SET "GP_VERSION_DIRS=plugins"
SET "GP_VENDOR=Ubiqam"
SET "GP_COPYRIGHT=Copyright 2003-2026 GanttProject Contributors, BarD Software s.r.o. Modifications Copyright 2026 Ubiqam."
REM The upgrade code must never change: it lets a newer installer replace an older one.
SET "GP_MSI_OPTS=--win-upgrade-uuid e7c048b4-b781-45c6-9df9-276448e903fa --win-per-user-install --win-shortcut"

CALL build-bin\package-win.bat
IF ERRORLEVEL 1 EXIT /B 1
MOVE /Y "build\ganttproject-%VERSION%.msi" "build\ganttproject-ubiqam-%FULL_VERSION%.msi"
IF ERRORLEVEL 1 EXIT /B 1
ECHO Built build\ganttproject-ubiqam-%FULL_VERSION%.msi (%FULL_VERSION%, technical version %VERSION%)
