# Changes made by Ubiqam

GanttProject Ubiqam is a modified version of GanttProject. As the GNU General Public License v3 (section 5)
requires, this file lists what Ubiqam changed and when. Each modified source file also says so in its header.
Modifications Copyright (C) 2026 Ubiqam, under the same license as GanttProject (GPL v3 or later).

Base: official GanttProject 3.4.3400 (tag `ganttproject-3.4.3400`, commit 1ab8fd8e).

## Unreleased — working together on one shared project file

Added:
- `ganttproject/src/main/java/biz/ganttproject/sharing/ProjectVersion.kt`: reads a project file into the items
  that a merge compares (tasks, links, people, assignments, days off, columns, holidays, baselines), matched by
  permanent identifiers, or by number in files without them.
- `ganttproject/src/main/java/biz/ganttproject/sharing/ProjectMerge.kt`: merges your copy and theirs of a
  project with the version both started from, and lists the clashes to settle.
- `ganttproject/src/main/java/biz/ganttproject/sharing/MergedProject.kt`: checks the merged project and writes it
  as a project file.
- `ganttproject/src/test/java/biz/ganttproject/sharing/`: their tests, one per merge rule, thousands of random
  merges, and the speed of a merge of 2000 tasks.
- `ganttproject-tester/test/biz/ganttproject/sharing/MergedFilesTest.kt`: merges of edits made in GanttProject to
  sample files, opened the way the application opens them.
- `ganttproject-tester/test/net/sourceforge/ganttproject/task/OpenedProject.kt`: opens and saves a project file
  the way the application does, for the tests (moved from `PartTimeFilesTest.kt`), now running the scheduler
  after reading a file as the application does.
- `ganttproject/src/main/java/biz/ganttproject/sharing/SharingFiles.kt`: the sharing folder next to the project
  file (one file per person and computer: who has it open, and their recent saves) and the app's own record of a
  shared project on this computer (the versions seen, the values that lost a clash).
- `ganttproject/src/main/java/biz/ganttproject/sharing/SharingSession.kt`: sharing of one open project file: a
  save merges the saves of others, others' saves are merged into the open project as they arrive, clashes are
  asked about, overruled values can be restored, and conflict copies, replaced saves and saves made offline are
  merged back.
- `ganttproject/src/main/java/biz/ganttproject/sharing/SharingApp.kt`: starts sharing for every project opened
  from or saved to a local .gan file, checks the file every 5 seconds, reloads merged projects the way undo does,
  gives people a permanent identifier in a hidden "Id (auto)" column, and reminds of changes left unsaved for 15
  minutes.
- `ganttproject/src/main/java/biz/ganttproject/sharing/SharingFx.kt`: the bar below the toolbar, "Also open" in
  the status bar, the clash dialog, and Help → Recover shared versions.
