/*
Copyright 2003-2024 Dmitry Barashev, BarD Software s.r.o.
Modified by Ubiqam in 2026 (GanttProject Ubiqam edition): part-time resources (availability must be 10% to 100%);
values kept when the user leaves a cell, checked on OK, only changed values saved; some columns hidden.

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

import biz.ganttproject.FXUtil
import biz.ganttproject.app.DraftTextCell
import biz.ganttproject.app.RootLocalizer
import biz.ganttproject.app.afterThisEvent
import biz.ganttproject.app.errorCaption
import biz.ganttproject.app.showError
import biz.ganttproject.customproperty.PropertyTypeEncoder
import biz.ganttproject.core.table.ColumnList
import biz.ganttproject.createButton
import biz.ganttproject.customproperty.CustomColumnsException
import biz.ganttproject.customproperty.CustomPropertyClass
import biz.ganttproject.customproperty.CustomPropertyDefinition
import biz.ganttproject.customproperty.CustomPropertyEvent
import biz.ganttproject.customproperty.CustomPropertyHolder
import biz.ganttproject.customproperty.CustomPropertyListener
import biz.ganttproject.customproperty.CustomPropertyManager
import biz.ganttproject.ganttview.showResourceColumnManager
import biz.ganttproject.ganttview.showTaskColumnManager
import biz.ganttproject.lib.fx.vbox
import javafx.beans.property.BooleanProperty
import javafx.beans.property.SimpleBooleanProperty
import javafx.beans.property.SimpleStringProperty
import javafx.beans.property.StringProperty
import javafx.beans.value.ObservableValue
import javafx.collections.FXCollections
import javafx.collections.ObservableList
import javafx.embed.swing.JFXPanel
import javafx.event.EventHandler
import javafx.geometry.Pos
import javafx.scene.Scene
import javafx.scene.control.ContentDisplay
import javafx.scene.control.Label
import javafx.scene.control.SelectionMode
import javafx.scene.control.TableCell
import javafx.scene.control.TableColumn
import javafx.scene.control.TableColumn.CellDataFeatures
import javafx.scene.control.cell.TextFieldTableCell
import javafx.scene.layout.BorderPane
import javafx.scene.layout.HBox
import javafx.scene.layout.Pane
import javafx.scene.layout.Priority
import javafx.util.Callback
import javafx.util.converter.DefaultStringConverter
import net.sourceforge.ganttproject.action.GPAction
import net.sourceforge.ganttproject.language.GanttLanguage
import net.sourceforge.ganttproject.storage.ProjectDatabase
import net.sourceforge.ganttproject.task.PartTimeText
import net.sourceforge.ganttproject.task.PartTimeScheduler
import net.sourceforge.ganttproject.undo.GPUndoManager
import org.controlsfx.control.tableview2.TableColumn2
import org.controlsfx.control.tableview2.TableView2
import javax.swing.JComponent

/**
 * This class implements a UI component for editing custom properties.
 * Columns for which [isHidden] is true are not shown, and their values are left as they are.
 *
 * @author dbarashev (Dmitry Barashev)
 */
