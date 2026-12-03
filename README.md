# GanttProject Ubiqam

GanttProject Ubiqam is a modified version of [GanttProject](https://github.com/bardsoftware/ganttproject), the free
project management app, made by Ubiqam. It adds **part-time resources**: people who work only part of the time,
and tasks whose length follows from the amount of work and from the people assigned to them.

> This is **not** an official GanttProject release, and it is not endorsed by BarD Software or the GanttProject
> team. For the official app, go to [ganttproject.biz](https://www.ganttproject.biz). Please report problems with
> this edition [here](https://github.com/ubiqam/ganttproject/issues), not to the GanttProject team.

## Part-time resources

* Each person has an **Availability %**: the share of a full-time person they work (10–100).
* Each task has **Work (days)**: how many days one full-time person would need for it.
* A task's **duration** is calculated: Duration = Work ÷ pace, rounded up to whole days, where the pace is the sum
  of Availability % × load % ÷ 100 over the people assigned to the task (100 if nobody is assigned).
  For example, 10 days of work for one person at 50% availability and 100% load takes 20 days.
* Availability and load must be between 10% and 100%.
* Milestones, summary tasks and completed tasks keep their dates.

The values are kept in custom columns, so project files stay compatible with the official GanttProject. When
GanttProject Ubiqam opens a file, it keeps every date as it is: it sets each task's work from its current
duration, and it updates the work of tasks that were changed in the official app. When a file was changed this
way, it asks you to save it.

## Install

Download the installer from the [latest release](https://github.com/ubiqam/ganttproject/releases/latest).
GanttProject Ubiqam installs next to the official GanttProject, if you have it, and uses the same settings.
It doesn't download official GanttProject updates: new versions of this edition are published on the
releases page.

The Windows and Mac installers are not signed with a paid Microsoft or Apple certificate, so Windows and macOS
warn you the first time you open them.

### Windows

1. Download `ganttproject-ubiqam-<version>.msi` and open it.
2. If Windows says "Windows protected your PC", click **More info**, then **Run anyway**.
3. Follow the installer. It installs for your user only and doesn't need administrator rights.

If Smart App Control is on (Windows 11), Windows blocks unsigned apps and doesn't offer "Run anyway".

### macOS

1. Download the disk image for your Mac: `…-silicon.dmg` for Apple silicon (M1 and later), `…-intel.dmg` for an
   Intel Mac. (Apple menu → About This Mac tells which one you have.)
2. Open it and drag **GanttProject Ubiqam** to **Applications**.
3. Open GanttProject Ubiqam from Applications. macOS says it can't verify the app: click **Done**.
4. Open **System Settings → Privacy & Security**, scroll down to "GanttProject Ubiqam was blocked", click
   **Open Anyway** and confirm with your password.

You only need to do this once. Alternatively, in Terminal:
`xattr -dr com.apple.quarantine "/Applications/GanttProject Ubiqam.app"`

### Linux

For 64-bit PCs (x86-64).

On Ubuntu, Debian, Linux Mint and other Debian-based systems:

1. Download `ganttproject-ubiqam-<version>-amd64.deb`.
2. In a terminal, in the folder where you downloaded it, run
   `sudo apt install ./ganttproject-ubiqam-<version>-amd64.deb` (with the actual version).
3. Open **GanttProject Ubiqam** from the applications menu (Office).

A newer version installs the same way and replaces the older one. To uninstall:
`sudo apt remove ganttproject-ubiqam`.

On other distributions:

1. Download `ganttproject-ubiqam-<version>-linux-x64.tar.gz` and extract it:
   `tar -xzf ganttproject-ubiqam-<version>-linux-x64.tar.gz`
2. Start the app: `"ganttproject-ubiqam-<version>/bin/GanttProject Ubiqam"`

The folder holds everything the app needs; to uninstall, delete it.

## Versions

A version is the official GanttProject version it is based on, followed by the number of the edition, e.g.
3.4.3400.1 is the first edition based on GanttProject 3.4.3400. The edition number keeps growing when the base
changes. The installers show a shorter version, e.g. 3.4.1, because macOS and Windows allow only three numbers.

## For developers

You need [Git](https://git-scm.com) and a JDK 21 that includes JavaFX, such as
[Liberica JDK 21 Full](https://bell-sw.com/pages/downloads/) (the releases are built with the version named in
`ubiqam/LIBERICA_VERSION`). You don't need to install Gradle: `./gradlew` downloads the right version. These
steps replace "Check out, build and run" in the official README below, which is about the official repository.

1. Clone the repository with its translations (a submodule):
   `git clone --recurse-submodules https://github.com/ubiqam/ganttproject.git`
   (in a clone made without them: `git submodule update --init`).
2. Build the app and run all the tests: `./gradlew build`
3. Start the app: `./gradlew runApp`
4. To edit the code, open the folder in [IntelliJ IDEA](https://www.jetbrains.com/idea/), which imports the Gradle
   project, and choose the JDK above as the project's JDK. VS Code with the Extension Pack for Java works too, but
   it has little support for Kotlin, in which much of GanttProject (and the part-time resources) is written.

Branches: `ubi-master` (the default branch) is GanttProject Ubiqam; `master` is a copy of the official
GanttProject.

To make a change, create a branch from `ubi-master`, check that `./gradlew build` passes, and open a pull request
against `ubi-master`; the tests then run on Linux, Windows and macOS. As the GPL requires, each file you change
says so in its header ("Modified by Ubiqam in <year> (GanttProject Ubiqam edition): <what>"), and [UBIQAM-CHANGES.md](UBIQAM-CHANGES.md) lists
every change. [TESTING.md](TESTING.md) lists what to check by hand before a release.

Releases are made by pushing a tag `ubiqam-<version>`, matching `ganttproject-builder/VERSION`: the installers
are built and published with the source code, after all tests have passed. Running the "Ubiqam release" workflow
by hand builds and checks everything without publishing.

## License

GanttProject Ubiqam is free software, under the same license as GanttProject: the
[GNU General Public License v3](LICENSE) or later. It comes with ABSOLUTELY NO WARRANTY.

Every release also publishes the complete source code of the version, the source code of the third-party
libraries included in the installers (listed in THIRD-PARTY-NOTICES.md, which comes with the app), and the
source code of the included Java runtime (BellSoft Liberica JDK Full, GPL v2 with the Classpath Exception).

### Trademarks

GanttProject is the name of the official project by BarD Software; it is used here only to say what this
edition is based on. The Ubiqam name and logo belong to Ubiqam. As allowed by section 7(e) of the GNU GPL v3,
the license of this edition grants no rights to use the Ubiqam name or logo: if you distribute a modified version,
remove them from it.

---

# The official GanttProject

GanttProject is a free project management app for desktops. It comes with:

* Task hierarchy and dependencies, milestones, baselines.
* Gantt chart with an option to generate PERT chart.
* Resource load chart.
* Task cost calculation.
* Export to PDF, HTML, PNG.
* Interoperability with MS Project, Excel and other spreadsheet apps.
* Project collaboration using WebDAV and a commercial collaboration service [GanttProject Cloud](https://ganttproject.cloud).

Visit http://ganttproject.biz to learn more.


## License
GanttProject is free and open-source software, distributed under GNU General Public License v3.

## Check out, build and run

Clone the repository using `git clone https://github.com/bardsoftware/ganttproject.git` and checkout the submodules
with `git submodule update` from the repository root.

You can build and run the core part of GanttProject, with no export/import features, using `gradle run`.

If you want to build the complete app, use `gradle runapp` or `gradle distbin && cd ganttproject-builder/dist-bin && ./ganttproject` (on Linux and macOS)