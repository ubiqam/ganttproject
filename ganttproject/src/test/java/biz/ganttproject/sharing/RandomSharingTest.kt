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

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.fail
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.random.Random

/**
 * Three people edit and save a shared project at random, through a fake OneDrive that delays files, delivers them
 * out of order and half-written, makes conflict copies and silently replaces saves, while laptops go offline and
 * apps restart. When everything has synced, every app holds the same project, and every edit is in it, or was
 * replaced by someone who saw it, or was settled by someone who was asked.
 */
class RandomSharingTest {
  @TempDir
  lateinit var dir: File

  private class Edit(val uid: String, val value: String, val replaced: String?, val step: Int)

  @Test
  fun `random teamwork through a fake OneDrive ends with everyone holding the same project and no work lost silently`() {
    val stats = HashMap<String, Int>()
    val first = (System.getenv("SHARING_FIRST_ROUND") ?: "0").toInt()
    val rounds = (System.getenv("SHARING_ROUNDS") ?: "$ROUNDS").toInt()
    (first until first + rounds).forEach { round ->
      val started = System.currentTimeMillis()
      runRound(round, File(dir, "round$round"), stats)
      (System.currentTimeMillis() - started).let { if (it > 2000) println("round $round took $it ms") }
      File(dir, "round$round").deleteRecursively()
    }
    println("Random teamwork, $rounds rounds: ${stats.toSortedMap()}")
    listOf("conflict copy", "replaced save", "half-written", "clash asked", "restart", "offline", "overruled", "restored")
      .forEach { assertTrue((stats[it] ?: 0) > 0, "never happened: $it (${stats.toSortedMap()})") }
  }

