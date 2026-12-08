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

import biz.ganttproject.app.dialogFx
import javafx.animation.PauseTransition
import javafx.application.Platform
import javafx.beans.binding.Bindings
import javafx.beans.property.SimpleObjectProperty
import javafx.event.ActionEvent
import javafx.geometry.Insets
import javafx.geometry.Pos
import javafx.scene.Node
import javafx.scene.control.Button
import javafx.scene.control.ButtonType
import javafx.scene.control.CheckBox
import javafx.scene.control.ContextMenu
import javafx.scene.control.Label
import javafx.scene.control.MenuItem
import javafx.scene.control.RadioButton
import javafx.scene.control.ScrollPane
import javafx.scene.control.TextInputDialog
import javafx.scene.control.ToggleGroup
import javafx.scene.control.Tooltip
import javafx.scene.layout.GridPane
import javafx.scene.layout.HBox
import javafx.scene.layout.Pane
import javafx.scene.layout.Priority
import javafx.scene.layout.VBox
import javafx.util.Duration
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date

/**
 * The windows of sharing: the bar across the window below the toolbar, the "Also open" line in the status bar, the
 * clash dialog and the Recover list. The session calls it on the Swing thread; it works on the JavaFX thread.
 */
class SharingFx(private val controller: SharingController) : SharingUi {
  /** The bar below the toolbar; hidden while it has nothing to say. */
  val bar: VBox by lazy {
    VBox().apply {
      spacing = 4.0
      padding = Insets(4.0, 8.0, 4.0, 8.0)
      style = "-fx-background-color: #fff6d5; -fx-border-color: #e3d08c; -fx-border-width: 0 0 1 0;"
      isVisible = false
      isManaged = false
    }
  }

  /** "Also open: Bob, Carol", in the status bar. */
  val presence: Label by lazy {
    Label().apply {
      padding = Insets(0.0, 12.0, 0.0, 12.0)
      contextMenu = ContextMenu(MenuItem("Change my name for sharing…").also { it.setOnAction { askName() } })
    }
  }

  private val rows = LinkedHashMap<String, Node>()
  private var counter = 0

  // ---------------------------------------------------------------------------------------------------------------
  // SharingUi

  override fun show(notice: Notice) {
    Platform.runLater { showFx(notice) }
  }

  override fun showPresence(others: List<Presence>) {
    Platform.runLater {
      val inNow = others.filter { it.isIn }
      presence.text = if (inNow.isEmpty()) "" else "Also open: " + inNow.joinToString(", ") { it.name }
      presence.tooltip = if (others.isEmpty()) null else Tooltip(others.joinToString("\n") { p ->
        val seen = agoText(System.currentTimeMillis() - p.lastSeen)
        "${p.name} on ${p.computer}: " + if (p.isIn) "has it open (seen $seen)" else "last seen $seen"
      })
    }
  }

  override fun askClashes(conflicts: List<Conflict>, by: List<String>, answer: (Map<String, Side>?) -> Unit) {
    Platform.runLater { showClashDialog(conflicts, by, answer) }
  }

  // ---------------------------------------------------------------------------------------------------------------
  // The session's state

  fun sessionStarted() = Platform.runLater {
    rows.keys.toList().forEach(::removeRow)
    presence.text = ""
  }

  fun sessionStopped() = Platform.runLater {
    rows.keys.toList().forEach(::removeRow)
    presence.text = ""
    presence.tooltip = null
  }

  /** Takes away the clash line once the clashes are settled. Called on the Swing thread. */
  fun refreshState() {
    val open = controller.hasOpenClashes()
    Platform.runLater { if (!open) removeRow(CLASHES) }
  }

  fun showUnsaved() = Platform.runLater {
    addRow(UNSAVED, "You have unsaved changes. The others can't see them until you save.",
      button("Save") { controller.saveNow(); removeRow(UNSAVED) })
  }

  fun hideUnsaved() = Platform.runLater { removeRow(UNSAVED) }

  // ---------------------------------------------------------------------------------------------------------------
  // The bar

  private fun showFx(notice: Notice) {
    when (notice) {
      is Notice.Updated -> fading("Updated with ${names(notice.by)} changes (${itemCount(notice.changes)})",
        button("Show") { showChanges("Changes from ${names(notice.by, possessive = false)}", notice.changes) })
      is Notice.Saved -> fading(
        if (notice.mergedFrom.isEmpty()) "Saved" else "Saved; ${names(notice.mergedFrom)} changes were merged in",
        button("Show") { showChanges("Merged in while saving", notice.changes) })
      is Notice.Clashes -> addRow(CLASHES,
        "${notice.count} of ${names(notice.by)} changes clash with yours", button("Resolve") { controller.resolve() })
      is Notice.Overruled -> showOverruled(notice)
      is Notice.Warning -> showWarning(notice)
    }
  }

