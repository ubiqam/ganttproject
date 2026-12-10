/*
Copyright 2017-2026 Oleg Kushnikov, Dmitry Barashev, BarD Software s.r.o
Modified by Ubiqam in 2026 (GanttProject Ubiqam edition): part-time resources (load must be 10% to 100%);
assignments applied on OK only, and checked.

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
package net.sourceforge.ganttproject.gui.resourceproperties

import biz.ganttproject.app.DraftTextCell
import biz.ganttproject.app.FXThread
import biz.ganttproject.app.afterThisEvent
import biz.ganttproject.app.errorCaption
import biz.ganttproject.app.showError
import javafx.scene.layout.Priority
import javafx.scene.layout.VBox
import biz.ganttproject.app.RootLocalizer
import net.sourceforge.ganttproject.task.PartTimeText
import net.sourceforge.ganttproject.task.PartTimeRule
import javafx.beans.property.SimpleObjectProperty
import javafx.beans.property.SimpleStringProperty
import javafx.collections.FXCollections
import javafx.collections.ObservableList
import javafx.geometry.Insets
import javafx.geometry.Pos
import javafx.scene.control.*
import javafx.scene.layout.HBox
import javafx.scene.layout.Region
import javafx.util.Callback
import net.sourceforge.ganttproject.resource.HumanResource
import net.sourceforge.ganttproject.task.ResourceAssignment
import net.sourceforge.ganttproject.task.Task
import net.sourceforge.ganttproject.task.TaskManager
import org.controlsfx.control.tableview2.TableColumn2
import org.controlsfx.control.tableview2.TableView2

/**
 * UI component in a resource properties dialog: a table with tasks assigned to
 * a resource.
 *
 * GanttProject Ubiqam edition: the assignments are edited as drafts and applied only when OK is pressed; a load
 * which is not valid or a task listed twice are shown under the table, and OK keeps the dialog open.
 */
class ResourceAssignmentsPanelFx(
  private val person: HumanResource,
  private val taskManager: TaskManager
) {
  private val tableItems: ObservableList<ResourceAssignmentRow> = FXCollections.observableArrayList()
  private val tableView = TableView2<ResourceAssignmentRow>()
  private val originals = person.assignments.toList()
  private val drafts = originals.map {
    PersonAssignmentDraft(it, it.task, PartTimeRule.formatNumber(it.load.toDouble()))
  }.toMutableList()
  private val errorCaption = errorCaption()

  /** What is wrong with the assignments, one message per problem; empty if nothing. */
  val errors: ObservableList<String> = FXCollections.observableArrayList()

  private val model = object : net.sourceforge.ganttproject.gui.TableView2TableActionsModel<ResourceAssignmentRow>(tableView) {
    override fun delete(indices: IntArray) {
      indices.filter { it < drafts.size }.map { drafts[it] }.let { drafts.removeAll(it) }
      onChanged()
    }

    override fun onAdd() {
      FXThread.runLater {
        tableView.edit(tableItems.size - 1, tableView.columns[1])
        tableView.selectionModel.select(tableItems.size - 1)
      }
    }

    override fun refreshTable() {
      val currentSelection = tableView.selectionModel.selectedIndex
      tableItems.clear()
      drafts.forEach { tableItems.add(ResourceAssignmentRow(it)) }
      // The last row is for adding new assignments
      tableItems.add(ResourceAssignmentRow(null))
      if (currentSelection != -1 && currentSelection < tableItems.size) {
        tableView.selectionModel.select(currentSelection)
      }
    }
  }

  private fun onChanged() {
    validate()
    afterThisEvent { model.refreshTable() }
  }

  private val tableAndActions =
    _root_ide_package_.net.sourceforge.ganttproject.gui.AbstractTableAndActionsComponentFx(tableView, model)

  val fxComponent: Region by lazy {
    getFxNode().also {
      model.refreshTable()
    }
  }

  private fun getFxNode(): Region {
    // TODO: restore column widths
    tableView.apply {
      isEditable = true
      items = tableItems
      selectionModel.selectionMode = SelectionMode.SINGLE

      // ID column
      val idCol = TableColumn2<ResourceAssignmentRow, String>(i18n.formatText("id")).apply {
        setCellValueFactory { SimpleStringProperty(it.value.draft?.task?.taskID?.toString() ?: "") }
        prefWidth = 50.0
        isEditable = false
      }

      // Task name column with combo box editor; only the task of a new assignment can be chosen.
      val nameCol = TableColumn2<ResourceAssignmentRow, Task?>(i18n.formatText("taskname")).apply {
        setCellValueFactory { SimpleObjectProperty(it.value.draft?.task) }
        setCellFactory { TaskComboTableCell(taskManager) }
        setOnEditCommit { event ->
          val newTask = event.newValue ?: return@setOnEditCommit
          if (event.rowValue?.draft == null) {
            drafts.add(PersonAssignmentDraft(null, newTask, "100"))
            onChanged()
          }
        }
        isEditable = true
        prefWidth = 300.0
      }

      // Unit column. The text is kept when the user leaves the cell, and checked.
      val unitCol = TableColumn2<ResourceAssignmentRow, String>(i18n.formatText("unit")).apply {
        setCellValueFactory { SimpleStringProperty(it.value.draft?.loadText ?: "") }
        setCellFactory {
          DraftTextCell<ResourceAssignmentRow>(
            save = { row, text ->
              row.draft?.takeIf { it in drafts }?.let {
                it.loadText = text
                onChanged()
              }
            },
            isInvalid = { row -> row.draft?.let { !PartTimeRule.isValidPercent(it.load) } ?: false },
            canEdit = { row -> row.draft != null }
          )
        }
        isEditable = true
        prefWidth = 80.0
      }

      columns.addAll(idCol, nameCol, unitCol)
    }

    val table = tableAndActions.fxComponent
    VBox.setVgrow(table, Priority.ALWAYS)
    return VBox(table, errorCaption).also {
      it.stylesheets.addAll(
        "/biz/ganttproject/task/TaskPropertiesDialog.css",
        "/biz/ganttproject/app/tables.css",
        "/biz/ganttproject/app/buttons.css"
      )
      it.styleClass.addAll("tab-contents", "pane-resource-assignments")
    }
  }

  /** Checks the assignments; the problems are shown under the table and listed in [errors]. True if there are none. */
  fun validate(): Boolean {
    val messages = mutableListOf<String>()
    drafts.forEach { draft ->
      if (!PartTimeRule.isValidPercent(draft.load)) {
        messages.add("${draft.task.name}: ${i18n.formatText("unit")} — ${PartTimeText.invalidPercent()}")
      }
    }
    drafts.groupBy { it.task }.filter { it.value.size > 1 }.keys.forEach {
      messages.add(PartTimeText.text("links.twice", "{0} is listed twice", it.name))
    }
    if (messages != errors) {
      errors.setAll(messages)
    }
    errorCaption.showError(messages.joinToString("\n").ifEmpty { null })
    return messages.isEmpty()
  }

  /** Applies the assignments. Called on OK. */
  fun commit() {
    val kept = drafts.mapNotNull { it.original }.toSet()
    originals.filter { it !in kept }.forEach { it.delete() }
    drafts.forEach { draft ->
      val load = (draft.load ?: 100.0).toFloat()
      val original = draft.original
      if (original != null) {
        if (original.load != load) original.load = load
      } else {
        val mutator = draft.task.assignmentCollection.createMutator()
        mutator.addAssignment(person).load = load
        mutator.commit()
      }
    }
  }

  fun requestFocus() {
    tableAndActions.requestFocus()
  }
}

