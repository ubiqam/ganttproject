/*
Copyright 2003-2026 Dmitry Barashev, BarD Software s.r.o.
Modified by Ubiqam in 2026 (GanttProject Ubiqam edition): part-time resources (pace, load must be 10% to 100%);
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
package net.sourceforge.ganttproject.gui.taskproperties

import biz.ganttproject.app.DraftTextCell
import biz.ganttproject.app.FXThread
import biz.ganttproject.app.afterThisEvent
import biz.ganttproject.app.errorCaption
import biz.ganttproject.app.showError
import javafx.collections.MapChangeListener
import javafx.scene.layout.Priority
import javafx.scene.layout.VBox
import biz.ganttproject.app.PropertyPane
import biz.ganttproject.app.PropertyPaneBuilderImpl
import biz.ganttproject.app.RootLocalizer
import biz.ganttproject.core.option.ObservableBoolean
import biz.ganttproject.core.option.ObservableMoney
import javafx.beans.property.SimpleBooleanProperty
import javafx.beans.property.SimpleObjectProperty
import javafx.beans.property.SimpleStringProperty
import javafx.collections.FXCollections
import javafx.collections.ObservableList
import javafx.scene.Node
import javafx.scene.control.*
import javafx.scene.control.cell.CheckBoxTableCell
import javafx.scene.control.cell.ChoiceBoxTableCell
import javafx.scene.layout.BorderPane
import javafx.scene.layout.Region
import javafx.util.Callback
import javafx.util.StringConverter
import net.sourceforge.ganttproject.gui.AbstractTableAndActionsComponentFx
import net.sourceforge.ganttproject.gui.TableView2TableActionsModel
import net.sourceforge.ganttproject.resource.HumanResource
import net.sourceforge.ganttproject.resource.HumanResourceManager
import net.sourceforge.ganttproject.roles.Role
import net.sourceforge.ganttproject.roles.RoleManager
import net.sourceforge.ganttproject.task.CostStub
import net.sourceforge.ganttproject.task.ResourceAssignment
import net.sourceforge.ganttproject.task.PartTimeText
import net.sourceforge.ganttproject.task.PartTimeRule
import net.sourceforge.ganttproject.task.Task
import net.sourceforge.ganttproject.task.TaskMutator
import org.controlsfx.control.tableview2.TableColumn2
import org.controlsfx.control.tableview2.TableView2
import java.math.BigDecimal

/**
 * JavaFX panel for managing task resource assignments.
 *
 * GanttProject Ubiqam edition: the assignments are edited as drafts and applied only when OK is pressed (Cancel
 * leaves them as they were); a load which is not valid or a person listed twice are shown under the table, and OK
 * keeps the dialog open.
 */
