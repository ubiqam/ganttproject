# Copyright 2026 Ubiqam. Part of GanttProject Ubiqam, distributed under the GNU General Public License v3.
#
# Layout of the macOS disk image of GanttProject Ubiqam, for dmgbuild (https://github.com/dmgbuild/dmgbuild), as
# in the official build-cfg/dmgbuild.py: a small window with the app, the official background's arrow and the
# Applications folder, and below them the sample project and the license.
# ubiqam/package-mac.sh gives the paths: dmgbuild -s ubiqam/dmgbuild.py -D app=... -D sample=... -D license=...
import os.path

# (The names below must not be dmgbuild settings: "license", for example, is a license agreement to accept.)
app_path = defines["app"]
sample_path = defines["sample"]
license_path = defines["license"]

files = [app_path, sample_path, license_path]
symlinks = {"Applications": "/Applications"}
icon = "build-cfg/ganttproject.icns"
background = "build-cfg/dmg-background.png"

window_rect = ((200, 120), (512, 512))
default_view = "icon-view"
show_status_bar = False
show_tab_view = False
show_toolbar = False
show_pathbar = False
show_sidebar = False
icon_size = 96
text_size = 14
# Centres of the icons; the arrow of the background is in the middle of the window.
icon_locations = {
    os.path.basename(app_path): (128, 256),
    "Applications": (384, 256),
    os.path.basename(sample_path): (128, 430),
    os.path.basename(license_path): (384, 430),
}
