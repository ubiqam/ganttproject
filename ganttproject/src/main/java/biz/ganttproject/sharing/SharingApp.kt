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

import biz.ganttproject.app.TimerBarrier
import biz.ganttproject.app.appDataDir
import biz.ganttproject.customproperty.CustomPropertyClass
import javafx.application.Platform
import net.sourceforge.ganttproject.GPLogger
import net.sourceforge.ganttproject.IGanttProject
import net.sourceforge.ganttproject.ProjectEventListener
import net.sourceforge.ganttproject.document.Document
import net.sourceforge.ganttproject.document.FileDocument
import net.sourceforge.ganttproject.document.ProxyDocument
import net.sourceforge.ganttproject.ProjectOpenActivityFactory
import net.sourceforge.ganttproject.task.PartTimeScheduler
import net.sourceforge.ganttproject.undo.GPUndoManager
import biz.ganttproject.app.Barrier
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.util.UUID
import java.util.prefs.Preferences
import javax.swing.SwingUtilities
import javax.swing.Timer

/** The parts of the application that sharing works with. */
class SharingHost(
  val project: IGanttProject,
  val undoManager: GPUndoManager,
  val partTime: PartTimeScheduler,
  /** The timer that marks the project modified a second after task changes; paused while a merge is loaded. */
  val modificationTimer: () -> TimerBarrier?,
  /** Whether a table cell is being typed in. Called on the JavaFX thread. */
  val isEditingFx: () -> Boolean,
  /** Saves the project, as the Save command does. */
  val saveProject: () -> Unit,
)

/**
 * Shares the open project with others who keep the same file open: starts a [SharingSession] for every project
 * opened from or saved to a local .gan file, and stops it when the project is closed. Lives on the Swing thread,
 * which owns the project.
 */
class SharingController(val host: SharingHost) {
  private val project get() = host.project
  val ui = SharingFx(this)
  var session: SharingSession? = null
    private set
  private var file: File? = null
  private var restoring = 0
  private val pollTimer = Timer(SharingSession.POLL_MS.toInt()) { tick() }
  private var lastHeartbeat = 0L
  private var busyFx = false
  private var modifiedSince: Long? = null
  private var reminded = false

  init {
    instance = this
    project.addProjectEventListener(object : ProjectEventListener.Stub() {
      override fun projectClosed() {
        // Undo and merges reload the project through a close; the project stays the same.
        if (restoring == 0) stop()
      }

      override fun projectRestoring(completion: Barrier<Document>) {
        restoring++
        completion.await { restoring-- }
      }
    })
    pollTimer.isRepeats = true
  }

  /** Lets the controller start a session when a project has been opened. */
  fun install(factory: ProjectOpenActivityFactory = ProjectOpenActivityFactory) {
    factory.addBuilder { sm ->
      sm.stateCompleted.await { SwingUtilities.invokeLater { start(project.document) } }
    }
  }

  // ---------------------------------------------------------------------------------------------------------------
  // Sessions

  private fun localGanFile(document: Document?): File? {
    var doc = document
    if (doc is ProxyDocument) doc = doc.realDocument
    val file = (doc as? FileDocument)?.file ?: return null
    return file.takeIf { it.extension.equals("gan", ignoreCase = true) }?.absoluteFile
  }

  private fun fileDocument(): FileDocument? {
    var doc = project.document
    if (doc is ProxyDocument) doc = doc.realDocument
    return doc as? FileDocument
  }

  /** Starts sharing [document] just opened, from the content the app read. */
  private fun start(document: Document?) {
    stop()
    val file = localGanFile(document) ?: return
    if (!file.isFile) return
    val read = fileDocument()?.lastReadBytes ?: return
    startWith(file, read)
  }