  private fun fading(text: String, vararg buttons: Node) {
    val key = "fading${counter++}"
    addRow(key, text, *buttons)
    PauseTransition(Duration.seconds(10.0)).apply {
      setOnFinished { removeRow(key) }
      play()
    }
  }

  private fun showOverruled(notice: Notice.Overruled) {
    val key = "overruled:${notice.version}"
    if (notice.lines.size > 3) {
      addRow(key, "${notice.lines.size} of your values were overruled by ${notice.by}",
        button("Review") { reviewOverruled(notice) { removeRow(key) } }, button("OK") { removeRow(key) })
      return
    }
    val box = VBox(2.0)
    val remaining = notice.lines.toMutableList()
    notice.lines.forEach { line ->
      val lineBox = HBox(8.0).apply { alignment = Pos.CENTER_LEFT }
      lineBox.children.addAll(Label("${notice.by}'s value was kept over yours: ${describe(line)}"),
        button("Restore mine") {
          controller.restoreMine(notice.version, listOf(line.id)) { ok ->
            if (ok) {
              box.children.remove(lineBox)
              remaining.remove(line)
              if (remaining.isEmpty()) removeRow(key)
            }
          }
        })
      box.children.add(lineBox)
    }
    addRow(key, box, button("OK") { removeRow(key) })
  }

  private fun showWarning(notice: Notice.Warning) {
    val detail = notice.detail?.takeIf { it.isNotBlank() }
    val recover = button("Recover…") { showRecover() }
    val (text, extra) = when (notice.kind) {
      WarningKind.OTHER_APP -> "The project file was saved by an app that doesn't merge, such as the official GanttProject. " +
        "Changes saved shortly before may have been replaced." to recover
      WarningKind.CANT_WRITE -> "The project file can't be written${detail?.let { ": $it" } ?: ""}. Your project stays open, unsaved." to null
      WarningKind.CANT_READ -> "The project file can't be read right now, so the project wasn't saved. Try again in a moment." to null
      WarningKind.CHECK_FAILED -> "The merged project failed its check, so nothing was written${detail?.let { ": $it" } ?: ""}." to null
      WarningKind.CANT_MERGE -> "A save by ${detail?.lines()?.firstOrNull() ?: "someone"} can't be merged into your project. " +
        "It is kept for Recover." to recover
      WarningKind.FILE_MISSING -> "The project file was deleted or moved. Saving writes it back." to null
      WarningKind.FILE_BROKEN -> "The project file has been unreadable for 10 minutes. Recover has the last good version." to recover
      WarningKind.SAVE_REPLACED -> "A save of yours was replaced by someone else's. Your changes are back in your project, " +
        "unsaved: save to share them again." to button("Save") { controller.saveNow(); removeRow("warning:${WarningKind.SAVE_REPLACED}") }
      WarningKind.COPY_WAITING -> "A conflict copy${detail?.let { ", $it," } ?: ""} has been waiting for an hour. " +
        "It is merged when the person whose computer made it opens the project." to null
      WarningKind.RESTORE_FAILED -> "That value can't be restored: the versions it needs aren't on this computer." to null
    }
    val key = "warning:${notice.kind}"
    addRow(key, text, *listOfNotNull(extra, button("OK") { removeRow(key) }).toTypedArray())
  }

  private fun addRow(key: String, text: String, vararg buttons: Node) =
    addRow(key, Label(text).apply { isWrapText = true }, *buttons)

  private fun addRow(key: String, content: Node, vararg buttons: Node) {
    removeRow(key)
    val filler = Pane()
    HBox.setHgrow(filler, Priority.ALWAYS)
    val row = HBox(8.0).apply {
      alignment = Pos.CENTER_LEFT
      children.add(content)
      children.add(filler)
      children.addAll(buttons)
    }
    rows[key] = row
    bar.children.add(row)
    bar.isVisible = true
    bar.isManaged = true
  }

  private fun removeRow(key: String) {
    rows.remove(key)?.let { bar.children.remove(it) }
    if (rows.isEmpty()) {
      bar.isVisible = false
      bar.isManaged = false
    }
  }

  private fun button(text: String, action: () -> Unit) = Button(text).apply { setOnAction { action() } }

  // ---------------------------------------------------------------------------------------------------------------
  // Dialogs

