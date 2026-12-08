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

import java.io.File
import java.io.IOException
import org.w3c.dom.Document as XmlDocument

/**
 * A fake OneDrive: computers keep copies of the cloud's files in their own folders, and sync only when a test says
 * so, so a test decides every delay and every order. As OneDrive does, a file changed on a computer and in the cloud
 * since they last synced keeps the cloud's content under its name, and the computer's becomes a copy named after
 * the computer, such as plan-LAPTOP.gan.
 */
class FakeCloud {
  class CloudFile(val bytes: ByteArray, val rev: Int)

  /** By path relative to the synced folder. */
  val files = LinkedHashMap<String, CloudFile>()
  private var revs = 0
  fun nextRev() = ++revs
}

class FakeComputer(val name: String, private val cloud: FakeCloud, val root: File) {
  /** For each synced path: the cloud's revision and the local content's fingerprint when they last matched. */
  private val synced = HashMap<String, Pair<Int, String>>()
  var online = true

  private fun localFiles(): Map<String, File> =
    root.walkTopDown().filter { it.isFile }.associateBy { it.relativeTo(root).path }

  /** Sends what changed on this computer. */
  fun upload() {
    if (!online) return
    for ((path, file) in localFiles()) {
      val bytes = file.readBytes()
      val fp = fingerprint(bytes)
      val last = synced[path]
      if (last != null && last.second == fp) continue
      val inCloud = cloud.files[path]
      if (inCloud == null || (last != null && inCloud.rev == last.first)) {
        val rev = cloud.nextRev()
        cloud.files[path] = FakeCloud.CloudFile(bytes, rev)
        synced[path] = rev to fp
      } else if (last == null && fingerprint(inCloud.bytes) == fp) {
        synced[path] = inCloud.rev to fp
      } else {
        // Changed here and in the cloud: the cloud's keeps the name, this one becomes a copy.
        val copyPath = copyName(path)
        file.renameTo(File(root, copyPath))
        File(root, path).writeBytes(inCloud.bytes)
        synced[path] = inCloud.rev to fingerprint(inCloud.bytes)
        val rev = cloud.nextRev()
        cloud.files[copyPath] = FakeCloud.CloudFile(bytes, rev)
        synced[copyPath] = rev to fp
      }
    }
    // Files deleted here are deleted in the cloud, if nobody changed them there since.
    synced.keys.filter { it !in localFiles() }.toList().forEach { path ->
      if (cloud.files[path]?.rev == synced[path]?.first) cloud.files.remove(path)
      synced.remove(path)
    }
  }

  private fun copyName(path: String): String {
    val file = File(path)
    val stem = file.nameWithoutExtension
    val ext = file.extension
    val parent = file.parent?.let { "$it/" } ?: ""
    var n = 0
    while (true) {
      val candidate = "$parent$stem-$name${if (n == 0) "" else "-$n"}.$ext"
      if (!File(root, candidate).exists() && candidate !in cloud.files) return candidate
      n++
    }
  }

  /**
   * Receives what changed in the cloud. With [halfOf], that file arrives half-written first, as when a reader catches
   * it in the middle of a download; the next download completes it.
   */
  fun download(halfOf: String? = null, only: String? = null) {
    if (!online) return
    for ((path, inCloud) in cloud.files.toList()) {
      if (only != null && path != only) continue
      val last = synced[path]
      if (last != null && last.first == inCloud.rev) continue
      val local = File(root, path)
      val localFp = if (local.isFile) fingerprint(local.readBytes()) else null
      if (localFp != null && last != null && localFp != last.second) continue  // changed here: upload decides
      local.parentFile.mkdirs()
      if (path == halfOf) {
        local.writeBytes(inCloud.bytes.copyOf(inCloud.bytes.size / 2))
        synced[path] = (last?.first ?: -1) to fingerprint(local.readBytes())
      } else {
        local.writeBytes(inCloud.bytes)
        synced[path] = inCloud.rev to fingerprint(inCloud.bytes)
      }
    }
    // Files deleted in the cloud are deleted here, unless changed here.
    synced.keys.filter { it !in cloud.files }.toList().forEach { path ->
      val local = File(root, path)
      if (!local.isFile || fingerprint(local.readBytes()) == synced[path]?.second) local.delete()
      synced.remove(path)
    }
  }

