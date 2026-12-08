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

Working together on one shared project file is tested by `ProjectMergeTest` (every merge rule), `RandomMergeTest`
(thousands of random merges), `MergeSpeedTest` (a merge of 2,000 tasks), `MergedFilesTest` (edits made in the app
to sample files), `SharingSessionTest` (each case of the design on a fake OneDrive of several computers) and
`RandomSharingTest` (three people editing, saving, going offline and restarting at random; set
`SHARING_FIRST_ROUND` and `SHARING_ROUNDS` to run more rounds than the 60 run by default).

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

### Working together on one shared project file

On a Mac and a Windows PC that sync the same OneDrive or SharePoint folder, with a made-up project:

- [ ] Open the project on both: each status bar shows "Also open:" with the other's name within about a minute;
      closing it on one removes the name from the other.
- [ ] Change a task on one and save: the other's window updates on its own and its bar says "Updated with …".
- [ ] Change the same task name on both, save on one, then on the other: the second is asked, in the clash
      dialog; the first is then told that its value was overruled, and Restore mine puts it back.
- [ ] Save on both within a few seconds: no change is lost (a conflict copy, if OneDrive makes one, is merged and
      deleted by the app that made it).
- [ ] One computer offline: edit and save there, edit and save on the other, reconnect: both sets of changes end
      up in the file.
- [ ] Save in the official GanttProject in between: a warning appears after about 10 minutes.
- [ ] Kill the app in the middle of a save, open the project again: it opens.
- [ ] Leave changes unsaved for 15 minutes: the bar reminds you; it doesn't save by itself.
- [ ] Help → Recover shared versions lists the versions kept, and Save a copy writes one next to the project.
- [ ] Settings → Sharing shows your computer account's name; a new name there is what others see after you open
      the project again.
- [ ] The file's version history in OneDrive is intact after many saves.