  private fun showClashDialog(conflicts: List<Conflict>, by: List<String>, answer: (Map<String, Side>?) -> Unit) {
    val choices = conflicts.associate { it.id to SimpleObjectProperty<Side?>(null) }
    var answered = false
    dialogFx(title = "Settle the clashes", id = "sharing.clashes") { dlg ->
      val grid = GridPane().apply {
        hgap = 12.0
        vgap = 6.0
        padding = Insets(8.0)
      }
      grid.addRow(0, bold("What"), bold("Yours"), bold("${names(by, possessive = false)}'s"))
      conflicts.forEachIndexed { index, conflict ->
        val group = ToggleGroup()
        val mine = RadioButton(valueText(conflict, conflict.yours, mine = true)).apply { toggleGroup = group; isWrapText = true; maxWidth = 260.0 }
        val theirs = RadioButton(valueText(conflict, conflict.theirs, mine = false)).apply { toggleGroup = group; isWrapText = true; maxWidth = 260.0 }
        val choice = choices.getValue(conflict.id)
        group.selectedToggleProperty().addListener { _, _, selected ->
          choice.set(if (selected === mine) Side.YOURS else if (selected === theirs) Side.THEIRS else null)
        }
        choice.addListener { _, _, side ->
          if (side == Side.YOURS && !mine.isSelected) mine.isSelected = true
          if (side == Side.THEIRS && !theirs.isSelected) theirs.isSelected = true
        }
        val what = Label(conflict.item + (conflict.field?.let { ": $it" } ?: "") + kindNote(conflict)).apply { isWrapText = true; maxWidth = 280.0 }
        grid.addRow(index + 1, what, mine, theirs)
      }
      val all = HBox(8.0,
        Button("All mine").apply { setOnAction { choices.values.forEach { it.set(Side.YOURS) } } },
        Button("All theirs").apply { setOnAction { choices.values.forEach { it.set(Side.THEIRS) } } },
      ).apply { padding = Insets(4.0, 8.0, 8.0, 8.0) }
      val header = Label("${names(by, possessive = false)} saved changes that clash with yours. Choose which to keep on each line.")
        .apply { isWrapText = true; padding = Insets(8.0) }
      dlg.setContent(VBox(header, ScrollPane(grid).apply { isFitToWidth = true; prefViewportHeight = minOf(400.0, 40.0 + 34.0 * conflicts.size) }, all))
      dlg.setupButton(ButtonType.OK) { btn ->
        btn.text = "Keep these"
        btn.disableProperty().bind(Bindings.createBooleanBinding({ choices.values.any { it.get() == null } }, *choices.values.toTypedArray()))
        btn.addEventFilter(ActionEvent.ACTION) {
          answered = true
          answer(choices.mapValues { it.value.get()!! })
        }
      }
      dlg.setupButton(ButtonType.CANCEL)
      dlg.onClosed = {
        if (!answered) {
          answered = true
          answer(null)
        }
      }
    }
  }

  private fun reviewOverruled(notice: Notice.Overruled, done: () -> Unit) {
    val boxes = notice.lines.map { CheckBox("${notice.by}'s value was kept over yours: ${describe(it)}") to it }
    dialogFx(title = "Your overruled values", id = "sharing.overruled") { dlg ->
      dlg.setContent(ScrollPane(VBox(6.0, *boxes.map { it.first }.toTypedArray()).apply { padding = Insets(8.0) }).apply {
        isFitToWidth = true
        prefViewportHeight = minOf(400.0, 30.0 * boxes.size + 16.0)
      })
      dlg.setupButton(ButtonType.OK) { btn ->
        btn.text = "Restore selected"
        btn.addEventFilter(ActionEvent.ACTION) {
          val ids = boxes.filter { it.first.isSelected }.map { it.second.id }
          if (ids.isNotEmpty()) controller.restoreMine(notice.version, ids) { ok -> if (ok) done() } else done()
        }
      }
      dlg.setupButton(ButtonType.CANCEL)
    }
  }

  private fun showChanges(title: String, changes: List<IncomingChange>) {
    val text = changes.joinToString("\n") { c ->
      c.item + (c.field?.let { ", $it" } ?: "") + ": " + when (c.new) {
        Conflict.DELETED -> "deleted"
        "added" -> "added"
        else -> "${c.old ?: "(empty)"} → ${c.new ?: "(empty)"}"
      }
    }.ifEmpty { "Nothing that shows in the tables (for example, view settings)." }
    dialogFx(title = title, id = "sharing.changes") { dlg ->
      dlg.setContent(ScrollPane(Label(text).apply { padding = Insets(8.0); isWrapText = true }).apply {
        isFitToWidth = true
        prefViewportHeight = minOf(400.0, 20.0 * changes.size + 24.0)
        prefViewportWidth = 520.0
      })
      dlg.setupButton(ButtonType.CLOSE)
    }
  }