  private fun startWith(file: File, readBytes: ByteArray) {
    try {
      val store = SharingStore.of(appDataDir, file)
      val session = SharingSession(
        file = file,
        project = AppProject(file, store),
        name = myName(),
        computer = computerName(),
        app = "GanttProject Ubiqam",
        folder = SharingFolder.of(file),
        store = store,
        ui = ui,
        schedule = { ms, action -> Timer(ms.toInt().coerceAtLeast(1)) { action() }.apply { isRepeats = false; start() } },
      )
      this.session = session
      this.file = file
      val wasModified = project.isModified
      givePeopleIds()
      project.isModified = wasModified
      session.opened(readBytes)
      ui.sessionStarted()
      modifiedSince = null
      reminded = false
      pollTimer.start()
    } catch (e: Exception) {
      GPLogger.log(e)
      session = null
    }
  }

  private fun stop() {
    pollTimer.stop()
    session?.closed()
    session = null
    file = null
    ui.sessionStopped()
  }

  /** On quitting the application. */
  fun shutdown() = stop()

  /**
   * Saves [document] through the session that shares its file, starting one if needed. Returns false if the save is
   * not one for sharing (not a local .gan file), so that the caller saves it as usual.
   */
  fun save(document: Document, done: (Boolean) -> Unit): Boolean {
    val target = localGanFile(document) ?: return false
    if (session == null || file != target) {
      stop()
      if (!target.isFile) {
        // A new file: written as usual, then shared from what was written.
        document.write()
        startWith(target, target.readBytes())
        done(true)
        return true
      }
      // Saving onto an existing file (Save As): the save replaces it, recorded as a save based on it.
      startWith(target, target.readBytes())
    }
    val session = session ?: return false
    session.save { ok ->
      if (ok) fileDocument()?.wrote(target.readBytes())
      ui.refreshState()
      done(ok)
    }
    return true
  }

  // ---------------------------------------------------------------------------------------------------------------
  // Watching

  private fun tick() {
    val session = session ?: return
    // Whether a dialog is open or a cell is being typed in is known on the JavaFX thread.
    Platform.runLater {
      val busy = try {
        javafx.stage.Window.getWindows().count { it.isShowing && it is javafx.stage.Stage } > 1 || host.isEditingFx()
      } catch (e: Exception) {
        false
      }
      SwingUtilities.invokeLater {
        busyFx = busy
        if (this.session !== session || session.isClosed) return@invokeLater
        try {
          session.poll()
          val now = System.currentTimeMillis()
          if (now - lastHeartbeat >= SharingSession.HEARTBEAT_MS) {
            lastHeartbeat = now
            session.heartbeat()
          } else {
            session.updatePresence()
          }
          remindUnsaved(now)
          ui.refreshState()
        } catch (e: Exception) {
          GPLogger.log(e)
        }
      }
    }
  }

  private fun remindUnsaved(now: Long) {
    if (!project.isModified) {
      modifiedSince = null
      reminded = false
      ui.hideUnsaved()
      return
    }
    val since = modifiedSince ?: now.also { modifiedSince = it }
    if (!reminded && now - since >= UNSAVED_REMINDER_MS) {
      reminded = true
      ui.showUnsaved()
    }
  }

  private fun isBusySwing(): Boolean =
    java.awt.Window.getWindows().any { it.isShowing && it is java.awt.Dialog && it.isModal }

  // ---------------------------------------------------------------------------------------------------------------
  // Actions from the bar

  fun resolve() = SwingUtilities.invokeLater { session?.resolve { ui.refreshState() } }

  fun restoreMine(version: String, ids: Collection<String>, done: (Boolean) -> Unit) = SwingUtilities.invokeLater {
    val ok = session?.restoreMine(version, ids) ?: false
    Platform.runLater { done(ok) }
  }

  fun saveNow() = SwingUtilities.invokeLater { host.saveProject() }

  fun hasOpenClashes(): Boolean = session?.hasOpenClashes == true

  /** The app's record of the open shared project, for Recover. */
  fun store(): SharingStore? = file?.let { SharingStore.of(appDataDir, it) }

  fun projectFile(): File? = file

  // ---------------------------------------------------------------------------------------------------------------
  // People's permanent identifiers

