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
package biz.ganttproject.app

import javafx.application.Platform
import javafx.scene.Node
import javafx.scene.Scene
import javafx.scene.control.*
import javafx.scene.control.cell.TextFieldTableCell
import javafx.scene.input.KeyCode
import javafx.scene.input.KeyEvent
import javafx.stage.PopupWindow
import javafx.stage.Window

/*
 * The same rules for every field of a dialog (GanttProject Ubiqam edition):
 * - what is typed in a field is kept when the user moves to another field, with the mouse or with Tab;
 * - Enter keeps it and presses OK;
 * - OK keeps it, checks everything and closes the dialog only if nothing is wrong; otherwise the fields in error
 *   are marked and a caption under each says what is wrong;
 * - Esc and Cancel throw away everything typed in the dialog.
 */

private const val PENDING_EDIT = "biz.ganttproject.app.pendingEdit"

/** Remembers [save] as the code which keeps what is being typed in this node (see [commitPendingEdits]). */
fun Node.setPendingEdit(save: () -> Unit) {
  properties[PENDING_EDIT] = Runnable(save)
}

/**
 * Keeps what is being typed in the focused field of [scene]: a cell of a table, a spinner, a date picker.
 * Called before OK does its work, for the case when the field still has the focus (Enter).
 */
fun commitPendingEdits(scene: Scene?) {
  var node: Node? = scene?.focusOwner
  while (node != null) {
    (node.properties[PENDING_EDIT] as? Runnable)?.run()
    try {
      when (node) {
        is javafx.scene.control.Spinner<*> -> if (node.isEditable) node.commitValue()
        is DatePicker -> if (node.isEditable) {
          node.converter?.fromString(node.editor.text)?.let { if (it != node.value) node.value = it }
        }
        is TextFieldTableCell<*, *> -> if (node.isEditing) {
          @Suppress("UNCHECKED_CAST")
          val cell = node as TextFieldTableCell<Any?, Any?>
          (cell.graphic as? TextField)?.let { cell.commitEdit(cell.converter.fromString(it.text)) }
        }
      }
    } catch (ex: Exception) {
      // A value which can't be parsed stays in the field, which shows what is wrong with it.
    }
    node = node.parent
  }
}

/** True if a drop-down list, a date chooser, a menu or a list of completions of [window] is open. */
fun isPopupShowing(window: Window?): Boolean {
  if (window == null) return false
  return Window.getWindows().any { popup ->
    // A PopupControl: not a notification (a plain Popup), which must not stop Esc and Enter.
    popup is PopupControl && popup !is Tooltip && popup.isShowing && popup.rootOwner() === window
  }
}

private fun Window.rootOwner(): Window? {
  var result: Window? = this
  while (result is PopupWindow) result = result.ownerWindow
  return result
}

/** True if [node] is inside a cell of a table which is being edited: Esc and Enter belong to the cell then. */
fun isInEditedCell(node: Node?): Boolean {
  var current = node
  while (current != null) {
    if (current is IndexedCell<*> && current.isEditing) return true
    current = current.parent
  }
  return false
}

/** A caption under a field or a table which says what is wrong with it. Hidden while nothing is wrong. */
fun errorCaption(): Label = Label().apply {
  styleClass.add("field-error-caption")
  style = "-fx-text-fill: #c62828; -fx-font-size: 0.92em; -fx-padding: 2 0 0 2;"
  isWrapText = true
  isVisible = false
  isManaged = false
}

/** Shows [message] in this caption, or hides it if [message] is null. */
fun Label.showError(message: String?) {
  text = message ?: ""
  isVisible = !message.isNullOrBlank()
  isManaged = !message.isNullOrBlank()
}

/**
 * A table cell edited as text, which keeps the text whenever the user leaves the cell other than with Esc:
 * with Tab, a click elsewhere, Enter or OK. [save] gets the row and the text; the table is expected to show the
 * saved value once refreshed. [isInvalid] marks the rows whose value is wrong; [canEdit] tells the rows which
 * can be edited.
 */
open class DraftTextCell<S>(
  private val save: (S, String) -> Unit,
  private val isInvalid: (S) -> Boolean = { false },
  private val canEdit: (S) -> Boolean = { true }
) : TableCell<S, String>() {
  private val textField = TextField()
  private var editedRow: S? = null

  init {
    textField.setPendingEdit(::saveText)
    textField.focusedProperty().addListener { _, _, focused -> if (!focused) saveText() }
    textField.addEventFilter(KeyEvent.KEY_PRESSED) { e ->
      if (e.code == KeyCode.ESCAPE) {
        editedRow = null
        cancelEdit()
        e.consume()
      }
    }
    // Enter outside of a dialog with OK (in a dialog it is handled by the dialog: it keeps the text and presses OK).
    textField.setOnAction { e ->
      saveText()
      e.consume()
    }
  }

  override fun startEdit() {
    val row = tableRow?.item ?: return
    if (!canEdit(row)) return
    super.startEdit()
    if (!isEditing) return
    editedRow = row
    textField.text = item ?: ""
    text = null
    graphic = textField
    textField.selectAll()
    textField.requestFocus()
  }

  private fun saveText() {
    val row = editedRow ?: return
    editedRow = null
    save(row, textField.text ?: "")
    if (isEditing) cancelEdit()
  }

  override fun cancelEdit() {
    // The table also ends the editing this way when the user clicks another cell: the text is kept then.
    val row = editedRow
    editedRow = null
    super.cancelEdit()
    graphic = null
    text = item
    if (row != null) save(row, textField.text ?: "")
  }

  override fun updateItem(item: String?, empty: Boolean) {
    super.updateItem(item, empty)
    if (empty) {
      text = null
      graphic = null
      style = ""
      return
    }
    if (isEditing) {
      text = null
      graphic = textField
    } else {
      text = item
      graphic = null
    }
    val row = tableRow?.item
    style = if (row != null && isInvalid(row)) INVALID_CELL_STYLE else ""
  }
}

private const val INVALID_CELL_STYLE = "-fx-border-color: #c62828; -fx-border-width: 1.5;"

/** Runs [code] once the current event is over: used to refresh a table after a cell kept its text. */
fun afterThisEvent(code: () -> Unit) = Platform.runLater(code)