class CustomColumnsPanel @JvmOverloads constructor(
  private val manager: CustomPropertyManager,
  private val myProjectDatabase: ProjectDatabase,
  private val myType: Type,
  private val myUndoManager: GPUndoManager,
  customPropertyHolder: CustomPropertyHolder,
  tableHeaderFacade: ColumnList,
  private val isHidden: (CustomPropertyDefinition) -> Boolean = { false }
) {

  enum class Type {
    TASK, RESOURCE
  }

  private val myHolder: CustomPropertyHolder = customPropertyHolder
  private val tableItems: ObservableList<TableViewRow> = FXCollections.observableArrayList()
  // The values as they were when the dialog opened, and as typed since: only typed values are saved.
  private val originalValues = mutableMapOf<CustomPropertyDefinition, String>()
  private val typedValues = mutableMapOf<CustomPropertyDefinition, String>()
  private val errorCaption = errorCaption()
  private var table: TableView2<TableViewRow>? = null

  /** What is wrong with the values, one message per problem; empty if nothing. */
  val errors: ObservableList<String> = FXCollections.observableArrayList()
  private val customPropertyListener = object : CustomPropertyListener {
    override fun customPropertyChange(event: CustomPropertyEvent) {
      createTableRows()
    }
  }.also(manager::addListener)

  private val myTableHeaderFacade: ColumnList = tableHeaderFacade

  private val actionShowManager = GPAction.create("columns.manage.label") {
      when (myType) {
        Type.TASK -> showTaskColumnManager(
          myTableHeaderFacade,
          manager,
          myUndoManager,
          myProjectDatabase
        )

        Type.RESOURCE -> showResourceColumnManager(
          myTableHeaderFacade,
          manager,
          myUndoManager,
          myProjectDatabase
        )
      }
  }.also {
    it.putValue(GPAction.TEXT_DISPLAY, ContentDisplay.TEXT_ONLY)
  }

  private fun createTableRows() {
    tableItems.clear()
    tableItems.addAll(
      manager.definitions.filter { !isHidden(it) }.map { def ->
        val currentValue = myHolder.customProperties.find { it.definition == def }?.valueAsString ?: ""
        originalValues.putIfAbsent(def, currentValue)
        TableViewRow(
          SimpleStringProperty(def.name),
          SimpleStringProperty(typedValues[def] ?: originalValues[def] ?: currentValue),
          SimpleBooleanProperty(def.calculationMethod != null),
          def
        )
      }.sortedWith { o1, o2 ->
        var result: Int = o1.def.isCalculated().compareTo(o2.def.isCalculated())
        if (result == 0) {
          result = o1.def.name.compareTo(o2.def.name)
        }
        result
      }
    )
  }

  val title = RootLocalizer.formatText("customColumns")
  fun getFxNode() = BorderPane().apply {
    createTableRows()
    stylesheets.add("/biz/ganttproject/task/TaskPropertiesDialog.css")
    stylesheets.add("/biz/ganttproject/app/tables.css")
    stylesheets.add("/biz/ganttproject/app/buttons.css")
    styleClass.addAll("tab-contents", "pane-custom-columns")
    this.top = vbox {
      add(HBox().also {
        it.children.add(createButton(actionShowManager, onlyIcon = false).also { btn ->
          btn.styleClass.addAll("btn", "btn-regular", "secondary", "small")
        })
      })
      add(HBox().also {
        it.styleClass.add("medskip")
      })
    }
    this.bottom = errorCaption
    this.center = TableView2<TableViewRow>().also { table ->
      this@CustomColumnsPanel.table = table
      table.placeholder = vbox {
        addClasses("placeholder")
        add(Pane(), Pos.CENTER, Priority.ALWAYS)
        add(Label().also {
          it.text = RootLocalizer.formatText("option.taskProperties.customColumn.placeholder.label")
        }, Pos.CENTER)
        add(createButton(actionShowManager, onlyIcon = false).also { btn ->
          btn.styleClass.addAll("btn", "btn-attention", "secondary")
        }, Pos.CENTER)
        add(Pane(), Pos.CENTER, Priority.ALWAYS)
      }
      table.isEditable = true
      val nameColumn = TableColumn2<TableViewRow, String>(GanttLanguage.getInstance().getText("name")).also {
        it.cellValueFactory = object : Callback<CellDataFeatures<TableViewRow, String>, ObservableValue<String>> {
          override fun call(param: CellDataFeatures<TableViewRow, String>): ObservableValue<String> {
            return param.value.name
          }
        }
        it.cellFactory = createCellFactory {
          false to (it.def.calculationMethod != null)
        }
        it.isResizable = true
      }
      val valueColumn = TableColumn2<TableViewRow, String>(GanttLanguage.getInstance().getText("value")).also {
        it.cellValueFactory = object : Callback<CellDataFeatures<TableViewRow, String>, ObservableValue<String>> {
          override fun call(param: CellDataFeatures<TableViewRow, String>): ObservableValue<String> {
            return param.value.value
          }
        }
        // The text is kept when the user leaves the cell, and checked; a calculated value can't be edited.
        it.cellFactory = Callback {
          object : DraftTextCell<TableViewRow>(
            save = { row, text ->
              row.value.set(text)
              typedValues[row.def] = text
              validate()
              afterThisEvent { table.refresh() }
            },
            isInvalid = { row -> errorOf(row.def, row.value.get()) != null },
            canEdit = { row -> row.def.calculationMethod == null }
          ) {
            override fun updateItem(item: String?, empty: Boolean) {
              super.updateItem(item, empty)
              isDisable = tableRow?.item?.def?.calculationMethod != null
            }
          }
        }

        it.isResizable = true
        it.isEditable = true
      }

      table.columns.setAll(listOf(nameColumn, valueColumn))
      table.selectionModel.selectionMode = SelectionMode.SINGLE
      table.items = tableItems
      table.widthProperty().addListener { _, oldValue, newValue ->
        if (oldValue == 0.0 && newValue != 0.0) {
          nameColumn.prefWidth = newValue.toDouble()/2.0
          valueColumn.prefWidth= newValue.toDouble()/2.0
        }
      }
    }
  }

  private fun createCellFactory(isEditable: (TableViewRow)-> Pair<Boolean, Boolean>): ValueCellFactory {
    return object : ValueCellFactory {
      override fun call(param: TableColumn<TableViewRow, String>?): TableCell<TableViewRow, String>? {
        val result = object : TextFieldTableCell<TableViewRow, String>(DefaultStringConverter()) {
          override fun updateItem(item: String?, empty: Boolean) {
            super.updateItem(item, empty)
            val isEditable = this.tableRow?.item?.let(isEditable) ?: (false to false)
            this.isEditable = isEditable.first
            this.isDisable = isEditable.second
          }
        }
        return result
      }
    }
  }

  fun getComponent(): JComponent {
    return JFXPanel().also { jfxPanel ->
      FXUtil.run {
        jfxPanel.scene = Scene(getFxNode())
      }
    }
  }

  /** What is wrong with [text] as a value of the column [def], or null. */
  private fun errorOf(def: CustomPropertyDefinition, text: String?): String? {
    val value = text?.trim() ?: ""
    // Part-time resources (Ubiqam edition): availability must be at least 10% and at most 100%.
    if (myType == Type.RESOURCE && !PartTimeScheduler.isAllowedResourceValue(def, value)) {
      return "${def.name}: ${PartTimeText.invalidPercent()}"
    }
    if (value.isEmpty() || def.propertyClass == CustomPropertyClass.TEXT) return null
    val parsed = PropertyTypeEncoder.decodeTypeAndDefaultValue(def.typeAsString, value).defaultValue
    return if (parsed == null) {
      PartTimeText.text("customColumn.invalid", "{0}: not a valid value of type {1}", def.name,
        getCustomPropertyClassDisplayName(def.propertyClass) ?: def.typeAsString)
    } else null
  }

  /** Checks the typed values; the problems are shown under the table and listed in [errors]. True if none. */
  fun validate(): Boolean {
    val messages = tableItems.filter { it.def in typedValues }.mapNotNull { errorOf(it.def, it.value.get()) }
    if (messages != errors) {
      errors.setAll(messages)
    }
    errorCaption.showError(messages.joinToString("\n").ifEmpty { null })
    return messages.isEmpty()
  }

  fun save(mutator: (CustomPropertyHolder)->Unit) {
//    CommonPanel.saveColumnWidths(myTable, ourColumnWidth)
    manager.removeListener(customPropertyListener)
    // Only the values the user typed are saved: the others are left exactly as they are.
    tableItems.forEach {
      if (it.def.calculationMethod == null && it.def in typedValues && it.value.get() != originalValues[it.def]) {
        myHolder.addCustomProperty(it.def, it.value.get())
      }
    }

    try {
      mutator(myHolder)
    } catch (e: CustomColumnsException) {
      throw RuntimeException(e)
    }
  }

  fun cancel() {
    manager.removeListener(customPropertyListener)
  }
}

typealias ValueCellFactory = Callback<TableColumn<TableViewRow, String>, TableCell<TableViewRow, String>>
data class TableViewRow(var name: StringProperty, var value: StringProperty, var isCalculated: BooleanProperty, val def: CustomPropertyDefinition)
private fun getCustomPropertyClassDisplayName(propertyClass: CustomPropertyClass): String? {
  return GanttLanguage.getInstance().formatText(propertyClass.iD)
}