  /** Gives every person a permanent identifier in the hidden column, and a new one to copies of a person. */
  private fun givePeopleIds() {
    val manager = project.humanResourceManager
    val defs = manager.customPropertyManager
    val def = defs.definitions.firstOrNull { it.name == PERSON_ID_COLUMN }
      ?: defs.createDefinition(CustomPropertyClass.TEXT, PERSON_ID_COLUMN, null)
    val seen = HashSet<String>()
    manager.resources.forEach { person ->
      val id = person.getCustomField(def)?.toString()?.takeIf { it.isNotBlank() }
      if (id == null || !seen.add(id)) {
        val newId = UUID.randomUUID().toString()
        seen.add(newId)
        try {
          person.setValue(def, newId)
        } catch (e: Exception) {
          GPLogger.log(e)
        }
      }
    }
  }

  // ---------------------------------------------------------------------------------------------------------------
  // The open project, as the session sees it

  private inner class AppProject(private val file: File, private val store: SharingStore) : SharedProject {
    override fun currentBytes(): ByteArray {
      val wasModified = project.isModified
      givePeopleIds()
      project.isModified = wasModified
      val document = project.document as? ProxyDocument
        ?: project.documentManager.getProxyDocument(FileDocument(file)) as ProxyDocument
      return document.currentContents()
    }

    override fun replaceWith(bytes: ByteArray) {
      store.dir.mkdirs()
      val temp = File.createTempFile("merged", ".gan", store.dir)
      val timer = host.modificationTimer()
      try {
        temp.writeBytes(bytes)
        timer?.isPaused = true
        project.restore(project.documentManager.getDocument(temp.absolutePath))
        // Durations and end dates follow the merged work and assignments.
        host.partTime.recalculateAll()
      } finally {
        timer?.isPaused = false
        temp.delete()
      }
      // Undo can't go back past a merge: the snapshots before it don't have the others' changes.
      host.undoManager.die()
    }

    override var isModified: Boolean
      get() = project.isModified
      set(value) {
        project.isModified = value
      }

    override val isBusy: Boolean
      get() = busyFx || isBusySwing()

    override fun write(bytes: ByteArray, expected: String?) {
      writeInPlace(file, bytes, expected)
    }
  }

  companion object {
    const val UNSAVED_REMINDER_MS = 15 * 60_000L

    /** The controller of the application window, once created. */
    @JvmStatic
    var instance: SharingController? = null
      private set

    private val prefs: Preferences get() = Preferences.userRoot().node("biz/ganttproject/sharing")

    /** The name others see: the computer account's, unless changed in Settings → Sharing. */
    fun myName(): String = prefs.get("name", null)?.takeIf { it.isNotBlank() } ?: accountName()

    fun accountName(): String = System.getProperty("user.name")?.takeIf { it.isNotBlank() } ?: "someone"

    /** Sets the name others see; an empty one, or the account's, goes back to the account's. */
    fun setMyName(name: String) {
      val trimmed = name.trim()
      if (trimmed.isEmpty() || trimmed == accountName()) prefs.remove("name") else prefs.put("name", trimmed)
    }

    /** Before [document] is opened: writes again a shared file that this app left half-written when it crashed. */
    @JvmStatic
    fun repairBeforeOpen(document: Document) {
      try {
        var doc = document
        if (doc is ProxyDocument) doc = doc.realDocument
        val file = (doc as? FileDocument)?.file?.absoluteFile ?: return
        if (file.extension.equals("gan", ignoreCase = true) && file.isFile) {
          SharingSession.repairBeforeOpen(file, SharingStore.of(appDataDir, file))
        }
      } catch (e: Exception) {
        GPLogger.log(e)
      }
    }

    fun computerName(): String =
      System.getenv("COMPUTERNAME")?.takeIf { it.isNotBlank() }
        ?: try { InetAddress.getLocalHost().hostName.substringBefore('.') } catch (e: IOException) { null }
        ?: "computer"
  }
}