- `ganttproject/src/main/java/biz/ganttproject/sharing/SharingOptionPage.kt`: Settings → Sharing, the name others
  see (the computer account's unless changed there).
- `ganttproject/src/test/java/biz/ganttproject/sharing/SharingSessionTest.kt`, `RandomSharingTest.kt`,
  `FakeOneDrive.kt`: sharing tested on a fake OneDrive of several computers, case by case and at random.

Modified:
- `ganttproject-tester/test/net/sourceforge/ganttproject/task/PartTimeFilesTest.kt`: uses `OpenedProject.kt`.
- `ganttproject/src/main/java/net/sourceforge/ganttproject/GanttProject.java`: starts sharing; closes it on quit.
- `ganttproject/src/main/java/net/sourceforge/ganttproject/GanttProjectBase.java`: gives access to the part-time
  scheduler, which recalculates a merged project.
- `ganttproject/src/main/java/net/sourceforge/ganttproject/GanttProjectImpl.kt`: the timer that marks the project
  modified can be paused while a merged project is loaded.
- `ganttproject/src/main/java/biz/ganttproject/app/GanttProjectFxApp.kt`: the sharing bar and "Also open".
- `ganttproject/src/main/java/biz/ganttproject/settings/SettingsDialog.kt`: the Sharing page, after Application UI.
- `ganttproject/src/main/java/net/sourceforge/ganttproject/action/help/HelpMenu.java`: Recover shared versions.
- `ganttproject/src/main/java/net/sourceforge/ganttproject/document/FileDocument.kt`: keeps the content read.
- `ganttproject/src/main/java/net/sourceforge/ganttproject/document/ProxyDocument.java`: the project as it would
  be saved now.
- `ganttproject/src/main/java/net/sourceforge/ganttproject/gui/ProjectUIFacadeImpl.kt`: a local .gan file is saved
  through sharing; a crash in the middle of a shared save is repaired before opening; a save that failed or was
  cancelled leaves the project marked modified.

## 2026-12 — GanttProject Ubiqam 3.4.3400.6

Fixed:
- The Gantt and Resources Chart tabs showed different dates after the chart of one tab was dragged, or moved to
  the project start, today, the project end or the selection, until the project was opened again. The chart of a
  tab opened now starts on the date of the chart left.

Added:
- `ganttproject/src/main/java/biz/ganttproject/app/ChartStartDate.kt`: sets a chart's start date to that of
  another chart.
- `ganttproject/src/test/java/biz/ganttproject/app/AlignStartDateTest.kt`: its tests.

Modified:
- `ganttproject/src/main/java/biz/ganttproject/app/ViewPane.kt`: the chart of a tab opened takes the start date
  of the chart left.
- `ganttproject-builder/VERSION`: 3.4.3400.6.

## 2026-12 — GanttProject Ubiqam 3.4.3400.5

Added:
- Selecting a task, in the table or in the chart, highlights its row across the chart: a light blue band with a
  darker accent at its left edge, under the task's bar and the chart's weekends, holidays and today line. An
  exported or printed chart highlights nothing.
- `ganttproject/src/main/java/net/sourceforge/ganttproject/chart/SelectedRowRendererImpl.java`: draws the band
  and the accent, under the grid and the task bars and apart from them, so that a click on a selected task's bar still finds
  the bar.

Modified:
- `ganttproject/src/main/java/net/sourceforge/ganttproject/chart/ChartModelImpl.java`: keeps the selected tasks
  and paints their rows before the tasks.
- `ganttproject/src/main/java/net/sourceforge/ganttproject/GanttGraphicArea.java`: the chart takes the selection
  and is redrawn when it changes.
- `ganttproject-tester/test/net/sourceforge/ganttproject/chart/TaskRendererImplTest.java`: tests of the
  highlight, and that a selected task's bar can still be clicked.
- `ganttproject-builder/VERSION`: 3.4.3400.5.

## 2026-12 — GanttProject Ubiqam 3.4.3400.4

Fixed:
- Opening a project showed an error for each task ("Column ... not found"): the part-time recalculation of an
  opened project ran before the application had rebuilt its project database. It now runs when the opening is
  complete.
- The window showed the official GanttProject strip above the tables instead of the Ubiqam banner.

Modified:
- `ganttproject/src/main/java/net/sourceforge/ganttproject/task/PartTimeScheduler.kt`,
  `ganttproject/src/main/java/net/sourceforge/ganttproject/GanttProjectBase.java`: the upgrade and
  recalculation of an opened project wait until the opening is complete; the tables are then redrawn, so that
  they show the new values.
- `ganttproject/src/main/java/biz/ganttproject/app/ViewPane.kt`: the Ubiqam banner above the tables.
- `ganttproject-tester/test/net/sourceforge/ganttproject/task/PartTimeFilesTest.kt`,
  `PartTimeSchedulerTest.kt`: the sample files are opened as in the application, with its project database.
- `ganttproject-builder/VERSION`: 3.4.3400.4.

## 2026-12 — GanttProject Ubiqam 3.4.3400.3

The app itself is unchanged; the macOS disk image now opens as a small window with the app, an arrow and the
Applications folder, as the official one does.

Added:
- `ubiqam/dmgbuild.py`: the layout of the macOS disk image, for dmgbuild.

Modified:
- `ubiqam/package-mac.sh`: makes the disk image with dmgbuild.
- `.github/workflows/ubiqam-release.yml`: installs dmgbuild, and checks the disk image's content and layout.
- `ganttproject-builder/VERSION`: 3.4.3400.3.

## 2026-12 — GanttProject Ubiqam 3.4.3400.2

No change to the app itself; changes to the repository:

Modified:
- `ganttproject-builder/VERSION`: 3.4.3400.2.
- `README.md`: a section for developers.
- `TESTING.md`: the requirement for building is stated without naming a JDK.
- `.gitignore`: ignores `work/`, a local folder for trials, the `.DS_Store` files of the macOS Finder, the
  `bin/` folders into which IDEs compile each module, and Python's `__pycache__` folders.
- `.gitmodules`: files which the build or an IDE adds in the translations submodule are not shown as changes.

Removed:
- `ubiqam/__pycache__/third_party.cpython-314.pyc`, a Python cache file added by mistake.

## 2026-12 — GanttProject Ubiqam 3.4.3400.1

### Part-time resources

Added:
- `ganttproject/src/main/java/net/sourceforge/ganttproject/task/PartTimeScheduler.kt`: the part-time rule
  (Duration = Work ÷ pace), its custom columns, and the upgrade of project files when they are opened.

Modified:
- `ganttproject/src/main/java/net/sourceforge/ganttproject/GanttProjectBase.java`: starts the part-time
  resources; asks to save a project which was changed on opening; no automatic check for official updates
  (they would replace this edition).
- `ganttproject/src/main/java/biz/ganttproject/ganttview/TaskTable.kt`: a renamed custom column is renamed in
  the task table at once.
- `ganttproject/src/main/java/net/sourceforge/ganttproject/gui/GanttDialogPerson.java`,
  `gui/resourceproperties/MainPropertiesPanel.kt`: Availability % in the resource properties.
- `gui/taskproperties/MainPropertiesPanel.kt`, `gui/taskproperties/TaskProperties.kt`,
  `gui/taskproperties/TaskResourcesPanel.kt`: Work (days) in the task properties, with the calculated duration.
- `gui/GanttDialogProperties.kt`: applies the rule after editing several tasks.
- `gui/taskproperties/CustomColumnsPanel.kt`, `gui/resourceproperties/ResourceAssignmentsPanelFx.kt`,
  `resource/ResourceNode.java`: availability and load must be between 10% and 100%.

### Ubiqam edition

Added:
- `ganttproject/src/main/resources/resources/icons/ubiqam-banner.png`, `ubiqam-banner@2x.png`, and their
  original `ubiqam/banner.jpeg`: the banner of the main window, with the Ubiqam logo (see Trademarks in README.md).
- `UBIQAM-CHANGES.md`, `TESTING.md`.

Modified:
- `README.md`: the part above "The official GanttProject".
- `ganttproject/src/main/java/net/sourceforge/ganttproject/gui/UIFacade.java`, `gui/GanttImagePanel.java`:
  show the banner, sharp on high-resolution screens.
- `ganttproject/src/main/java/biz/ganttproject/app/About.kt`: the About dialog says that this is a modified
  version, by whom, and where its source code is.
- `ganttproject-builder/LICENSE` (the notice above the license text only): the same.
- `ganttproject-builder/VERSION`: 3.4.3400.1.

### Tests

Added:
- `ganttproject-tester/test/net/sourceforge/ganttproject/task/PartTimeSchedulerTest.kt`,
  `PartTimeFilesTest.kt`, `ganttproject-tester/test/net/sourceforge/ganttproject/gui/UbiqamBannerTest.kt`, and
  the made-up sample projects in `ganttproject-tester/resources/parttime/`.

Modified:
- `ganttproject-tester/build.gradle`: the tests run in the UTC time zone, so that they pass everywhere.

### Building and releasing

Added:
- `.github/workflows/ubiqam-tests.yml`, `.github/workflows/ubiqam-release.yml`,
  `.github/actions/ubiqam-setup-jdk/action.yml`: tests on Linux, Windows and macOS; releases with installers and
  all source code.
- `ubiqam/package-mac.sh`, `ubiqam/package-win.bat`, `ubiqam/package-lin.sh`: installers of GanttProject
  Ubiqam, which install next to the official GanttProject.
- `ubiqam/linux/`: the control file and scripts of the Debian package.
- `ubiqam/smoke-test-lin.sh`: checks the Linux installers.
- `ubiqam/third_party.py`: the list of the third-party libraries in the installers, and their source code.
- `ubiqam/LIBERICA_VERSION`: the Java runtime included in the installers.
- `ubiqam/release-notes.md`: the text of each release.

Modified:
- `build-bin/package-win.bat`: the name, vendor and update folders can be set by the build (unchanged by
  default).