  /** Help → Recover shared versions: every version of the shared file this app saw, and every value that lost. */
  fun showRecover() = Platform.runLater {
    val store = controller.store()
    val projectFile = controller.projectFile()
    dialogFx(title = "Recover shared versions", id = "sharing.recover") { dlg ->
      if (store == null || projectFile == null) {
        dlg.setContent(Label("Open the shared project first: the versions kept are those of the open project.").apply { padding = Insets(8.0) })
        dlg.setupButton(ButtonType.CLOSE)
        return@dialogFx
      }
      val status = Label().apply { isWrapText = true }
      val format = SimpleDateFormat("yyyy-MM-dd HH:mm:ss")
      val list = VBox(4.0)
      store.versionFiles().sortedByDescending { it.lastModified() }.forEach { version ->
        val row = HBox(8.0).apply { alignment = Pos.CENTER_LEFT }
        row.children.addAll(
          Label("${format.format(Date(version.lastModified()))}   ${version.length() / 1024 + 1} KB"),
          Button("Save a copy").apply {
            setOnAction {
              val stamp = SimpleDateFormat("yyyy-MM-dd HHmmss").format(Date(version.lastModified()))
              val copy = File(projectFile.parentFile, "${projectFile.nameWithoutExtension} recovered $stamp.gan")
              status.text = try {
                version.copyTo(copy, overwrite = false)
                "Saved as ${copy.absolutePath}. Open it to compare, or to copy values back."
              } catch (e: Exception) {
                "Can't save the copy: ${e.message}"
              }
            }
          })
        list.children.add(row)
      }
      val lost = store.lostValues().sortedByDescending { it.time }.joinToString("\n") { v ->
        "${format.format(Date(v.time))}  ${v.item}${v.field?.let { ", $it" } ?: ""}: ${v.value ?: "(empty)"}" +
          (if (v.winner.isNotBlank()) "  (${v.winner}'s value was kept)" else "")
      }
      val content = VBox(8.0,
        Label("Versions of ${projectFile.name} kept on this computer, newest first (for ${SharingStore.KEEP_DAYS} days):"),
        list,
        Label("Your values that lost a clash:"),
        Label(lost.ifEmpty { "None." }).apply { isWrapText = true },
        status,
      ).apply { padding = Insets(8.0) }
      dlg.setContent(ScrollPane(content).apply { isFitToWidth = true; prefViewportHeight = 420.0; prefViewportWidth = 560.0 })
      dlg.setupButton(ButtonType.CLOSE)
    }
  }

  private fun askName() {
    TextInputDialog(SharingController.myName()).apply {
      title = "Your name for sharing"
      headerText = "The name others see when you have a shared project open. It applies from the next project you open."
      showAndWait().ifPresent { name -> if (name.isNotBlank()) SharingController.setMyName(name) }
    }
  }

  // ---------------------------------------------------------------------------------------------------------------
  // Texts

  private fun bold(text: String) = Label(text).apply { style = "-fx-font-weight: bold;" }

  private fun names(people: List<String>, possessive: Boolean = true): String {
    val list = people.ifEmpty { listOf(SharingSession.OTHER) }
    val joined = if (list.size == 1) list[0] else list.dropLast(1).joinToString(", ") + " and " + list.last()
    return if (possessive) "$joined's" else joined
  }

  private fun itemCount(changes: List<IncomingChange>): String {
    val n = changes.map { it.item }.distinct().size
    return if (n == 1) "1 item" else "$n items"
  }

  private fun describe(line: Settled): String =
    line.item + (line.field?.let { ", $it" } ?: "") + " (yours ${line.loserValue ?: "(empty)"}, kept ${line.winnerValue ?: "(empty)"})"

  private fun valueText(conflict: Conflict, value: String?, mine: Boolean): String = when (value) {
    Conflict.DELETED -> if (mine) "You deleted it" else "Deleted"
    Conflict.CHANGED -> if (mine) "You changed it: keep it" else "Changed: keep it"
    null -> "(empty)"
    else -> value
  }

  private fun kindNote(conflict: Conflict): String = when (conflict.kind) {
    Conflict.Kind.MOVED -> " (moved to different places)"
    Conflict.Kind.LOOP -> " (together the changes make a loop)"
    else -> ""
  }

  private fun agoText(ms: Long): String {
    val minutes = ms / 60_000
    return when {
      minutes < 1 -> "just now"
      minutes < 60 -> "$minutes min ago"
      minutes < 48 * 60 -> "${minutes / 60} h ago"
      else -> "${minutes / (24 * 60)} days ago"
    }
  }

  companion object {
    private const val CLASHES = "clashes"
    private const val UNSAVED = "unsaved"
  }
}