class TaskResourcesPanel(
  private val task: Task,
  private val hrManager: HumanResourceManager,
  private val roleManager: RoleManager
) {
  private val tableItems: ObservableList<ResourceAssignmentRow> = FXCollections.observableArrayList()
  private val tableView = TableView2<ResourceAssignmentRow>()
  private val originals = task.assignmentCollection.assignments.toList()
  private val drafts = originals.map {
    AssignmentDraft(it, it.resource, PartTimeRule.formatNumber(it.load.toDouble()), it.isCoordinator, it.roleForAssignment)
  }.toMutableList()
  private val errorCaption = errorCaption()

  /** What is wrong with the assignments, one message per problem; empty if nothing. */
  val errors: ObservableList<String> = FXCollections.observableArrayList()

  /** The people as edited in this tab, with their loads in percent (null if not valid). */
  val pendingLoads: List<Pair<HumanResource, Double?>> get() = drafts.map { it.resource to it.load }

  /** Called when people or loads are changed in this tab. */
  var onAssignmentsChanged: () -> Unit = {}

  private val model = object : TableView2TableActionsModel<ResourceAssignmentRow>(tableView) {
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
      drafts.forEach { tableItems.add(ResourceAssignmentRow(it)) }
      // The last row is for adding new assignments
      tableItems.add(ResourceAssignmentRow(null))
      selectedRow = currentSelection
    }
  }

  private fun onChanged() {
    validate()
    afterThisEvent { model.refreshTable() }
    onAssignmentsChanged()
  }

  private val costIsCalculated = ObservableBoolean("option.taskProperties.cost.calculated.label", task.cost.isCalculated)
  private val costValue = ObservableMoney("option.taskProperties.cost.value", task.cost.value)
  private var costErrors: Map<*, String> = emptyMap<Any, String>()

  val title: String = i18n.formatText("human")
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

  private fun getFxNode(): Node {
    tableView.apply {
      isEditable = true
      items = tableItems
      selectionModel.selectionMode = SelectionMode.SINGLE
      selectedIndices = selectionModel.selectedIndices
      selectRow = { selectionModel.select(it) }

      // ID column
      val idCol = TableColumn2<ResourceAssignmentRow, String>(i18n.formatText("id")).apply {
        setCellValueFactory { SimpleStringProperty(it.value.draft?.resource?.id?.toString() ?: "") }
        prefWidth = 50.0
        isEditable = false
      }

      // Resource name column with combo box editor
      val nameCol = TableColumn2<ResourceAssignmentRow, HumanResource?>(i18n.formatText("resourcename")).apply {
        setCellValueFactory { SimpleObjectProperty(it.value.draft?.resource) }
        setCellFactory { ResourceComboTableCell(hrManager) }
        setOnEditCommit { event ->
          val newResource = event.newValue ?: return@setOnEditCommit
          val draft = event.rowValue?.draft
          if (draft == null) {
            drafts.add(AssignmentDraft(null, newResource, "100", drafts.isEmpty(), newResource.role))
          } else {
            draft.resource = newResource
          }
          onChanged()
        }
        isEditable = true
        prefWidth = 200.0
      }

      // Load/Unit column. The text is kept when the user leaves the cell, and checked.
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

      // Coordinator column. The check box is bound to the value which the cell value factory
      // returns, so that value has to be the one which writes into the draft.
      val coordinatorCol = TableColumn2<ResourceAssignmentRow, Boolean>(i18n.formatText("coordinator")).apply {
        setCellValueFactory { row ->
          val draft = row.value.draft
          SimpleBooleanProperty(draft?.isCoordinator ?: false).also { property ->
            property.addListener { _, _, isCoordinator -> draft?.isCoordinator = isCoordinator }
          }
        }
        cellFactory = CheckBoxTableCell.forTableColumn(this)
        isEditable = true
        prefWidth = 100.0
      }

      // Role column
      val roleStringConverter: StringConverter<Role> = object : StringConverter<Role>() {
        override fun toString(role: Role?): String = role?.name ?: ""
        override fun fromString(value: String?): Role? {
          return roleManager.enabledRoles.find { it.name == value }
        }
      }
      val roleCol = TableColumn2<ResourceAssignmentRow, Role>(i18n.formatText("role")).apply {
        setCellValueFactory { SimpleObjectProperty(it.value.draft?.role) }
        cellFactory = ChoiceBoxTableCell.forTableColumn(
          roleStringConverter,
          FXCollections.observableArrayList(roleManager.enabledRoles.toList())
        )
        setOnEditCommit { event ->
          val draft = event.rowValue?.draft ?: return@setOnEditCommit
          event.newValue?.let { draft.role = it }
          onChanged()
        }
        isEditable = true
        prefWidth = 150.0
      }

      columns.addAll(idCol, nameCol, unitCol, coordinatorCol, roleCol)
    }

    val tableComponent = tableAndActions.fxComponent
    VBox.setVgrow(tableComponent, Priority.ALWAYS)
    return BorderPane().apply {
      stylesheets.add("/biz/ganttproject/task/TaskPropertiesDialog.css")
      stylesheets.add("/biz/ganttproject/app/tables.css")
      stylesheets.add("/biz/ganttproject/app/buttons.css")
      styleClass.addAll("tab-contents", "pane-task-resources")
      center = VBox(tableComponent, errorCaption)
      right = createCostPanel()
    }
  }

  private fun createCostPanel(): Region {
    val propertyPane = PropertyPane()
    val builder = PropertyPaneBuilderImpl(i18n, propertyPane)
    val radioUi = builder.createRadioButtonOptionEditor(costIsCalculated, null)
    propertyPane.add(radioUi.yesButton, 0, 1)
    propertyPane.add(radioUi.noButton, 0, 2)
    costIsCalculated.value = task.cost.isCalculated
    costValue.setWritable(!costIsCalculated.value)

    costIsCalculated.addWatcher {
      costValue.setWritable(!costIsCalculated.value)
      costValue.value = task.cost.value
    }

    // Title
    propertyPane.add(Label(i18n.formatText("optionGroup.task.cost.label")).apply {
      styleClass.add("section-title")
    }, 0, 0, 2, 1)

    // Calculated cost radio button
    val calculatedValueLabel = Label(task.cost.calculatedValue.toPlainString())
    propertyPane.add(calculatedValueLabel, 1, 1)
    builder.createMoneyOptionEditor(costValue).also { propertyPane.add(it, 1, 2) }
    costErrors = builder.validationErrors
    builder.validationErrors.addListener(MapChangeListener { validate() })

    return propertyPane
  }

  /** Checks the assignments; the problems are shown under the table and listed in [errors]. True if there are none. */
  fun validate(): Boolean {
    val messages = mutableListOf<String>()
    drafts.forEach { draft ->
      if (!PartTimeRule.isValidPercent(draft.load)) {
        messages.add("${draft.resource.name}: ${i18n.formatText("unit")} — ${PartTimeText.invalidPercent()}")
      }
    }
    drafts.groupBy { it.resource }.filter { it.value.size > 1 }.keys.forEach {
      messages.add(PartTimeText.text("links.twice", "{0} is listed twice", it.name))
    }
    if (!costIsCalculated.value) {
      costErrors.values.forEach { messages.add("${i18n.formatText("optionGroup.task.cost.label")}: $it") }
    }
    if (messages != errors) {
      errors.setAll(messages)
    }
    errorCaption.showError(messages.joinToString("\n").ifEmpty { null })
    return messages.isEmpty()
  }

  private fun isChanged(): Boolean = drafts.size != originals.size || drafts.any { draft ->
    val original = draft.original
    original == null || original.resource != draft.resource || !PartTimeRule.sameNumber(original.load.toDouble(), draft.load) ||
      original.isCoordinator != draft.isCoordinator || original.roleForAssignment != draft.role
  }

  /** Sets the cost of the task. Called on OK, with the task's mutator. */
  fun commit(mutator: TaskMutator) {
    val cost = if (costIsCalculated.value) {
      CostStub(BigDecimal.ZERO, true)
    } else {
      CostStub(costValue.value, false)
    }
    mutator.setCost(cost)
  }

  /** Applies the assignments. Called on OK, once the task itself is saved. */
  fun commitAssignments() {
    if (!isChanged()) return
    val kept = drafts.mapNotNull { draft -> draft.original?.takeIf { it.resource == draft.resource } }.toSet()
    originals.filter { it !in kept }.forEach { it.delete() }
    val mutator = task.assignmentCollection.createMutator()
    drafts.forEach { draft ->
      val assignment = draft.original?.takeIf { it in kept } ?: mutator.addAssignment(draft.resource)
      val load = (draft.load ?: 100.0).toFloat()
      if (assignment.load != load) assignment.load = load
      if (assignment.isCoordinator != draft.isCoordinator) assignment.isCoordinator = draft.isCoordinator
      draft.role?.let { if (assignment.roleForAssignment != it) assignment.roleForAssignment = it }
    }
    mutator.commit()
  }

  fun requestFocus() {
    selectedRow = 0
  }
}