  fun sync() {
    upload()
    download()
  }
}

/** The open project of a test app: the window holds the project as file content. */
class FakeProject(private val file: File) : SharedProject {
  var bytes: ByteArray = ByteArray(0)
  override var isModified = false
  override var isBusy = false
  var replacements = 0
  /** Runs after the check and before writing: the instant in which a download can land unnoticed. */
  var betweenCheckAndWrite: (() -> Unit)? = null
  var readOnly = false

  override fun currentBytes(): ByteArray = bytes

  override fun replaceWith(bytes: ByteArray) {
    this.bytes = bytes
    replacements++
  }

  override fun write(bytes: ByteArray, expected: String?) {
    if (readOnly) throw IOException("The file is read-only")
    if (expected != null) {
      val now = if (file.isFile) file.readBytes() else null
      if (now == null || fingerprint(now) != expected) throw LostUpdateException("changed")
    }
    betweenCheckAndWrite?.let {
      betweenCheckAndWrite = null
      it()
    }
    file.writeBytes(bytes)
  }

  val document: XmlDocument get() = readProjectXml(bytes)

  fun edit(change: XmlDocument.() -> Unit) {
    bytes = writeProjectXml(readProjectXml(bytes).apply(change))
    isModified = true
  }
}

/** The bar, the dialog and the status bar of a test app. */
class FakeUi : SharingUi {
  val notices = mutableListOf<Notice>()
  val asked = mutableListOf<List<Conflict>>()
  var presence: List<Presence> = emptyList()
  /** How the user answers the clash dialog; null cancels. */
  var answer: (List<Conflict>) -> Map<String, Side>? = { list -> list.associate { it.id to Side.YOURS } }
  /** Runs while the dialog is open, before the user answers. */
  var whileAsking: (() -> Unit)? = null

  override fun askClashes(conflicts: List<Conflict>, by: List<String>, answer: (Map<String, Side>?) -> Unit) {
    asked.add(conflicts)
    whileAsking?.let {
      whileAsking = null
      it()
    }
    answer(this.answer(conflicts))
  }

  override fun show(notice: Notice) {
    notices.add(notice)
  }

  override fun showPresence(others: List<Presence>) {
    presence = others
  }

  inline fun <reified T : Notice> last(): T? = notices.filterIsInstance<T>().lastOrNull()
  fun warnings(): List<WarningKind> = notices.filterIsInstance<Notice.Warning>().map { it.kind }
}

/** A clock that tests move by hand. */
class FakeClock(var now: Long = 1_000_000_000L) {
  fun advance(ms: Long) {
    now += ms
  }
}

/** A test app: one person's GanttProject on one computer, with the shared project [fileName] open. */
class FakeApp(
  val computer: FakeComputer, val person: String, appRoot: File, val clock: FakeClock, fileName: String = "plan.gan",
) {
  val file = File(computer.root, fileName)
  val project = FakeProject(file)
  val ui = FakeUi()
  val store = SharingStore.of(File(appRoot, "$person-${computer.name}"), file)
  /** Actions scheduled for later, run by [runLater]. */
  private val later = mutableListOf<Pair<Long, () -> Unit>>()
  /** What happens on this computer while the app waits: OneDrive goes on syncing. */
  var whileWaiting: () -> Unit = { computer.download() }
  val session = newSession()

  private fun newSession() = SharingSession(
    file, project, person, computer.name, "test", SharingFolder.of(file), store, ui,
    clock = { clock.now }, schedule = { delay, action -> later.add(delay to action) }, random = kotlin.random.Random(1),
  )

  /** Runs what was scheduled, as time passes. */
  fun runLater() {
    while (later.isNotEmpty()) {
      val (delay, action) = later.removeAt(0)
      clock.advance(delay)
      whileWaiting()
      action()
    }
  }

  fun open() {
    project.bytes = file.readBytes()
    project.isModified = false
    session.opened(project.bytes)
    runLater()
  }

  fun save(): Boolean {
    var result: Boolean? = null
    session.save { result = it }
    runLater()
    return result ?: error("the save didn't finish")
  }

  fun poll() {
    session.poll()
    runLater()
  }

  fun edit(change: XmlDocument.() -> Unit) = project.edit(change)
  val document: XmlDocument get() = project.document
}
