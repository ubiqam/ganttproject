/*
Copyright 2003-2026 Dmitry Barashev, BarD Software s.r.o.
Modified by Ubiqam in 2026 (GanttProject Ubiqam edition): links applied on OK only, and checked.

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
package net.sourceforge.ganttproject.gui.taskproperties

import biz.ganttproject.app.DraftTextCell
import biz.ganttproject.app.FXThread
import biz.ganttproject.app.RootLocalizer
import biz.ganttproject.app.afterThisEvent
import biz.ganttproject.app.errorCaption
import biz.ganttproject.app.showError
import net.sourceforge.ganttproject.GPLogger
import net.sourceforge.ganttproject.task.PartTimeText
import net.sourceforge.ganttproject.task.dependency.TaskDependencyException
import javafx.scene.layout.Priority
import javafx.scene.layout.VBox
import javafx.beans.property.SimpleIntegerProperty
import javafx.beans.property.SimpleObjectProperty
import javafx.beans.property.SimpleStringProperty
import javafx.collections.FXCollections
import javafx.collections.ObservableList
import javafx.geometry.Insets
import javafx.geometry.Pos
import javafx.scene.control.*
import javafx.scene.control.cell.ChoiceBoxTableCell
import javafx.scene.layout.HBox
import javafx.scene.layout.Region
import javafx.util.Callback
import javafx.util.StringConverter
import net.sourceforge.ganttproject.gui.AbstractTableAndActionsComponentFx
import net.sourceforge.ganttproject.gui.TableActionsModel
import net.sourceforge.ganttproject.gui.TableView2TableActionsModel
import net.sourceforge.ganttproject.task.Task
import net.sourceforge.ganttproject.task.dependency.TaskDependency
import net.sourceforge.ganttproject.task.dependency.TaskDependencyConstraint
import net.sourceforge.ganttproject.task.dependency.constraint.FinishFinishConstraintImpl
import net.sourceforge.ganttproject.task.dependency.constraint.FinishStartConstraintImpl
import net.sourceforge.ganttproject.task.dependency.constraint.StartFinishConstraintImpl
import net.sourceforge.ganttproject.task.dependency.constraint.StartStartConstraintImpl
import org.controlsfx.control.tableview2.TableColumn2
import org.controlsfx.control.tableview2.TableView2

/**
 * This class represents a JavaFX panel for managing task dependencies.
 *
 * GanttProject Ubiqam edition: the links are edited as drafts and applied only when OK is pressed (Cancel leaves
 * them as they were); a lag which is not a whole number, a predecessor listed twice or one which would make a loop
 * are shown under the table, and OK keeps the dialog open.
 */
class TaskDependenciesPanelFx(private val task: Task) {
  private val originals = task.dependenciesAsDependant.toArray().toList()
  private val drafts = originals.map {
    LinkDraft(it, it.dependee, it.constraint, it.difference.toString(), it.hardness)
  }.toMutableList()
  private val tableItems: ObservableList<DependencyRow> = FXCollections.observableArrayList()
  private val tableView = TableView2<DependencyRow>()
  private val errorCaption = errorCaption()

  /** What is wrong with the links, one message per problem; empty if nothing. */
  val errors: ObservableList<String> = FXCollections.observableArrayList()

