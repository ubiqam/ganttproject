/*
Copyright 2025 Dmitry Barashev,  BarD Software s.r.o
Modified by Ubiqam in 2026 (GanttProject Ubiqam edition): OK checks the values and keeps the dialog open if one is wrong.

This file is part of GanttProject, an open-source project management tool.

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
package net.sourceforge.ganttproject.gui

import biz.ganttproject.app.DialogController
import biz.ganttproject.app.ErrorPane
import biz.ganttproject.app.dialog
import biz.ganttproject.app.setSwingBackground
import javafx.collections.ObservableList
import javafx.embed.swing.SwingNode
import javafx.scene.control.Tab
import javafx.scene.control.TabPane
import javafx.scene.layout.StackPane
import net.sourceforge.ganttproject.action.GPAction
import net.sourceforge.ganttproject.task.PartTimeText
import javax.swing.JComponent
import javax.swing.SwingUtilities

data class PropertiesDialogTabProvider(
  val insertTab: (TabPane)->Unit,
  val requestFocus: ()->Unit
)

fun swingTab(title: String, createContents: ()->JComponent): PropertiesDialogTabProvider {
  return PropertiesDialogTabProvider(
    insertTab = { tabbedPane ->
      val swingNode = SwingNode()
      var swingNodeWrapper = StackPane(swingNode)
      swingNodeWrapper.styleClass.add("tab-contents")
      SwingUtilities.invokeLater {
        swingNode.setContent(createContents())
        swingNodeWrapper.prefWidth = 800.0
      }
      tabbedPane.tabs.add(Tab(title, swingNodeWrapper))
    },
    requestFocus = {
    }
  )
}

/**
 * Builds a properties dialog using the provided components:
 * - a list of dialog actions.
 * - a list of tabs to be inserted into the tab pane.
 * - an observable list of validation errors to be shown in the dialog UI.
 * - [validate], called when OK is pressed: the index of the tab to show if something is wrong (the dialog stays
 *   open then), or null.
 */
@JvmOverloads
fun propertiesDialog(title: String, id: String, actions: List<GPAction>, validationErrors: ObservableList<String>,
                     tabProviders: List<PropertiesDialogTabProvider>, setupCode: (DialogController)->Unit={},
                     validate: () -> Int? = { null }) {
  dialog(title, id) { dialogController ->
    dialogController.addStyleSheet("/biz/ganttproject/app/ErrorPane.css");
    dialogController.addStyleSheet("/biz/ganttproject/app/TabPane.css");
    dialogController.addStyleSheet("/biz/ganttproject/app/Util.css");
    dialogController.addStyleClass("dlg-lock");
    val tabbedPane = TabPane();
    tabbedPane.tabClosingPolicy = TabPane.TabClosingPolicy.UNAVAILABLE

    val errorPane = ErrorPane();

    validationErrors.subscribe {
      val errors = validationErrors
      if (errors.isEmpty()) {
        errorPane.onError(null)
      } else {
        dialogController.setButtonPaneNode(errorPane.fxNode)
        // The other problems are shown under their fields, maybe on other tabs (Ubiqam edition).
        errorPane.onError(if (errors.size == 1) errors.first()
          else PartTimeText.text("errors.more", "{0} (and {1} more)", errors.first(), errors.size - 1))

      }
    }

    tabProviders.forEach {
      it.insertTab(tabbedPane)
    }

    dialogController.setContent(tabbedPane);
    dialogController.setupButton(actions[0]);
    dialogController.setupButton(actions[1]);
    dialogController.beforeOk = {
      val tab = validate()
      if (tab != null && tab in tabbedPane.tabs.indices) {
        tabbedPane.selectionModel.select(tab)
      }
      tab == null
    }
    //dialogController.setButtonPaneNode(errorPane.fxNode);
    dialogController.setEscCloseEnabled(true)

    // This is hack for the dialogs showing Swing components. We set the background color of the dialog panes
    // to be the same as the Panel background in the current Swing LAF.
    dialogController.onShown = {
      dialogController.setSwingBackground()
      tabProviders.first().requestFocus()
      dialogController.resize()
    }

    setupCode(dialogController)
  }
}
