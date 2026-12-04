# Testing GanttProject Ubiqam

## Automatic tests

`./gradlew build` builds the app and runs all tests (it needs a JDK 21 that includes JavaFX). They run on
Linux, Windows and macOS for every push and pull request to `ubi-master`, and before every release
(`.github/workflows/ubiqam-tests.yml`). Each release also installs its Linux package on Ubuntu 22.04 and
24.04 and opens a project with it (`ubiqam/smoke-test-lin.sh`). The part-time resources are tested by:

- `PartTimeSchedulerTest`: the rule (Duration = Work ÷ pace) and how the app applies it to tasks and people;
- `PartTimeFilesTest`: real project files, read, opened and saved as in the app, with the app's project
  database (an error shown while opening fails the test): the made-up sample projects in
  `ganttproject-tester/resources/parttime/` (a stock GanttProject file, one with a part-time person, one of the
  first part-time version);
- `UbiqamBannerTest`: the Ubiqam banner, as printed above exported charts.

## By hand, before publishing a release

The tests can't click through the app or run the installers. Check these on a Windows PC and on a Mac (on both
Apple silicon and Intel if possible), and on Linux if possible, with the installers of the release candidate. The
"Ubiqam release" workflow, run by hand, builds them without publishing anything. Use a made-up project, not a
real one.

### Install

- [ ] Windows: the MSI installs without administrator rights; "More info → Run anyway" works if SmartScreen
      warns; GanttProject Ubiqam is in the Start menu and on the desktop.
- [ ] macOS: the disk image opens; the app can be dragged to Applications; "Open Anyway" in Privacy & Security
      opens it, and later it opens normally.
- [ ] Linux: `sudo apt install ./ganttproject-ubiqam-<version>-amd64.deb` works; GanttProject Ubiqam is in the
      applications menu; `sudo apt remove ganttproject-ubiqam` removes it. The archive runs on another distribution.
- [ ] With the official GanttProject installed too, both open, and each shows its own name.
- [ ] A newer installer replaces the older version (Windows: one entry in Installed apps).
- [ ] Uninstall removes the app and leaves the official GanttProject working.

### The app

- [ ] The main window shows the GanttProject and Ubiqam banner, sharp.
- [ ] Help → About shows version `<version>`, says it's a modified version by Ubiqam, and links to the source code.
- [ ] No message about GanttProject updates appears.
- [ ] Open a project made in the official GanttProject: no error appears; no date changes; the task table has
      "Work (days)";
      the app asks to save it when closing.
- [ ] Resource properties: set a person's Availability % to 50; the durations of their tasks double
      (when they work alone at 100% load). Values below 10 or above 100 are refused.
- [ ] Task properties: change Work (days); the duration follows; duration and end date can't be edited; a
      completed task's Work can't be edited.
- [ ] Assign a second person to a task in its properties: the duration shown changes before you press OK.
- [ ] Load (in the task's Resources tab or the resource's Assignments) below 10 or above 100 is refused.
- [ ] Save, close and open again: nothing changes and the app doesn't ask to save.
- [ ] Change the duration of a task in the official GanttProject, save, open in GanttProject Ubiqam: no error
      appears; the task keeps the new duration and its work is updated.
- [ ] Export to PDF, PNG and CSV works.
