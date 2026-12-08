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
import kotlin.random.Random
import org.w3c.dom.Document as XmlDocument

/** The open project, as a sharing session sees it. Every call is made on the thread that owns the project. */
interface SharedProject {
  /** The project as it would be saved now. */
  fun currentBytes(): ByteArray

  /** Replaces the open project with [bytes], keeping the view. Undo can't go back past this. */
  fun replaceWith(bytes: ByteArray)

  /** Whether the open project has changes that its file doesn't have. */
  var isModified: Boolean

  /** Whether the user is in the middle of an edit, a dialog open or a cell being typed in: no refresh then. */
  val isBusy: Boolean

  /**
   * Writes [bytes] to the project file in place, if its content is still the version [expected] (no check when
   * null): throws [LostUpdateException] if it isn't, and [IOException] if the file can't be written.
   */
  @Throws(IOException::class)
  fun write(bytes: ByteArray, expected: String?)
}

/** Someone else who has the project open, or had it. [lastSeen] is on this computer's clock. */
data class Presence(val id: String, val name: String, val computer: String, val isIn: Boolean, val lastSeen: Long)

/** What the bar across the window shows. */
sealed interface Notice {
  /** Others' saves were merged into the open project. Fades. */
  data class Updated(val by: List<String>, val changes: List<IncomingChange>) : Notice

  /** Saved, after merging the saves of [mergedFrom]. Fades. */
  data class Saved(val mergedFrom: List<String>, val changes: List<IncomingChange>) : Notice

  /** [count] changes saved by [by] clash with unsaved ones of yours; Resolve settles them. Stays. */
  data class Clashes(val by: List<String>, val count: Int) : Notice

  /** [by] settled clashes against values of yours, in the version [version]; each can be restored. Stays. */
  data class Overruled(val by: String, val version: String, val lines: List<Settled>) : Notice

  /** Something that needs you. Stays. */
  data class Warning(val kind: WarningKind, val detail: String? = null) : Notice
}

enum class WarningKind {
  /** A save that appears in nobody's person file: an app that doesn't merge may have replaced recent changes. */
  OTHER_APP,
  /** The project file can't be written; [Notice.Warning.detail] says why. The project stays open, unsaved. */
  CANT_WRITE,
  /** The project file can't be read now, so it can't be saved now. */
  CANT_READ,
  /** The merged project failed the check before writing; nothing was written. */
  CHECK_FAILED,
  /** Someone's save can't be merged into the open project; it is kept for Recover. */
  CANT_MERGE,
  /** The project file was deleted or moved. Saving writes it back. */
  FILE_MISSING,
  /** The project file has been unreadable for 10 minutes. Recover has the last good version. */
  FILE_BROKEN,
  /** A save of yours was replaced by someone else's; your changes are back in the open project, unsaved. */
  SAVE_REPLACED,
  /** A conflict copy made by another computer has been waiting for an hour; [Notice.Warning.detail] names it. */
  COPY_WAITING,
  /** A value can't be restored, because the versions it needs aren't on this computer. */
  RESTORE_FAILED,
}

/** The windows and dialogs of sharing. */
interface SharingUi {
  /**
   * Asks the user to settle [conflicts] between their changes and those saved by [by]. [answer] gets a side for
   * each clash, or null if the user cancelled.
   */
  fun askClashes(conflicts: List<Conflict>, by: List<String>, answer: (Map<String, Side>?) -> Unit)

  fun show(notice: Notice)

  fun showPresence(others: List<Presence>)
}

/** What the session read from the project file. */
sealed interface Disk {
  object Missing : Disk
  /** Can't be read, or doesn't read as a project, for example while it is still arriving. */
  object Broken : Disk
  class Ok(val bytes: ByteArray, val fp: String, val document: XmlDocument) : Disk
}

/**
 * Sharing of one project file that several people keep open at the same time, through a folder that OneDrive or
 * a similar service syncs. Saving merges the saves of others since the file was opened instead of replacing them;
 * others' saves are merged into the open project as they arrive; the sharing folder shows who has it open.
 * See the stage 1 design, "Working together on one shared project file".
 *
 * Every method is called on the thread that owns the project, except [checkDisk].
 */
