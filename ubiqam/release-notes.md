GanttProject Ubiqam @VERSION@: a modified version of GanttProject by Ubiqam, with part-time resources.
It is not an official GanttProject release. See the [README](https://github.com/ubiqam/ganttproject#readme)
for what it does.

**Install**

| Your computer | Download |
|---|---|
| Windows | `ganttproject-ubiqam-@VERSION@.msi` |
| Mac with Apple silicon (M1 and later) | `ganttproject-ubiqam-@VERSION@-silicon.dmg` |
| Mac with Intel | `ganttproject-ubiqam-@VERSION@-intel.dmg` |
| Ubuntu, Debian, Linux Mint (64-bit PC) | `ganttproject-ubiqam-@VERSION@-amd64.deb` |
| Other Linux (64-bit PC) | `ganttproject-ubiqam-@VERSION@-linux-x64.tar.gz` |

The installers are not signed with a paid Apple or Microsoft certificate:
- Windows: if it says "Windows protected your PC", click **More info**, then **Run anyway**.
- macOS: drag the app to Applications and open it; when macOS says it can't verify it, click **Done**, then
  go to **System Settings → Privacy & Security** and click **Open Anyway**.
- Linux: `sudo apt install ./ganttproject-ubiqam-@VERSION@-amd64.deb`, then open it from the applications menu;
  or extract the archive and run `bin/GanttProject Ubiqam` in it.

Details are in the [README](https://github.com/ubiqam/ganttproject#install).

**Source code** (GNU General Public License v3)

- `ganttproject-ubiqam-@VERSION@-source.tar.gz`: the complete source code of this version, with the translations.
- `ganttproject-ubiqam-@VERSION@-third-party-sources.zip` and `THIRD-PARTY-NOTICES.md`: the third-party libraries
  in the installers, their licenses and their source code.
- `java-runtime-liberica-jdk-…-full-source.tar.gz`: the source code of the Java runtime in the installers
  (BellSoft Liberica JDK Full, GPL v2 with the Classpath Exception).