  private val model = object : TableView2TableActionsModel<DependencyRow>(tableView) {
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
      val currentSelection = selectedRow
      tableItems.clear()
      drafts.forEach { tableItems.add(DependencyRow(it)) }
      // The last row is for adding new dependencies
      tableItems.add(DependencyRow(null))
      selectedRow = currentSelection
    }
  }

  val title: String = i18n.formatText("predecessors")
  private val tableAndActions = AbstractTableAndActionsComponentFx(tableView, model)

  val fxComponent by lazy {
    getFxNode().also {
      model.refreshTable()
    }
  }

  private var selectedIndices = FXCollections.emptyObservableList<Int>()
  private var selectedRow: Int
    set(value) {
      selectRow(value)
    }
    get() = selectedIndices.firstOrNull() ?: -1
  private var selectRow: (Int) -> Unit = {}

  /** Called when a link is added, removed or changed. */
  var onLinksChanged: () -> Unit = {}

  private fun onChanged() {
    validate()
    afterThisEvent { model.refreshTable() }
    onLinksChanged()
  }

  private fun getFxNode(): Region  {
    tableView.apply {
      isEditable = true
      items = tableItems
      selectionModel.selectionMode = SelectionMode.SINGLE
      selectedIndices = selectionModel.selectedIndices
      selectRow = { selectionModel.select(it) }

      // This column shows the predecessor task ID
      val idCol = TableColumn2<DependencyRow, Number>(i18n.formatText("id")).apply {
        setCellValueFactory { SimpleIntegerProperty(it.value.draft?.predecessor?.taskID ?: 0) }
        prefWidth = 50.0
        isEditable = false
      }

      // This column displays the predecessor task name. It is editable. When editing, it uses a dropdown editor
      // with the element consisting of task ID and name.
      val nameCol = TableColumn2<DependencyRow, DependencyTableModel.TaskComboItem>(i18n.formatText("taskname")).apply {
        setCellValueFactory { SimpleObjectProperty(it.value.draft?.predecessor?.let { DependencyTableModel.TaskComboItem(it) }) }
        setCellFactory { TaskComboTableCell(task) }
        setOnEditCommit { event ->
          val newTask = event.newValue?.myTask ?: return@setOnEditCommit
          val draft = event.rowValue?.draft
          if (draft == null) {
            drafts.add(LinkDraft(null, newTask, FinishStartConstraintImpl(), "0",
              TaskDependency.Hardness.parse(task.manager.dependencyHardnessOption.value)))
          } else {
            draft.predecessor = newTask
          }
          onChanged()
        }
        isEditable = true
        prefWidth = 250.0
      }

      val typeStringConverter = object : StringConverter<TaskDependencyConstraint>() {
        override fun toString(obj: TaskDependencyConstraint?): String = obj?.name ?: ""
        override fun fromString(value: String?): TaskDependencyConstraint? {
          return constraints.find { it.name == value }
        }
      }
      // This column shows a dependency constraint. It is editable, with a dropdown editor for constraint selection.
      val typeCol = TableColumn2<DependencyRow, TaskDependencyConstraint>(i18n.formatText("type")).apply {
        setCellValueFactory { SimpleObjectProperty(it.value.draft?.constraint) }
        cellFactory = ChoiceBoxTableCell.forTableColumn(
          typeStringConverter,
          FXCollections.observableArrayList(constraints)
        )
        setOnEditCommit { event ->
          val draft = event.rowValue?.draft ?: return@setOnEditCommit
          event.newValue?.let { draft.constraint = it }
          onChanged()
        }
        isEditable = true
        prefWidth = 150.0
      }

      // This column shows a dependency lag. The text is kept when the user leaves the cell, and checked.
      val lagCol = TableColumn2<DependencyRow, String>(i18n.formatText("delay")).apply {
        setCellValueFactory { SimpleStringProperty(it.value.draft?.lagText ?: "") }
        setCellFactory {
          DraftTextCell<DependencyRow>(
            save = { row, text ->
              row.draft?.takeIf { it in drafts }?.let {
                it.lagText = text
                onChanged()
              }
            },
            isInvalid = { row -> row.draft?.let { it.lag == null } ?: false },
            canEdit = { row -> row.draft != null }
          )
        }
        isEditable = true
        prefWidth = 80.0
      }

      // This column shows a dependency hardness. It is editable, with a dropdown editor for hardness selection.
      val hardnessCol = TableColumn2<DependencyRow, TaskDependency.Hardness>(i18n.formatText("hardness")).apply {
        setCellValueFactory { SimpleObjectProperty(it.value.draft?.hardness) }
        cellFactory = ChoiceBoxTableCell.forTableColumn(
          TaskDependency.Hardness.RUBBER,
          TaskDependency.Hardness.STRONG
        )
        setOnEditCommit { event ->
          val draft = event.rowValue?.draft ?: return@setOnEditCommit
          event.newValue?.let { draft.hardness = it }
          onChanged()
        }
        isEditable = true
        prefWidth = 100.0
      }

      columns.addAll(idCol, nameCol, typeCol, lagCol, hardnessCol)
    }
    val table = tableAndActions.fxComponent
    VBox.setVgrow(table, Priority.ALWAYS)
    return VBox(table, errorCaption).also {
      it.stylesheets.addAll(
        "/biz/ganttproject/task/TaskPropertiesDialog.css",
        "/biz/ganttproject/app/tables.css",
        "/biz/ganttproject/app/buttons.css"
      )
      it.styleClass.addAll("tab-contents", "pane-task-dependencies")
    }
  }

  /** Checks the links; the problems are shown under the table and listed in [errors]. True if there are none. */
  fun validate(): Boolean {
    val messages = mutableListOf<String>()
    drafts.forEach { draft ->
      if (draft.lag == null) {
        messages.add(PartTimeText.text("links.lag.invalid", "{0}: the lag must be a whole number of days",
          draft.predecessor.name))
      }
    }
    drafts.groupBy { it.predecessor }.filter { it.value.size > 1 }.keys.forEach {
      messages.add(PartTimeText.text("links.twice", "{0} is listed twice", it.name))
    }
    val collection = task.manager.dependencyCollection
    drafts.filter { draft -> originals.none { it.dependee == draft.predecessor } }.forEach { draft ->
      if (!collection.canCreateDependency(task, draft.predecessor)) {
        messages.add(PartTimeText.text("links.loop", "{0} can''t come before this task: it comes after it already",
          draft.predecessor.name))
      }
    }
    if (messages != errors) {
      errors.setAll(messages)
    }
    errorCaption.showError(messages.joinToString("\n").ifEmpty { null })
    return messages.isEmpty()
  }

  /** The links as they will be once OK is pressed. A lag which is not valid counts as 0. */
  fun pendingLinks(): List<PendingLink> = drafts.map {
    PendingLink(it.predecessor, it.constraint.type, it.lag ?: 0, it.hardness)
  }

  /** True if the links were changed in this tab. */
  fun isChanged(): Boolean = drafts.size != originals.size || drafts.any { draft ->
    val original = draft.original
    original == null || original.dependee != draft.predecessor || original.constraint.type != draft.constraint.type ||
      original.difference != draft.lag || original.hardness != draft.hardness
  }

  /** Applies the links. Called on OK, once the task itself is saved. */
  fun commit() {
    if (!isChanged()) return
    val collection = task.manager.dependencyCollection
    val kept = drafts.mapNotNull { draft -> draft.original?.takeIf { it.dependee == draft.predecessor } }.toSet()
    originals.filter { it !in kept }.forEach { it.delete() }
    // New links are added together, each with its lag already set: a link added with no lag would move the task
    // before its lag is set.
    val mutator = collection.createMutator()
    drafts.forEach { draft ->
      val lag = draft.lag ?: 0
      val original = draft.original?.takeIf { it in kept }
      try {
        if (original != null) {
          if (original.hardness != draft.hardness) original.hardness = draft.hardness
          if (original.difference != lag) original.difference = lag
          if (original.constraint.type != draft.constraint.type) {
            original.constraint = TaskDependencyConstraint.Util.copyConstraint(draft.constraint)
          }
        } else {
          val dependency = mutator.createDependency(task, draft.predecessor,
            TaskDependencyConstraint.Util.copyConstraint(draft.constraint), draft.hardness)
          if (lag != 0) dependency.difference = lag
        }
      } catch (e: TaskDependencyException) {
        GPLogger.log(e)
      }
    }
    mutator.commit()
  }

  fun requestFocus() {
    tableAndActions.requestFocus()
  }
}