class SharingSession(
  val file: File,
  private val project: SharedProject,
  name: String,
  computer: String,
  app: String,
  private val folder: SharingFolder,
  private val store: SharingStore,
  private val ui: SharingUi,
  private val clock: () -> Long = System::currentTimeMillis,
  /** Runs an action later, after the given milliseconds, on the thread that owns the project. */
  private val schedule: (Long, () -> Unit) -> Unit,
  private val random: Random = Random.Default,
) {
  private var me = PersonFile(name, computer, app)
  val myId: String get() = me.id

  private lateinit var baseBytes: ByteArray
  /** The version the open project was opened, saved or refreshed from: the base of the next merge. */
  var baseFp: String = ""
    private set
  private var lastWritten: String? = null
  /** A version merged into the open project with clashes still open; the base stays the one merged with. */
  private var pendingDisk: String? = null
  private val toReport = mutableListOf<Settled>()
  /** Lost saves of this app merged into the open project; the next save is based on them too. */
  private val absorbed = LinkedHashSet<String>()
  /** The versions the open project was based on, the newest last. */
  private val baseHistory = mutableListOf<String>()
  /** Every save record seen, kept after it drops out of its person file. */
  private val knownSaves = HashMap<String, Owned>()

  @Volatile
  private var lastStat: Pair<Long, Long>? = null
  private val firstSeen = HashMap<String, Long>()
  private var brokenSince: Long? = null
  private var brokenNoticed = false
  private var missingNoticed = false
  private val failed = HashSet<String>()
  /** Versions merged in with no save record yet, and since when: another app saved them, unless the record comes. */
  private val unrecorded = HashMap<String, Long>()
  private val waitingCopiesNoticed = HashSet<String>()
  private val overruledShown = HashSet<String>()
  /** When each other person's counter last changed, on this computer's clock. */
  private val observed = HashMap<String, Pair<Long, Long>>()
  /**
   * Saves of previous sessions not yet known to be in the file: one that another save replaced while the project
   * was closed is merged back in as soon as the file's history is known.
   */
  private val unchecked = LinkedHashSet<String>()
  /** The versions this session wrote or based the open project on: the open project has seen what they hold. */
  private val sessionVersions = HashSet<String>()
  /** Clashes answered during the current save, reused if the save has to start again. */
  private val answered = HashMap<String, Pair<Conflict, Side>>()

  var isSaving = false
    private set
  var isAsking = false
    private set
  var isClosed = false
    private set
  val hasOpenClashes: Boolean get() = pendingDisk != null

  // ---------------------------------------------------------------------------------------------------------------
  // Opening and closing

  /** The project was just opened from [readBytes], the content of its file as the app read it. */
  fun opened(readBytes: ByteArray) {
    val previous = store.state
    me = (folder.read(me.id) ?: me).copy(name = me.name, computer = me.computer, app = me.app, open = true)
    baseHistory.addAll(previous.bases)
    store.knownSaves.forEach { knownSaves[it.record.version] = Owned(it.record, PersonFile(it.name, it.computer)) }
    setBase(readBytes)
    lastWritten = previous.lastWritten
    unchecked.addAll(previous.unchecked)
    previous.lastWritten?.let { unchecked.add(it) }
    toReport.addAll(previous.toReport)
    absorbed.addAll(previous.absorbed)
    persist()
    store.prune(clock(), setOfNotNull(baseFp, lastWritten))
    writeMe()
    updatePresence()
    (readDisk() as? Disk.Ok)?.let { disk ->
      lastStat = statOf(file)
      if (disk.fp == baseFp) recoverLostSaves(disk, records())
    }
  }

  fun closed() {
    if (isClosed) return
    isClosed = true
    me = me.copy(open = false)
    writeMe()
    persist()
  }

  // ---------------------------------------------------------------------------------------------------------------
  // Saving

  /**
   * Saves the open project: merges the saves of others since it was opened, asks about clashes, checks the result
   * and writes it in place. [done] gets whether it was written.
   */
  fun save(done: (Boolean) -> Unit) {
    if (isSaving || isClosed) {
      done(false)
      return
    }
    isSaving = true
    answered.clear()
    attemptSave(0) { ok ->
      isSaving = false
      done(ok)
    }
  }

  private fun attemptSave(attempt: Int, finish: (Boolean) -> Unit) {
    when (val disk = readDisk()) {
      Disk.Broken ->
        if (attempt < READ_RETRIES) {
          schedule(READ_RETRY_MS) { attemptSave(attempt + 1, finish) }
        } else {
          ui.show(Notice.Warning(WarningKind.CANT_READ))
          finish(false)
        }
      Disk.Missing -> write(project.currentBytes(), listOf(baseFp), null, emptyList(), emptyList(), emptyList(), attempt, finish)
      is Disk.Ok ->
        if (disk.fp == baseFp) {
          write(project.currentBytes(), listOf(baseFp), disk.fp, emptyList(), emptyList(), emptyList(), attempt, finish)
        } else {
          mergeAndSave(disk, attempt, finish)
        }
    }
  }

  private fun mergeAndSave(disk: Disk.Ok, attempt: Int, finish: (Boolean) -> Unit) {
    val records = records()
    if (linkedAncestor(records, disk.fp) == null) {
      // The person files of the savers, written before the project file, may not have arrived yet: wait for them.
      val now = clock()
      val first = firstSeen.getOrPut(disk.fp) { now }
      if (now - first < RECORD_WAIT_MS) {
        schedule(RECORD_RETRY_MS) { attemptSave(attempt, finish) }
        return
      }
    }
    val ancestorFp = commonAncestor(records, disk.fp, disk.document)
    val ancestor = versionBytes(ancestorFp)
    store.put(disk.bytes)
    val yours = project.currentBytes()
    val merge = ProjectMerge(readProjectXml(ancestor), readProjectXml(yours), disk.document)
    val by = saversOf(records, disk.fp, ancestorFp)
    settleClashes(merge, by, answered, finish) { result, met, choices ->
      val document = result.document
      if (document == null) {
        ui.show(Notice.Warning(WarningKind.CHECK_FAILED, result.problems.joinToString("\n")))
        finish(false)
        return@settleClashes
      }
      if (projectContent(document) != projectContent(readProjectXml(yours))) {
        project.replaceWith(writeProjectXml(document))
      }
      val settled = settledFrom(met, choices, by, records[disk.fp]?.owner?.id ?: OTHER, ancestorFp, disk.fp)
      // Based on the version the merge started from, the version merged with, and the base of the open project,
      // which is older than the first when a save of yours was replaced.
      write(project.currentBytes(), listOf(ancestorFp, disk.fp, baseFp), disk.fp, settled, by, result.incoming, attempt, finish)
    }
  }

  /** Settled clashes worth telling: those where the other person's value lost. Values of yours that lost are kept. */
  private fun settledFrom(conflicts: List<Conflict>, choices: Map<String, Side>, by: List<String>, loser: String,
                          from: String, loserVersion: String): List<Settled> {
    store.addLost(conflicts.filter { choices[it.id] == Side.THEIRS }.map {
      LostValue(clock(), it.item, it.field, it.yours ?: "(${it.kind.name.lowercase()})", by.joinToString())
    })
    return conflicts.filter { choices[it.id] == Side.YOURS }.map {
      Settled(it.id, it.item, it.field, winner = me.id, loser = loser, winnerValue = it.yours, loserValue = it.theirs,
        from = from, loserVersion = loserVersion)
    }
  }

  /**
   * Settles the clashes of [merge], asking the user, and then calls [done] with the result, the clashes met and the
   * choices. A choice can bring up a clash that the merge didn't meet before, such as a change to a task that you
   * keep and they deleted: the merge is done again after each answer, until no clash is left. Clashes already in
   * [answered] aren't asked again. A cancelled dialog calls [cancelled] with false.
   */
  private fun settleClashes(
    merge: ProjectMerge, by: List<String>, answered: MutableMap<String, Pair<Conflict, Side>>, cancelled: (Boolean) -> Unit,
    done: (MergeResult, List<Conflict>, Map<String, Side>) -> Unit,
  ) {
    val choices = HashMap<String, Side>()
    val met = mutableListOf<Conflict>()
    fun step() {
      val result = merge.merge(choices)
      if (result.conflicts.isEmpty()) {
        done(result, met, choices)
        return
      }
      val toAsk = result.conflicts.filter { answered[it.id]?.first != it }
      result.conflicts.filter { answered[it.id]?.first == it }.forEach {
        choices[it.id] = answered.getValue(it.id).second
        met.add(it)
      }
      if (toAsk.isEmpty()) {
        step()
        return
      }
      isAsking = true
      ui.askClashes(toAsk, by) { answer ->
        isAsking = false
        if (answer == null) {
          cancelled(false)
        } else {
          toAsk.forEach {
            val side = answer[it.id] ?: Side.YOURS
            answered[it.id] = it to side
            choices[it.id] = side
            met.add(it)
          }
          step()
        }
      }
    }
    step()
  }

  /** Merges, settling every clash with [side], also those that come up only with the sides chosen. */
  private fun ProjectMerge.mergeChoosing(side: (Conflict) -> Side): Pair<MergeResult, List<Conflict>> {
    val choices = HashMap<String, Side>()
    val met = mutableListOf<Conflict>()
    while (true) {
      val result = merge(choices)
      if (result.conflicts.isEmpty()) return result to met
      result.conflicts.forEach {
        choices[it.id] = side(it)
        met.add(it)
      }
    }
  }

  private fun write(
    bytes: ByteArray, basedOn: List<String>, expected: String?, settled: List<Settled>, mergedFrom: List<String>,
    changes: List<IncomingChange>, attempt: Int, finish: (Boolean) -> Unit,
  ) {
    val fp = store.put(bytes)
    // The same content saved again keeps what its earlier record says it came from.
    val earlier = me.saves.firstOrNull { it.version == fp } ?: knownSaves[fp]?.record
    val parents = (basedOn + absorbed + earlier?.basedOn.orEmpty()).distinct().filter { it != fp }
    val record = SaveRecord(fp, parents, (earlier?.settled.orEmpty() + settled + toReport).distinct(), clock())
    // Recorded before writing, so others can name the saver and the version it was based on as soon as it arrives.
    me = me.copy(saves = (me.saves.filter { it.version != fp } + record).takeLast(MAX_SAVES))
    persist(pendingWrite = fp)
    writeMe()
    try {
      project.write(bytes, expected)
    } catch (e: LostUpdateException) {
      // Someone's save landed between reading the file and writing it: start again.
      persist()
      if (attempt < WRITE_RETRIES) {
        schedule(100L + random.nextLong(500)) { attemptSave(attempt + 1, finish) }
      } else {
        ui.show(Notice.Warning(WarningKind.CANT_WRITE, e.message))
        finish(false)
      }
      return
    } catch (e: IOException) {
      persist()
      ui.show(Notice.Warning(WarningKind.CANT_WRITE, e.message))
      finish(false)
      return
    }
    setBase(bytes)
    lastWritten = fp
    lastStat = statOf(file)
    pendingDisk = null
    toReport.clear()
    absorbed.clear()
    deleteCopiesIn(fp)
    persist()
    project.isModified = false
    if (basedOn.distinct().size > 1 && mergedFrom.isNotEmpty()) ui.show(Notice.Saved(mergedFrom, changes))
    finish(true)
  }

  // ---------------------------------------------------------------------------------------------------------------
  // Watching the file

  /** Checks the project file every few seconds; reads it only when its size or modified time changed. Any thread. */
  fun checkDisk(): Disk? {
    val stat = statOf(file)
    if (stat != null && stat == lastStat) return null
    val disk = readDisk()
    if (disk is Disk.Ok) lastStat = stat
    return disk
  }

  /** Checks the file and merges a new version into the open project. */
  fun poll() {
    if (isClosed) return
    checkDisk()?.let { onDisk(it) }
    checkUnrecorded()
    checkCopies()
    if (!isSaving && !isAsking && pendingDisk == null && !project.isBusy) {
      (readDisk() as? Disk.Ok)?.takeIf { it.fp == baseFp }?.let { recoverLostSaves(it, records()) }
    }
  }

  /** Handles what [checkDisk] read. */
  fun onDisk(disk: Disk) {
    if (isClosed || isSaving || isAsking) {
      lastStat = null
      return
    }
    val now = clock()
    when (disk) {
      Disk.Missing -> {
        if (!missingNoticed) {
          missingNoticed = true
          ui.show(Notice.Warning(WarningKind.FILE_MISSING))
        }
        return
      }
      Disk.Broken -> {
        val since = brokenSince ?: now.also { brokenSince = it }
        if (now - since >= BROKEN_LIMIT_MS && !brokenNoticed) {
          brokenNoticed = true
          ui.show(Notice.Warning(WarningKind.FILE_BROKEN))
        }
        return
      }
      is Disk.Ok -> {
        missingNoticed = false
        brokenSince = null
        brokenNoticed = false
      }
    }
    if (disk.fp == baseFp || disk.fp == pendingDisk || disk.fp in failed) return
    val records = records()
    if (linkedAncestor(records, disk.fp) == null) {
      // The person files of the savers, written before the project file, may not have arrived yet.
      val first = firstSeen.getOrPut(disk.fp) { now }
      if (now - first < RECORD_WAIT_MS) {
        lastStat = null
        return
      }
    }
    if (project.isBusy) {
      lastStat = null
      return
    }
    incoming(disk, records)
  }

  /** Merges [disk], someone else's save, into the open project. */
  private fun incoming(disk: Disk.Ok, records: Map<String, Owned>) {
    val ancestorFp = commonAncestor(records, disk.fp, disk.document)
    val ancestor = versionBytes(ancestorFp)
    val replaced = lastWritten?.let { it != disk.fp && it != ancestorFp && it !in ancestors(records, disk.fp) } == true
    val wasModified = project.isModified
    val wasPending = pendingDisk != null
    val yours = project.currentBytes()
    store.put(disk.bytes)
    // Until clashes are settled, the open project keeps your values.
    val (result, clashes) = ProjectMerge(readProjectXml(ancestor), readProjectXml(yours), disk.document).mergeChoosing { Side.YOURS }
    val by = saversOf(records, disk.fp, ancestorFp)
    val document = result.document
    if (document == null) {
      failed.add(disk.fp)
      ui.show(Notice.Warning(WarningKind.CANT_MERGE, (by + result.problems).joinToString("\n")))
      return
    }
    if (projectContent(document) != projectContent(readProjectXml(yours))) {
      project.replaceWith(writeProjectXml(document))
    }
    if (clashes.isEmpty()) {
      setBase(disk.bytes)
      pendingDisk = null
      project.isModified = projectContent(readProjectXml(project.currentBytes())) != projectContent(disk.document)
    } else {
      setBase(ancestor)
      pendingDisk = disk.fp
      project.isModified = true
    }
    persist()
    if (disk.fp !in records) unrecorded.putIfAbsent(disk.fp, firstSeen[disk.fp] ?: clock())
    if (clashes.isNotEmpty()) {
      ui.show(Notice.Clashes(by, clashes.size))
    } else if (result.incoming.isNotEmpty()) {
      ui.show(Notice.Updated(by, result.incoming))
    }
    showOverruled(records, disk.fp, ancestorFp)
    val replacedSave = lastWritten?.takeIf { replaced }
    if (replacedSave != null) {
      if (wasPending || replacedSave in unchecked) {
        // The open project doesn't hold that save: one of an earlier session not merged back yet, or one whose
        // values gave way to those of a lost save until the clashes are settled. It is merged back in as a lost save.
        unchecked.add(replacedSave)
        persist()
      } else {
        // The open project holds your save; it is shared again with the next save.
        absorbed.add(replacedSave)
        persist()
        if (!wasModified && clashes.isEmpty()) save { } else ui.show(Notice.Warning(WarningKind.SAVE_REPLACED))
      }
    }

  }

  /**
   * Warns about a merged version whose save record still hasn't come after a long wait: another app saved it. The
   * record can come late, when a computer went offline after getting the file and before getting the record.
   */
  private fun checkUnrecorded() {
    if (unrecorded.isEmpty()) return
    val records = records()
    val now = clock()
    unrecorded.entries.removeIf { (fp, since) ->
      when {
        fp in records -> true
        now - since >= OTHER_APP_WAIT_MS -> { ui.show(Notice.Warning(WarningKind.OTHER_APP)); true }
        else -> false
      }
    }
  }

  /** Lines for the values of yours that the saves between [ancestorFp] and [fp] overruled. */
  private fun showOverruled(records: Map<String, Owned>, fp: String, ancestorFp: String) {
    val known = ancestors(records, ancestorFp)
    ancestors(records, fp).filter { it !in known }.mapNotNull { records[it] }.forEach { owned ->
      val lines = owned.record.settled.filter { it.loser == me.id && overruledShown.add("${owned.record.version}|${it.id}") }
      if (lines.isNotEmpty()) {
        store.addLost(lines.map { LostValue(clock(), it.item, it.field, it.loserValue, owned.owner.name) })
        ui.show(Notice.Overruled(owned.owner.name, owned.record.version, lines))
      }
    }
  }

  // ---------------------------------------------------------------------------------------------------------------
  // Clashes and overruled values

  /** Settles the clashes between unsaved changes and a save merged into the open project (the Resolve button). */
  fun resolve(done: (Boolean) -> Unit = {}) {
    val pending = pendingDisk
    if (pending == null || isSaving || isAsking || isClosed) {
      done(false)
      return
    }
    val disk = readDisk() as? Disk.Ok
    if (disk == null) {
      done(false)
      return
    }
    val records = records()
    val yours = project.currentBytes()
    val from = baseFp
    val merge = ProjectMerge(readProjectXml(baseBytes), readProjectXml(yours), disk.document)
    val by = saversOf(records, disk.fp, from)
    settleClashes(merge, by, HashMap(), done) { result, met, choices ->
      val document = result.document
      if (document == null) {
        ui.show(Notice.Warning(WarningKind.CHECK_FAILED, result.problems.joinToString("\n")))
        done(false)
        return@settleClashes
      }
      project.replaceWith(writeProjectXml(document))
      store.put(disk.bytes)
      setBase(disk.bytes)
      pendingDisk = null
      toReport.addAll(settledFrom(met, choices, by, records[disk.fp]?.owner?.id ?: OTHER, from, disk.fp))
      project.isModified = projectContent(readProjectXml(project.currentBytes())) != projectContent(disk.document)
      persist()
      done(true)
    }
  }

  /**
   * Puts back values of yours that a save overruled ([ids] of the clashes settled in the version [version]). It is
   * an ordinary edit: the next save shares it, and tells the person who overruled them.
   */
  fun restoreMine(version: String, ids: Collection<String>): Boolean {
    val owned = records()[version]
    val theirs = store.get(version)?.let { readProjectXml(it) }
    val lines = owned?.record?.settled.orEmpty().filter { it.id in ids && it.loser == me.id }
    fun failed(): Boolean {
      ui.show(Notice.Warning(WarningKind.RESTORE_FAILED))
      return false
    }
    if (owned == null || theirs == null || lines.isEmpty()) return failed()
    var document = readProjectXml(project.currentBytes())
    // Each clash was settled in a merge of two versions: that merge again, with your choice for these clashes.
    for ((versions, group) in lines.groupBy { it.from to it.loserVersion }) {
      val decided = versions.first?.let { store.get(it) } ?: return failed()
      val mine = versions.second?.let { store.get(it) } ?: return failed()
      val groupIds = group.map { it.id }.toSet()
      val (again, clashes) = ProjectMerge(readProjectXml(decided), readProjectXml(mine), theirs)
        .mergeChoosing { if (it.id in groupIds) Side.YOURS else Side.THEIRS }
      if (clashes.none { it.id in groupIds }) return failed()
      val restored = again.document ?: return failed()
      // Only the difference goes into the open project; what you changed there since stays.
      document = ProjectMerge(theirs, document, restored).mergeChoosing { Side.YOURS }.first.document ?: return failed()
    }
    project.replaceWith(writeProjectXml(document))
    project.isModified = true
    // Reported with your next save; the one who overruled you can restore theirs in turn, from the same merge.
    toReport.addAll(lines.map {
      it.copy(winner = me.id, loser = owned.owner.id, winnerValue = it.loserValue, loserValue = it.winnerValue, loserVersion = version)
    })
    persist()
    return true
  }


  // ---------------------------------------------------------------------------------------------------------------
  // Replaced saves and conflict copies

  /**
   * Saves of this app that never made it into the file, because another save replaced them or OneDrive turned them
   * into conflict copies, are merged back into the open project; clashes with others' saves are settled as usual,
   * and only then is anything written. [disk] is the file's content, which is the base of the open project.
   */
  private fun recoverLostSaves(disk: Disk.Ok, records: Map<String, Owned>) {
    val theirs = ancestors(records, disk.fp)
    val known = HashSet<String>().apply {
      addAll(ancestors(records, baseFp))
      absorbed.forEach { addAll(ancestors(records, it)) }
      // A save of this session that another replaced is merged back in when that save arrives.
      lastWritten?.takeIf { it !in unchecked }?.let { addAll(ancestors(records, it)) }
    }
    val lost = LinkedHashMap<String, ByteArray>()
    unchecked.forEach { fp -> store.get(fp)?.let { lost[fp] = it } }
    copies().forEach { copy ->
      val bytes = try {
        copy.readBytes()
      } catch (e: IOException) {
        return@forEach
      }
      val fp = fingerprint(bytes)
      if (me.saves.any { it.version == fp }) {
        store.put(bytes)
        lost[fp] = bytes
      }
    }
    lost.keys.removeAll { it in theirs || it in known }
    // A save that a later lost save was based on is in it already.
    val latest = lost.keys.firstOrNull { fp -> lost.keys.none { other -> other != fp && fp in ancestors(records, other) } }
    if (latest == null) {
      if (unchecked.isNotEmpty()) {
        unchecked.clear()
        persist()
      }
      return
    }
    // A lost save that the open project never held, such as one of an earlier session: what you changed since was
    // changed without it, so it waits for your save, and then clashes with your changes are asked about.
    if (project.isModified && latest !in sessionVersions) return
    val ancestorFp = nearestCommon(records, ancestors(records, latest), theirs) { store.has(it) } ?: run {
      // The person files of the file's savers may not have arrived yet: wait for them, as saving does; then the
      // version of your lost save's own history nearest to the file.
      val now = clock()
      if (now - firstSeen.getOrPut(disk.fp) { now } < RECORD_WAIT_MS) return
      closestVersion(records, ancestors(records, latest).filter { it != latest }, disk.document, except = disk.fp, onlyThese = true)
    } ?: return
    val ancestor = readProjectXml(store.get(ancestorFp) ?: return)
    val wasModified = project.isModified
    // Your lost save over the file's version, keeping your values until the clashes are settled...
    val (lostSave, clashes) = ProjectMerge(ancestor, readProjectXml(lost.getValue(latest)), disk.document).mergeChoosing { Side.YOURS }
    val recovered = lostSave.document ?: return
    // ...then what you changed in the open project since, which is newer than the lost save.
    val document = ProjectMerge(disk.document, readProjectXml(project.currentBytes()), recovered).mergeChoosing { Side.YOURS }
      .first.document ?: return
    project.replaceWith(writeProjectXml(document))
    absorbed.add(latest)
    ancestors(records, latest).let { merged -> unchecked.removeAll { it in merged } }
    if (clashes.isEmpty()) {
      setBase(disk.bytes)
      pendingDisk = null
    } else {
      setBase(store.get(ancestorFp)!!)
      pendingDisk = disk.fp
    }
    project.isModified = true
    persist()
    ui.show(Notice.Warning(WarningKind.SAVE_REPLACED))
    if (clashes.isNotEmpty()) {
      ui.show(Notice.Clashes(saversOf(records, disk.fp, ancestorFp), clashes.size))
    } else if (!wasModified) {
      // Shared again, as you meant it to be.
      save { }
    }
  }

  /** Conflict copies of the project file next to it, such as gen5-LAPTOP-7.gan made by OneDrive. */
  private fun copies(): List<File> {
    val stem = file.nameWithoutExtension
    return file.absoluteFile.parentFile?.listFiles { f ->
      f.isFile && f.name != file.name && f.name.endsWith(".${file.extension}") &&
        (f.name.startsWith("$stem-") || f.name.startsWith("$stem ("))
    }?.toList() ?: emptyList()
  }

  /** Tells about copies made by other computers that have waited an hour for their owner to merge them. */
  private fun checkCopies() {
    val now = clock()
    val records by lazy { records() }
    copies().filter { it.name !in waitingCopiesNoticed }.forEach { copy ->
      // The modified time was set on this computer when the copy arrived here.
      if (now - copy.lastModified() < COPY_WAIT_MS) return@forEach
      val fp = try {
        fingerprint(copy.readBytes())
      } catch (e: IOException) {
        return@forEach
      }
      val owner = records[fp]?.owner ?: return@forEach
      if (owner.id == me.id) return@forEach
      waitingCopiesNoticed.add(copy.name)
      ui.show(Notice.Warning(WarningKind.COPY_WAITING, "${copy.name}: ${owner.name} on ${owner.computer}"))
    }
  }

  /** Deletes the conflict copies of this app's saves that the version [fp], just written, includes. */
  private fun deleteCopiesIn(fp: String) {
    val records = records()
    val included = ancestors(records, fp)
    copies().forEach { copy ->
      val copyFp = try {
        fingerprint(copy.readBytes())
      } catch (e: IOException) {
        return@forEach
      }
      if (copyFp in included && me.saves.any { it.version == copyFp }) copy.delete()
    }
  }

  // ---------------------------------------------------------------------------------------------------------------
  // Presence

  /** Every 30 seconds while the project is open: tells others this app is still here, and looks who else is. */
  fun heartbeat() {
    if (isClosed) return
    me = me.copy(open = true, counter = me.counter + 1)
    writeMe()
    updatePresence()
  }

  fun updatePresence() {
    val now = clock()
    val others = folder.readAll().values.filter { it.id != me.id }.map { person ->
      val seen = observed[person.id]
      if (seen == null || seen.first != person.counter) observed[person.id] = person.counter to now
      val lastSeen = observed.getValue(person.id).second
      Presence(person.id, person.name, person.computer, person.open && now - lastSeen < PRESENCE_LIMIT_MS, lastSeen)
    }
    ui.showPresence(others.sortedBy { it.name.lowercase() })
  }

  private fun writeMe() {
    try {
      folder.write(me)
    } catch (e: IOException) {
      // Presence is a convenience: merging doesn't depend on it.
    }
  }

  // ---------------------------------------------------------------------------------------------------------------
  // Versions and their history

  /** A save record with the person who saved it. */
  class Owned(val record: SaveRecord, val owner: PersonFile)

  /** Every recorded save in the sharing folder, by version. */
  private fun records(): Map<String, Owned> {
    val result = HashMap<String, Owned>(knownSaves)
    var learned = false
    (folder.readAll() + (me.id to me)).values.forEach { person ->
      person.saves.forEach {
        val owned = combined(result[it.version], Owned(it, person))
        result[it.version] = owned
        if (knownSaves.put(it.version, owned) == null) learned = true
      }
    }
    if (learned) {
      val now = clock()
      val seen = store.knownSaves.associate { it.record.version to it.seen }
      store.knownSaves = knownSaves.values.map { KnownSave(it.record, it.owner.name, it.owner.computer, seen[it.record.version] ?: now) }
    }
    return result
  }

  /**
   * The record of a version that two people saved: one who opened a version and saved it unchanged before its
   * saver's record arrived records it without the versions it came from. Their parents are combined, and the saver
   * named is the one whose record has them.
   */
  private fun combined(earlier: Owned?, next: Owned): Owned {
    if (earlier == null || earlier.owner.id == next.owner.id) return next
    val (first, other) = if (earlier.record.basedOn.isNotEmpty() || next.record.basedOn.isEmpty()) earlier to next else next to earlier
    val version = next.record.version
    return Owned(first.record.copy(
      basedOn = (first.record.basedOn + other.record.basedOn).distinct().filter { it != version },
      settled = (first.record.settled + other.record.settled).distinct(),
    ), first.owner)
  }

  /** The version [fp] and those it came from, as the save records known here say. For the tests. */
  internal fun historyOf(fp: String): List<String> = ancestors(records(), fp).toList()

  /** [fp] and the versions it was based on, nearest first. */
  private fun ancestors(records: Map<String, Owned>, fp: String): LinkedHashSet<String> {
    val result = LinkedHashSet<String>()
    val queue = ArrayDeque(listOf(fp))
    while (queue.isNotEmpty()) {
      val next = queue.removeFirst()
      if (result.add(next)) records[next]?.record?.basedOn?.let { queue.addAll(it) }
    }
    return result
  }

  /**
   * The version to merge [fp] with: the nearest one that both it and the open project come from, so that a save of
   * yours that it replaced is not taken for something it deleted. A version of unknown origin is merged with the base.
   */
  private fun commonAncestor(records: Map<String, Owned>, fp: String, document: XmlDocument? = null): String {
    linkedAncestor(records, fp)?.let { return it }
    val mine = ancestors(records, baseFp)
    if (document == null) return baseFp
    // A save of unknown origin, or one whose records are gone: the nearest version the open project knows.
    // Never the version itself, which would make its changes look like nobody's.
    val closest = if (fp !in records) closestVersion(records, mine, document, except = fp)
      else closestVersion(records, baseHistory.reversed(), document, except = fp, onlyThese = true)
    return closest ?: baseFp
  }

  /** The nearest version that both [fp] and the open project come from, as the save records tell; null if none. */
  private fun linkedAncestor(records: Map<String, Owned>, fp: String): String? {
    val theirs = ancestors(records, fp)
    val mine = ancestors(records, baseFp)
    return nearestCommon(records, mine, theirs) { it == baseFp || store.has(it) }
  }

  /**
   * Of the versions in both [mine] and [theirs] that [usable] accepts, one that none of the others comes from, so the
   * merge starts from the latest version both sides share; null if there is none. A merged save lists the version
   * its merge started from among its parents, so the nearest common version by steps can be a much older one.
   */
  private fun nearestCommon(records: Map<String, Owned>, mine: Collection<String>, theirs: Set<String>, usable: (String) -> Boolean): String? {
    val common = mine.filter { it in theirs && usable(it) }
    if (common.size <= 1) return common.firstOrNull()
    val older = HashSet<String>()
    val queue = ArrayDeque<String>()
    common.forEach { fp -> records[fp]?.record?.basedOn?.let { queue.addAll(it) } }
    while (queue.isNotEmpty()) {
      val next = queue.removeFirst()
      if (older.add(next)) records[next]?.record?.basedOn?.let { queue.addAll(it) }
    }
    return common.firstOrNull { it !in older } ?: common.first()
  }

  /**
   * For a version of unknown origin, such as a save by the official GanttProject: the version it differs from
   * least, among those of the open project's history and the latest this app has seen. Merged with it, a save of
   * yours that it never saw isn't taken for something it deleted.
   */
  private fun closestVersion(records: Map<String, Owned>, mine: Collection<String>, document: XmlDocument, except: String, onlyThese: Boolean = false): String? {
    val target = contentLines(projectContent(document))
    // A save of yours that nobody has built on can't be told to be in a version of unknown history: OneDrive may
    // have made a copy of it, or another save replaced it. Merged with a version from before it, your changes stay,
    // or are asked about; merged with a version that has them, they would be undone without asking.
    val unsure = unconfirmed(records)
    fun pick(avoid: Set<String>): Set<String> {
      fun usable(fp: String) = fp != except && fp !in avoid && (fp == baseFp || store.has(fp))
      return LinkedHashSet<String>().apply {
        if (!onlyThese && usable(baseFp)) add(baseFp)
        addAll(mine.filter(::usable).take(CLOSEST_CANDIDATES * (if (onlyThese) 3 else 1)))
        if (!onlyThese) addAll(store.versionFiles().map { it.nameWithoutExtension }.filter(::usable).take(CLOSEST_CANDIDATES))
      }
    }
    // If every version is in doubt, the oldest: the most is asked, nothing of yours is undone.
    val candidates = pick(unsure).ifEmpty {
      setOfNotNull(mine.lastOrNull { it != except && (it == baseFp || store.has(it)) })
    }
    return candidates.minByOrNull { fp ->
      val lines = contentLines(projectContent(readProjectXml(versionBytes(fp))))
      (lines.keys + target.keys).sumOf { kotlin.math.abs((lines[it] ?: 0) - (target[it] ?: 0)) }
    }
  }

  /** Your saves that no save of someone else comes from, and the versions that come from them. */
  private fun unconfirmed(records: Map<String, Owned>): Set<String> {
    val confirmed = HashSet<String>()
    val queue = ArrayDeque<String>()
    records.values.filter { it.owner.id != me.id }.forEach { queue.add(it.record.version) }
    while (queue.isNotEmpty()) {
      val next = queue.removeFirst()
      if (confirmed.add(next)) records[next]?.record?.basedOn?.let { queue.addAll(it) }
    }
    val children = HashMap<String, MutableList<String>>()
    records.values.forEach { owned -> owned.record.basedOn.forEach { children.getOrPut(it) { mutableListOf() }.add(owned.record.version) } }
    val result = HashSet<String>()
    records.values.filter { it.owner.id == me.id && it.record.version !in confirmed }.forEach { queue.add(it.record.version) }
    while (queue.isNotEmpty()) {
      val next = queue.removeFirst()
      if (result.add(next)) children[next]?.let { queue.addAll(it) }
    }
    return result
  }

  private fun contentLines(content: String): Map<String, Int> = content.lines().groupingBy { it }.eachCount()

  /** The names of the people whose saves are in [fp] and not in [ancestorFp]; "someone" for an unknown save. */
  private fun saversOf(records: Map<String, Owned>, fp: String, ancestorFp: String): List<String> {
    val known = ancestors(records, ancestorFp)
    val names = ancestors(records, fp).filter { it !in known }.mapNotNull { records[it]?.owner }
      .filter { it.id != me.id }.map { it.name }.distinct()
    return names.ifEmpty { listOf(OTHER) }
  }

  private fun versionBytes(fp: String): ByteArray = if (fp == baseFp) baseBytes else store.get(fp) ?: baseBytes

  private fun setBase(bytes: ByteArray) {
    baseBytes = bytes
    baseFp = store.put(bytes)
    sessionVersions.add(baseFp)
    if (baseHistory.lastOrNull() != baseFp) baseHistory.add(baseFp)
    while (baseHistory.size > MAX_BASES) baseHistory.removeAt(0)
  }

  private fun persist(pendingWrite: String? = null) {
    store.state = StoreState(baseFp, lastWritten, pendingWrite, toReport.toList(), absorbed.toList(), baseHistory.toList(), unchecked.toList())
  }

  private fun readDisk(): Disk {
    if (!file.exists()) return Disk.Missing
    val bytes = try {
      file.readBytes()
    } catch (e: IOException) {
      return Disk.Broken
    }
    val document = try {
      readProjectXml(bytes).takeIf { it.documentElement?.tagName == "project" }
    } catch (e: Exception) {
      null
    } ?: return Disk.Broken
    return Disk.Ok(bytes, fingerprint(bytes), document)
  }

  companion object {
    const val POLL_MS = 5_000L
    const val HEARTBEAT_MS = 30_000L
    const val PRESENCE_LIMIT_MS = 120_000L
    const val RECORD_WAIT_MS = 120_000L
    const val OTHER_APP_WAIT_MS = 600_000L
    const val BROKEN_LIMIT_MS = 600_000L
    const val COPY_WAIT_MS = 3_600_000L
    const val READ_RETRY_MS = 500L
    const val RECORD_RETRY_MS = 1_000L
    const val READ_RETRIES = 20
    const val WRITE_RETRIES = 20
    const val MAX_SAVES = 50
    const val MAX_BASES = 200
    const val CLOSEST_CANDIDATES = 10
    /** The name of a saver who left no person file. */
    const val OTHER = "someone"

    private fun statOf(file: File): Pair<Long, Long>? = if (file.exists()) file.length() to file.lastModified() else null

    /**
     * Before a project file is opened: if this app crashed while writing it and left it unreadable, writes again
     * what it was writing. Returns whether it did.
     */
    fun repairBeforeOpen(file: File, store: SharingStore): Boolean {
      val pending = store.state.pendingWrite ?: return false
      val readable = try {
        readProjectXml(file.readBytes()).documentElement?.tagName == "project"
      } catch (e: Exception) {
        false
      }
      if (readable) return false
      val bytes = store.get(pending) ?: return false
      return try {
        writeInPlace(file, bytes, null)
        store.state = store.state.copy(pendingWrite = null)
        true
      } catch (e: IOException) {
        false
      }
    }
  }
}