// --------------------------------------------------------------------------------------------------------------------
private val i18n = RootLocalizer

/** An assignment as it will be once OK is pressed. [original] is the assignment it was made from, if any. */
private class AssignmentDraft(
  val original: ResourceAssignment?,
  var resource: HumanResource,
  var loadText: String,
  var isCoordinator: Boolean,
  var role: Role?
) {
  val load: Double? get() = loadText.trim().removeSuffix("%").trim().toDoubleOrNull()
}

/**
 * Row data class for the table. The last row, for adding an assignment, has no draft.
 */
private class ResourceAssignmentRow(val draft: AssignmentDraft?)

/**
 * Custom table cell for resource selection with combo box.
 */
private class ResourceComboTableCell(hrManager: HumanResourceManager) :
  TableCell<ResourceAssignmentRow, HumanResource?>() {

  private val comboBox = ComboBox<HumanResource>()
  private val resources = hrManager.resources.toList()

  init {
    comboBox.items.addAll(resources)
    comboBox.cellFactory = Callback { ResourceListCell() }
    comboBox.buttonCell = ResourceListCell()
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
    text = item?.name
  }

  override fun updateItem(item: HumanResource?, empty: Boolean) {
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
 * List cell for displaying resources in combo box.
 */
private class ResourceListCell : ListCell<HumanResource>() {
  override fun updateItem(item: HumanResource?, empty: Boolean) {
    super.updateItem(item, empty)
    if (empty || item == null) {
      text = null
      graphic = null
    } else {
      text = item.name
    }
  }
}