  private fun runRound(round: Int, root: File, stats: MutableMap<String, Int>) {
    val random = Random(round)
    val clock = FakeClock()
    val cloud = FakeCloud()
    val names = listOf("Alice", "Bob", "Carol")
    val computers = names.map { FakeComputer("PC-$it", cloud, File(root, "PC-$it").apply { mkdirs() }) }
    File(computers[0].root, "plan.gan").writeBytes(SAMPLE.trim().toByteArray())
    computers.forEach { it.sync() }
    val appsDir = File(root, "apps")
    val apps = names.zip(computers).map { (n, c) -> FakeApp(c, n, appsDir, clock) }.toMutableList()
    apps.forEach { it.open() }
    val trace = mutableListOf<String>()

    val edits = mutableListOf<Edit>()
    val decidedValues = HashSet<String>()
    /** For each task, the steps at which a clash about its deletion was settled. */
    val decidedDeletions = HashMap<String, MutableList<Int>>()
    var currentStep = 0
    val knowinglyRemoved = HashSet<String>()
    var counter = 0
    fun count(what: String) {
      stats[what] = (stats[what] ?: 0) + 1
    }

    fun answer(app: FakeApp) {
      app.ui.answer = { list ->
        count("clash asked")
        list.forEach { c ->
          if (c.kind == Conflict.Kind.DELETED) decidedDeletions.getOrPut(c.id.split(":")[1]) { mutableListOf() }.add(currentStep)
          listOfNotNull(c.yours, c.theirs).forEach { decidedValues.add(it) }
        }
        if (random.nextInt(10) == 0) null else list.associate { it.id to if (random.nextBoolean()) Side.YOURS else Side.THEIRS }
      }
    }
    apps.forEach { answer(it) }

    fun randomEdit(app: FakeApp) {
      val document = app.document
      val tasks = document.elements("task")
      when (random.nextInt(10)) {
        in 0..4 -> tasks.randomOrNull(random)?.let { task ->
          val value = "v${++counter}"
          edits.add(Edit(task.getAttribute("uid"), value, task.getAttribute("name"), currentStep))
          app.edit { task(task.getAttribute("uid")).setAttribute("name", value) }
        }
        in 5..6 -> tasks.randomOrNull(random)?.let { task ->
          app.edit { task(task.getAttribute("uid")).setAttribute("duration", (1 + random.nextInt(9)).toString()) }
        }
        7, 8 -> {
          val value = "v${++counter}"
          val uid = "n$counter"
          val number = (tasks.maxOfOrNull { it.getAttribute("id").toInt() } ?: 0) + 1
          edits.add(Edit(uid, value, null, currentStep))
          app.edit {
            val parent = if (random.nextBoolean()) tasksElement() else taskOrNull("c") ?: tasksElement()
            addTask(parent, number, uid, value)
          }
        }
        else -> tasks.filter { it.getElementsByTagName("task").length == 0 && it.getAttribute("uid") != "c" }.randomOrNull(random)?.let { task ->
          knowinglyRemoved.add(task.getAttribute("name"))
          app.edit { removeTask(task.getAttribute("uid")) }
        }
      }
    }

    val watch = System.getProperty("sharing.watch") ?: System.getenv("SHARING_WATCH")
    val lastSeen = HashMap<String, String?>()
    fun look(step: String) {
      if (watch == null) return
      val views = apps.map { it.person to it.document } + listOfNotNull(cloud.files["plan.gan"]?.let { "cloud" to readProjectXml(it.bytes) }) +
        apps.map { "${it.person}-file" to (try { readProjectXml(it.file.readBytes()) } catch (e: Exception) { null }) }.filter { it.second != null }.map { it.first to it.second!! }
      views.forEach { (who, doc) ->
        val now = doc.taskOrNull(watch)?.getAttribute("name")
        if (lastSeen[who] != now || !lastSeen.containsKey(who)) {
          trace.add("$step: $who sees $now")
          lastSeen[who] = now
        }
      }
    }
    repeat(STEPS) { step ->
      currentStep = step
      val index = random.nextInt(apps.size)
      val app = apps[index]
      val action = random.nextInt(20)
      if (watch != null) trace.add("step $step ${app.person} action $action modified=${app.project.isModified} pending=${app.session.hasOpenClashes} online=${app.computer.online}")
      val noticesBefore = app.ui.notices.size
      val askedBefore = app.ui.asked.size
      when (action) {
        in 0..5 -> randomEdit(app)
        6, 7, 8 -> {
          if (random.nextInt(8) == 0) {
            count("replaced save")
            app.project.betweenCheckAndWrite = { app.computer.download(only = "plan.gan") }
          }
          app.save()
        }
        9 -> app.computer.upload()
        10 -> if (random.nextInt(4) == 0) {
          count("half-written")
          app.computer.download(halfOf = "plan.gan")
        } else app.computer.download()
        11 -> app.computer.download(only = listOf("plan.gan", "plan sharing/${app.session.myId}.json").random(random))
        12, 13 -> app.poll()
        14 -> {
          app.computer.online = !app.computer.online
          if (!app.computer.online) count("offline")
        }
        15 -> clock.advance(random.nextLong(20_000))
        16 -> if (app.session.hasOpenClashes) app.session.resolve()
        17 -> app.ui.notices.filterIsInstance<Notice.Overruled>().lastOrNull()?.let { overruled ->
          count("overruled")
          if (random.nextBoolean() && app.session.restoreMine(overruled.version, overruled.lines.map { it.id })) count("restored")
          app.ui.notices.remove(overruled)
        }
        18 -> if (random.nextInt(4) == 0 && !app.project.isModified) {
          count("restart")
          app.session.closed()
          apps[index] = FakeApp(app.computer, app.person, appsDir, clock).also { answer(it); it.open() }
        }
        else -> app.session.heartbeat()
      }
      if (cloud.files.keys.any { it.startsWith("plan-") }) count("conflict copy")
      if (watch != null) {
        app.ui.notices.drop(noticesBefore).forEach { trace.add("   notice ${it.toString().take(200)}") }
        app.ui.asked.drop(askedBefore).forEach { trace.add("   asked ${it.map { c -> "${c.id} y=${c.yours} t=${c.theirs}" }}") }
        look("step $step")
      }
    }

    // Everyone back online; sync, refresh and save until nothing changes.
    apps.forEach { it.computer.online = true }
    var settled = false
    for (attempt in 0 until 30) {
      currentStep = STEPS + attempt
      repeat(2) { apps.forEach { it.computer.sync() } }
      look("settle $attempt synced")
      apps.forEach { a -> val n = a.ui.notices.size; a.poll(); a.ui.notices.drop(n).forEach { trace.add("   ${a.person} poll notice ${it.toString().take(300)}") } }
      look("settle $attempt polled")
      // Overruled values are restored now and then, at first; the restored values are then saved and settled again.
      if (attempt < 3) apps.forEach { app ->
        app.ui.notices.filterIsInstance<Notice.Overruled>().forEach { overruled ->
          count("overruled")
          if (random.nextBoolean() && app.session.restoreMine(overruled.version, overruled.lines.map { it.id })) count("restored")
          app.ui.notices.remove(overruled)
        }
      }
      apps.filter { it.project.isModified || it.session.hasOpenClashes }.forEach { app ->
        trace.add("   ${app.person} saves")
        app.ui.answer = { list -> list.associate { it.id to Side.YOURS }.also { list.forEach { c -> listOfNotNull(c.yours, c.theirs).forEach { v -> decidedValues.add(v) }; if (c.kind == Conflict.Kind.DELETED) decidedDeletions.getOrPut(c.id.split(":")[1]) { mutableListOf() }.add(currentStep) } } }
        val n = app.ui.notices.size
        app.save()
        app.ui.notices.drop(n).forEach { trace.add("   ${app.person} save notice ${it.toString().take(300)}") }
        look("settle $attempt ${app.person} saved")
      }
      clock.advance(1_000)
      repeat(2) { apps.forEach { it.computer.sync() } }
      apps.forEach { it.poll() }
      val disk = cloud.files["plan.gan"]!!.bytes
      if (apps.none { it.project.isModified || it.session.hasOpenClashes } && cloud.files.keys.none { it.startsWith("plan-") } &&
        apps.all { it.file.readBytes().contentEquals(disk) && projectContent(it.document) == projectContent(readProjectXml(disk)) }) {
        settled = true
        break
      }
    }
    if (!settled) {
      if (watch != null) println(trace.joinToString("\n"))
      fail("round $round didn't settle: ${apps.map { "${it.person} warnings=${it.ui.warnings()} modified=${it.project.isModified} clashes=${it.session.hasOpenClashes}" }}, files ${cloud.files.keys}")
    }
    // Every version of the file is one of the apps' saves.
    val mainFp = fingerprint(cloud.files["plan.gan"]!!.bytes)
    assertTrue(apps.any { app -> SharingFolder.of(app.file).readAll().values.any { p -> p.saves.any { it.version == mainFp } } }, "round $round: no record of the file's version")
    if (watch != null && apps.any { app -> app.ui.warnings().any { it == WarningKind.OTHER_APP || it == WarningKind.CANT_MERGE } }) println(trace.joinToString("\n"))
    apps.forEach { app -> assertTrue(app.ui.warnings().none { it == WarningKind.OTHER_APP || it == WarningKind.CANT_MERGE }, "round $round ${app.person}: ${app.ui.notices.filterIsInstance<Notice.Warning>()}") }

    // No work lost silently.
    val final = readProjectXml(cloud.files["plan.gan"]!!.bytes)
    for (edit in edits) {
      val now = final.taskOrNull(edit.uid)?.getAttribute("name")
      val ok = now == edit.value ||
        edits.any { it.uid == edit.uid && it.replaced == edit.value } ||
        edit.value in decidedValues ||
        (decidedDeletions[edit.uid]?.any { it >= edit.step } == true) ||
        // Deleting the task was a choice made by someone who saw the value; the task may come back through a clash.
        edit.value in knowinglyRemoved
      if (!ok) {
        if (watch != null) println(trace.joinToString("\n"))
        fail("round $round: ${edit.value} on ${edit.uid} was lost silently; now $now")
      }
    }
    assertEquals(projectContent(final), projectContent(apps[0].document))
  }

  private fun <T> List<T>.randomOrNull(random: Random): T? = if (isEmpty()) null else random(random)

  companion object {
    const val ROUNDS = 60
    const val STEPS = 250
  }
}
