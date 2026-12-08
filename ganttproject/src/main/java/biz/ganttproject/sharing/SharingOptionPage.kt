/*
Copyright 2026 Ubiqam

This file is part of GanttProject, an opensource project management tool.

GanttProject is free software: you can redistribute it and/or modify
it under the terms of the GNU General Public License as published by
 the Free Software Foundation, either version 3 of the License, or
 (at your option) any later version.

GanttProject is distributed in the hope that it will be useful,
but WITHOUT ANY WARRANTY; without even the implied warranty of
MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
GNU General Public License for more details.

You should have received a copy of the GNU General Public License
along with GanttProject.  If not, see <http://www.gnu.org/licenses/>.
*/
package biz.ganttproject.sharing

import biz.ganttproject.FxUiComponent
import biz.ganttproject.core.option.GPOptionGroup
import javafx.geometry.Insets
import javafx.scene.Node
import javafx.scene.control.Label
import javafx.scene.control.TextField
import javafx.scene.layout.VBox
import net.sourceforge.ganttproject.gui.options.OptionPageProviderBase
import java.awt.Component
import javax.swing.JLabel

/** Settings → Sharing: the name others see when you have a shared project open. */
class SharingOptionPage : OptionPageProviderBase("sharing"), FxUiComponent {
  private val nameField = TextField()

  override fun buildNode(): Node {
    nameField.text = SharingController.myName()
    nameField.promptText = SharingController.accountName()
    nameField.maxWidth = 320.0
    return VBox(8.0,
      Label("Sharing").apply { style = "-fx-font-size: 1.4em; -fx-font-weight: bold;" },
      Label("Your name for sharing"),
      nameField,
      Label("Others see this name when you have a shared project open, and on the changes you save. It is " +
        "taken from your computer account unless you change it here. A new name shows from the next project you " +
        "open.").apply { isWrapText = true; maxWidth = 480.0 },
    ).apply { padding = Insets(16.0) }
  }

  override fun commit() {
    SharingController.setMyName(nameField.text ?: "")
  }

  override fun getOptionGroups(): Array<GPOptionGroup> = arrayOf()

  override fun hasCustomComponent(): Boolean = true

  override fun buildPageComponent(): Component = JLabel("Sharing")

  override fun toString(): String = "Sharing"
}