// --------------------------------------------------------------------------------------------------------------------
private val constraints = listOf<TaskDependencyConstraint>(
  FinishStartConstraintImpl(), FinishFinishConstraintImpl(),
  StartFinishConstraintImpl(), StartStartConstraintImpl()
)
private val i18n = RootLocalizer

// --------------------------------------------------------------------------------------------------------------------

/** A link as it will be once OK is pressed. [original] is the link it was made from, if any. */
private class LinkDraft(
  val original: TaskDependency?,
  var predecessor: Task,
  var constraint: TaskDependencyConstraint,
  var lagText: String,
  var hardness: TaskDependency.Hardness
) {
  val lag: Int? get() = lagText.trim().toIntOrNull()
}

/** A row of the table. The last row, for adding a link, has no draft. */
private class DependencyRow(val draft: LinkDraft?)

/**
 * This class represents a table cell for displaying and editing task dependencies in a combo box.
 * It provides a dropdown editor for selecting predecessor tasks.
 */
private class TaskComboTableCell(task: Task) : TableCell<DependencyRow, DependencyTableModel.TaskComboItem>() {
  private val comboBox = ComboBox<DependencyTableModel.TaskComboItem>()
  private val predecessorCandidates = task.manager.algorithmCollection.findPossibleDependeesAlgorithm.run(task)

  init {
    comboBox.items.addAll(predecessorCandidates.map { DependencyTableModel.TaskComboItem(it) })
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
    super.startEdit()
    comboBox.value = item
    graphic = comboBox
    text = null
  }

  override fun cancelEdit() {
    super.cancelEdit()
    graphic = null
    text = item?.toString()
  }

  override fun updateItem(item: DependencyTableModel.TaskComboItem?, empty: Boolean) {
    super.updateItem(item, empty)
    if (empty || item == null) {
      text = null
      graphic = null
    } else {
      if (isEditing) {
        graphic = comboBox
        text = null
      } else {
        text = item.toString()
        graphic = null
      }
    }
  }
}

/**
 * This class represents a list cell for displaying and editing task dependencies in a combo box.
 * It provides a visual representation of a task with its ID and name, and is used within a dropdown editor.
 */
private class TaskListCell : ListCell<DependencyTableModel.TaskComboItem>() {
  override fun updateItem(item: DependencyTableModel.TaskComboItem?, empty: Boolean) {
    super.updateItem(item, empty)
    if (empty || item == null) {
      text = null
      graphic = null
    } else {
      val hBox = HBox(10.0).also {
        it.styleClass.add("predecessor-cell")
      }
      val idLabel = Label(item.myTask.taskID.toString()).apply {
        prefWidth = 30.0
        alignment = Pos.CENTER_RIGHT
        style = "-fx-font-size: 90%;"
      }
      val nameLabel = Label(item.myTask.name).apply {
        val depth = item.myTask.manager.taskHierarchy.getDepth(item.myTask)
        padding = Insets(0.0, 0.0, 0.0, (depth - 1) * 10.0)
      }
      hBox.children.addAll(idLabel, nameLabel)
      graphic = hBox
      text = null
    }
  }
}