// --------------------------------------------------------------------------------------------------------------------
private val i18n = RootLocalizer

/** An assignment as it will be once OK is pressed. [original] is the assignment it was made from, if any. */
private class PersonAssignmentDraft(val original: ResourceAssignment?, val task: Task, var loadText: String) {
  val load: Double? get() = loadText.trim().removeSuffix("%").trim().toDoubleOrNull()
}

/**
 * Row data class for the table. The last row, for adding an assignment, has no draft.
 */
private class ResourceAssignmentRow(val draft: PersonAssignmentDraft?)

/**
 * Custom table cell for task selection with combo box.
 */
private class TaskComboTableCell(taskManager: TaskManager) : javafx.scene.control.TableCell<ResourceAssignmentRow, Task?>() {
  private val comboBox = ComboBox<Task>()
  private val allTasks = taskManager.tasks.toList()

  init {
    comboBox.items.addAll(allTasks)
    comboBox.cellFactory = Callback { TaskListCell() }
    comboBox.buttonCell = TaskListCell()
    comboBox.maxWidth = Double.MAX_VALUE
    comboBox.setOnAction {
      if (isEditing) {
        commitEdit(comboBox.value)
      }
    }
  }

  override fun startEdit() {
    val row = tableView.items[index]
    if (row.draft != null) {
      // Original logic: NAME is not editable for existing assignments
      return
    }
    super.startEdit()
    comboBox.value = item
    graphic = comboBox
    text = null
  }

  override fun cancelEdit() {
    super.cancelEdit()
    graphic = null
    text = item?.name
  }

  override fun updateItem(item: Task?, empty: Boolean) {
    super.updateItem(item, empty)
    if (empty || item == null) {
      text = null
      graphic = null
    } else {
      if (isEditing) {
        graphic = comboBox
        text = null
      } else {
        text = item.name
        graphic = null
      }
    }
  }
}

/**
 * List cell for displaying tasks in combo box.
 */
private class TaskListCell : javafx.scene.control.ListCell<Task>() {
  override fun updateItem(item: Task?, empty: Boolean) {
    super.updateItem(item, empty)
    if (empty || item == null) {
      text = null
      graphic = null
    } else {
      val hBox = HBox(10.0).also {
        it.styleClass.add("task-cell")
      }
      val idLabel = Label(item.taskID.toString()).apply {
        prefWidth = 40.0
        alignment = Pos.CENTER_RIGHT
        style = "-fx-font-size: 90%;"
      }
      val nameLabel = Label(item.name).apply {
        val depth = item.manager.taskHierarchy.getDepth(item)
        padding = Insets(0.0, 0.0, 0.0, (depth - 1) * 10.0)
      }
      hBox.children.addAll(idLabel, nameLabel)
      graphic = hBox
      text = null
    }
  }
}
