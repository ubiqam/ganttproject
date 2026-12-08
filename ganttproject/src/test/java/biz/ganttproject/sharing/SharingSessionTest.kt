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
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import org.w3c.dom.Document as XmlDocument

/**
 * Two and three apps sharing a project through a fake OneDrive: safe save, refresh, clashes, overruled values,
 * conflict copies, replaced saves, offline work, saves by other apps, broken files and presence. See the stage 1
 * design, "How it works", "When two people disagree" and "Safety".
 */
class SharingSessionTest {
  @TempDir
  lateinit var dir: File
  private val clock = FakeClock()
  private val cloud = FakeCloud()

  private fun computer(name: String) = FakeComputer(name, cloud, File(dir, name).apply { mkdirs() })

  /** The people, each on their own computer, with the shared sample project open. */
  private fun team(vararg people: String, project: String = SAMPLE.trim()): List<FakeApp> {
    val computers = people.map { computer("PC-$it") }
    File(computers[0].root, "plan.gan").writeBytes(project.toByteArray())
    computers.forEach { it.sync() }
    val apps = people.zip(computers).map { (person, computer) -> FakeApp(computer, person, File(dir, "apps"), clock) }
    apps.forEach { it.open() }
    syncAll(apps)
    return apps
  }

  private fun syncAll(apps: List<FakeApp>) = repeat(2) { apps.forEach { it.computer.sync() } }

  private fun FakeApp.disk(): XmlDocument = readProjectXml(file.readBytes())
  private fun XmlDocument.name(uid: String): String = task(uid).getAttribute("name")
  private fun FakeApp.syncAndPoll() {
    computer.sync()
    poll()
  }

  // ---------------------------------------------------------------------------------------------------------------
  // Saving

  @Test
  fun `a save when nobody else saved writes the project as it is`() {
    val (alice) = team("Alice")
    alice.edit { task("a").setAttribute("name", "Design v2") }
    assertTrue(alice.save())
    assertEquals("Design v2", alice.disk().name("a"))
    assertFalse(alice.project.isModified)
    assertTrue(alice.ui.notices.isEmpty(), "${alice.ui.notices}")
    val record = SharingFolder.of(alice.file).readAll().getValue(alice.session.myId).saves.last()
    assertEquals(fingerprint(alice.file.readBytes()), record.version)
  }

  @Test
  fun `a save after others saved merges their changes in first`() {
    val (alice, bob) = team("Alice", "Bob")
    alice.edit { task("a").setAttribute("name", "Design v2") }
    assertTrue(alice.save())
    alice.computer.sync()
    bob.computer.sync()
    bob.edit { task("b").setAttribute("duration", "8") }
    assertTrue(bob.save())
    val disk = bob.disk()
    assertEquals("Design v2", disk.name("a"))
    assertEquals("8", disk.task("b").getAttribute("duration"))
    assertEquals(listOf("Alice"), bob.ui.last<Notice.Saved>()!!.mergedFrom)
    assertEquals("Design v2", bob.document.name("a"), "the window shows what was saved")
  }

  @Test
  fun `a clash at save time is asked of the second saver only, and cancel writes nothing`() {
    val (alice, bob) = team("Alice", "Bob")
    alice.edit { task("a").setAttribute("name", "Alice's design") }
    bob.edit { task("a").setAttribute("name", "Bob's design") }
    assertTrue(alice.save())
    assertTrue(alice.ui.asked.isEmpty())
    alice.computer.sync()
    bob.computer.download()
    val before = bob.file.readBytes()
    bob.ui.answer = { null }
    assertFalse(bob.save())
    assertEquals(listOf("task:a:name"), bob.ui.asked.single().map { it.id })
    assertTrue(before.contentEquals(bob.file.readBytes()), "cancel writes nothing")
    assertTrue(bob.project.isModified)
    assertEquals("Bob's design", bob.document.name("a"))
  }

  @Test
  fun `a file that can't be written leaves the project open and unsaved`() {
    val (alice) = team("Alice")
    alice.edit { task("a").setAttribute("name", "Design v2") }
    alice.project.readOnly = true
    assertFalse(alice.save())
    assertEquals(listOf(WarningKind.CANT_WRITE), alice.ui.warnings())
    assertTrue(alice.project.isModified)
    assertEquals("Design", alice.disk().name("a"))
  }

  @Test
  fun `a save landing while you answer the dialog is merged too, and asks only about new clashes`() {
    val (alice, bob, carol) = team("Alice", "Bob", "Carol")
    alice.edit { task("a").setAttribute("name", "Alice's design") }
    bob.edit { task("a").setAttribute("name", "Bob's design"); task("b").setAttribute("name", "Bob's build") }
    carol.edit { task("b").setAttribute("name", "Carol's build"); task("d").setAttribute("name", "Carol's docs") }
    assertTrue(alice.save())
    alice.computer.sync()
    carol.computer.sync()
    bob.computer.download()
    // While Bob answers about Alice's clash, Carol's save (which has Alice's) arrives.
    assertTrue(carol.save())
    carol.computer.sync()
    bob.ui.whileAsking = { bob.computer.download() }
    assertTrue(bob.save())
    assertEquals(listOf(listOf("task:a:name"), listOf("task:b:name")), bob.ui.asked.map { list -> list.map { it.id } })
    val disk = bob.disk()
    assertEquals("Bob's design", disk.name("a"))
    assertEquals("Bob's build", disk.name("b"))
    assertEquals("Carol's docs", disk.name("d"))
  }

  // ---------------------------------------------------------------------------------------------------------------
  // Refreshing

  @Test
  fun `others' saves arrive in the open project on their own`() {
    val (alice, bob) = team("Alice", "Bob")
    alice.edit { task("a").setAttribute("name", "Design v2") }
    assertTrue(alice.save())
    alice.computer.sync()
    bob.syncAndPoll()
    assertEquals("Design v2", bob.document.name("a"))
    assertFalse(bob.project.isModified)
    val updated = bob.ui.last<Notice.Updated>()!!
    assertEquals(listOf("Alice"), updated.by)
    assertEquals("Design v2", updated.changes.single().new)
    // Nothing more arrives, nothing changes.
    bob.syncAndPoll()
    assertEquals(1, bob.ui.notices.size)
  }

  @Test
  fun `others' saves merge into unsaved changes, which stay`() {
    val (alice, bob) = team("Alice", "Bob")
    bob.edit { task("b").setAttribute("name", "Bob's build") }
    alice.edit { task("a").setAttribute("name", "Alice's design") }
    assertTrue(alice.save())
    alice.computer.sync()
    bob.syncAndPoll()
    assertEquals("Alice's design", bob.document.name("a"))
    assertEquals("Bob's build", bob.document.name("b"))
    assertTrue(bob.project.isModified)
    assertTrue(bob.save())
    assertTrue(bob.ui.asked.isEmpty())
    bob.computer.sync()
    alice.syncAndPoll()
    assertEquals("Bob's build", alice.document.name("b"))
  }

  @Test
  fun `the window doesn't refresh in the middle of an edit`() {
    val (alice, bob) = team("Alice", "Bob")
    alice.edit { task("a").setAttribute("name", "Design v2") }
    assertTrue(alice.save())
    alice.computer.sync()
    bob.project.isBusy = true
    bob.syncAndPoll()
    assertEquals("Design", bob.document.name("a"))
    bob.project.isBusy = false
    bob.poll()
    assertEquals("Design v2", bob.document.name("a"))
  }

  // ---------------------------------------------------------------------------------------------------------------
  // Clashes and overruled values

  @Test
  fun `a clash with unsaved changes waits for Resolve, and the open project keeps your value`() {
    val (alice, bob) = team("Alice", "Bob")
    alice.edit { task("a").setAttribute("name", "Alice's design") }
    bob.edit { task("a").setAttribute("name", "Bob's design"); task("b").setAttribute("name", "Bob's build") }
    assertTrue(alice.save())
    alice.computer.sync()
    bob.syncAndPoll()
    assertEquals(Notice.Clashes(listOf("Alice"), 1), bob.ui.last<Notice.Clashes>())
    assertEquals("Bob's design", bob.document.name("a"))
    assertTrue(bob.session.hasOpenClashes)
    bob.ui.answer = { list -> list.associate { it.id to Side.THEIRS } }
    var resolved = false
    bob.session.resolve { resolved = it }
    assertTrue(resolved)
    assertEquals("Alice's design", bob.document.name("a"))
    assertEquals("Bob's build", bob.document.name("b"))
    assertFalse(bob.session.hasOpenClashes)
    // Settled: saving asks nothing more.
    bob.ui.asked.clear()
    assertTrue(bob.save())
    assertTrue(bob.ui.asked.isEmpty())
    assertEquals("Alice's design", bob.disk().name("a"))
  }

  @Test
  fun `the overruled person is told, can restore their value, and then the roles swap`() {
    val (alice, bob) = team("Alice", "Bob")
    alice.edit { task("a").setAttribute("name", "Alice's design") }
    bob.edit { task("a").setAttribute("name", "Bob's design") }
    assertTrue(alice.save())
    alice.computer.sync()
    bob.computer.sync()
    assertTrue(bob.save())  // Bob keeps his value
    bob.computer.sync()
    alice.syncAndPoll()
    val overruled = alice.ui.last<Notice.Overruled>()!!
    assertEquals("Bob", overruled.by)
    val line = overruled.lines.single()
    assertEquals("task:a:name", line.id)
    assertEquals("Alice's design", line.loserValue)
    assertEquals("Bob's design", line.winnerValue)
    assertEquals("Bob's design", alice.document.name("a"))
    assertTrue(bob.ui.notices.none { it is Notice.Overruled }, "only the overruled person is told")

    assertTrue(alice.session.restoreMine(overruled.version, listOf(line.id)))
    assertEquals("Alice's design", alice.document.name("a"))
    assertTrue(alice.project.isModified)
    assertTrue(alice.save())
    assertTrue(alice.ui.asked.isEmpty(), "restoring is an ordinary edit")
    alice.computer.sync()
    bob.syncAndPoll()
    assertEquals("Alice's design", bob.document.name("a"))
    val swapped = bob.ui.last<Notice.Overruled>()!!
    assertEquals("Alice", swapped.by)
    assertEquals("Bob's design", swapped.lines.single().loserValue)
  }

  @Test
  fun `restoring a deleted task you changed brings it back with your changes`() {
    val (alice, bob) = team("Alice", "Bob")
    alice.edit { task("b").setAttribute("name", "Build v2") }
    bob.edit { removeTask("b") }
    assertTrue(alice.save())
    alice.computer.sync()
    bob.computer.sync()
    assertTrue(bob.save())  // Bob: deleted
    bob.computer.sync()
    alice.syncAndPoll()
    assertNull(alice.document.taskOrNull("b"))
    val overruled = alice.ui.last<Notice.Overruled>()!!
    assertTrue(alice.session.restoreMine(overruled.version, overruled.lines.map { it.id }))
    assertEquals("Build v2", alice.document.name("b"))
    assertNotNull(alice.document.linkElement("a", "b"), "with its link")
  }

  @Test
  fun `two people settling clashes at the same moment end with the same project`() {
    val (alice, bob, carol) = team("Alice", "Bob", "Carol")
    alice.edit { task("a").setAttribute("name", "Alice's design") }
    assertTrue(alice.save())
    alice.computer.sync()
    bob.edit { task("a").setAttribute("name", "Bob's design") }
    carol.edit { task("a").setAttribute("name", "Carol's design") }
    bob.computer.sync()
    carol.computer.sync()
    assertTrue(bob.save())
    assertTrue(carol.save())
    // Both saves were made before either synced: one becomes a conflict copy, and only its owner merges it.
    repeat(3) {
      listOf(alice, bob, carol).forEach { it.syncAndPoll() }
      listOf(bob, carol).filter { it.project.isModified }.forEach { assertTrue(it.save()) }
    }
    syncAll(listOf(alice, bob, carol))
    listOf(alice, bob, carol).forEach { it.poll() }
    val final = projectContent(alice.disk())
    listOf(alice, bob, carol).forEach { assertEquals(final, projectContent(it.document), it.person) }
    assertTrue(File(alice.computer.root, "").listFiles()!!.none { it.name.startsWith("plan-") }, "the copy is gone")
  }

  // ---------------------------------------------------------------------------------------------------------------
  // Conflict copies, replaced saves, offline work

  @Test
  fun `a conflict copy is merged back in by the app that made it, and deleted`() {
    val (alice, bob) = team("Alice", "Bob")
    alice.edit { task("a").setAttribute("name", "Alice's design") }
    bob.edit { task("b").setAttribute("name", "Bob's build") }
    // Both save before either syncs.
    assertTrue(alice.save())
    assertTrue(bob.save())
    alice.computer.sync()
    bob.computer.sync()  // Bob's save becomes plan-PC-Bob.gan
    assertTrue(File(bob.computer.root, "plan-PC-Bob.gan").isFile)
    bob.poll()
    assertEquals("Alice's design", bob.document.name("a"))
    assertEquals("Bob's build", bob.document.name("b"))
    assertFalse(bob.project.isModified, "merged back in and saved")
    assertFalse(File(bob.computer.root, "plan-PC-Bob.gan").exists())
    syncAll(listOf(alice, bob))
    alice.poll()
    assertEquals("Bob's build", alice.document.name("b"))
    assertTrue(cloud.files.keys.none { it.startsWith("plan-") })
  }

  @Test
  fun `a conflict copy made while the app was closed is merged when the project is opened`() {
    val (alice, bob) = team("Alice", "Bob")
    bob.computer.online = false
    bob.edit { task("b").setAttribute("name", "Bob's build") }
    assertTrue(bob.save())
    bob.session.closed()
    alice.edit { task("a").setAttribute("name", "Alice's design") }
    assertTrue(alice.save())
    alice.computer.sync()
    bob.computer.online = true
    bob.computer.sync()
    assertTrue(File(bob.computer.root, "plan-PC-Bob.gan").isFile)
    val reopened = FakeApp(bob.computer, "Bob", File(dir, "apps"), clock)
    reopened.open()
    assertEquals("Alice's design", reopened.document.name("a"))
    assertEquals("Bob's build", reopened.document.name("b"))
    assertEquals("Bob's build", reopened.disk().name("b"), "saved again")
    assertFalse(File(bob.computer.root, "plan-PC-Bob.gan").exists())
  }

  @Test
  fun `a save silently replaced by another is merged back in by the app whose save was replaced`() {
    val (alice, bob) = team("Alice", "Bob")
    alice.edit { task("a").setAttribute("name", "Alice's design") }
    bob.edit { task("b").setAttribute("name", "Bob's build") }
    assertTrue(alice.save())
    alice.computer.sync()
    // Alice's save reaches Bob's computer an instant after his app checked the file, so his write replaces it.
    bob.project.betweenCheckAndWrite = { bob.computer.download() }
    assertTrue(bob.save())
    bob.computer.sync()
    assertEquals("Design", bob.disk().name("a"), "Alice's change is gone from the file")
    alice.syncAndPoll()
    assertEquals("Alice's design", alice.document.name("a"))
    assertEquals("Bob's build", alice.document.name("b"))
    assertEquals("Alice's design", alice.disk().name("a"), "merged back in and saved")
    alice.computer.sync()
    bob.syncAndPoll()
    assertEquals("Alice's design", bob.document.name("a"))
  }

  @Test
  fun `a laptop offline with unsaved changes merges others' saves when it reconnects`() {
    val (alice, bob) = team("Alice", "Bob")
    bob.computer.online = false
    bob.edit { task("b").setAttribute("name", "Bob's build") }
    alice.edit { task("a").setAttribute("name", "Alice's design") }
    assertTrue(alice.save())
    alice.computer.sync()
    clock.advance(24 * 3600 * 1000L)
    bob.syncAndPoll()
    assertEquals("Design", bob.document.name("a"), "nothing arrives offline")
    bob.computer.online = true
    bob.syncAndPoll()
    assertEquals("Alice's design", bob.document.name("a"))
    assertEquals("Bob's build", bob.document.name("b"))
    assertTrue(bob.save())
    assertEquals("Alice's design", bob.disk().name("a"))
  }

  @Test
  fun `a laptop offline that saved several times merges its work when it reconnects`() {
    val (alice, bob) = team("Alice", "Bob")
    bob.computer.online = false
    bob.edit { task("b").setAttribute("name", "Bob's build") }
    assertTrue(bob.save())
    bob.edit { task("d").setAttribute("name", "Bob's docs") }
    assertTrue(bob.save())
    alice.edit { task("a").setAttribute("name", "Alice's design") }
    assertTrue(alice.save())
    alice.computer.sync()
    bob.computer.online = true
    bob.syncAndPoll()
    syncAll(listOf(alice, bob))
    alice.poll()
    bob.poll()
    listOf(alice, bob).forEach { app ->
      assertEquals("Alice's design", app.document.name("a"), app.person)
      assertEquals("Bob's build", app.document.name("b"), app.person)
      assertEquals("Bob's docs", app.document.name("d"), app.person)
    }
  }

  // ---------------------------------------------------------------------------------------------------------------
  // Other apps and broken files

  @Test
  fun `a save by an app that doesn't merge is merged after a wait, with a warning`() {
    val (alice, bob) = team("Alice", "Bob")
    // The official GanttProject on Alice's computer: no person file record.
    alice.file.writeBytes(writeProjectXml(alice.disk().apply { task("a").setAttribute("name", "Official design") }))
    alice.computer.sync()
    bob.syncAndPoll()
    assertEquals("Design", bob.document.name("a"), "waits for the saver's person file")
    clock.advance(SharingSession.RECORD_WAIT_MS)
    bob.poll()
    assertEquals("Official design", bob.document.name("a"))
    assertTrue(WarningKind.OTHER_APP !in bob.ui.warnings(), "the record can still come")
    clock.advance(SharingSession.OTHER_APP_WAIT_MS)
    bob.poll()
    assertTrue(WarningKind.OTHER_APP in bob.ui.warnings())
  }

  @Test
  fun `a version saved again unchanged before its record came keeps its history`() {
    val (alice, carol) = team("Alice", "Carol")
    val start = alice.session.baseFp
    carol.edit { task("a").setAttribute("name", "Carol's design") }
    carol.save()
    carol.computer.upload()
    // Alice gets the file without Carol's person file, opens the project again and saves it unchanged.
    alice.computer.download(only = "plan.gan")
    alice.session.closed()
    val again = FakeApp(alice.computer, "Alice", File(dir, "apps"), clock).apply { open() }
    val version = again.session.baseFp
    assertEquals("Carol's design", again.document.name("a"))
    assertTrue(again.save())
    assertEquals(version, again.session.baseFp)
    // Carol's record comes: the version came from the start, whoever recorded it first here.
    again.computer.sync()
    assertTrue(start in again.session.historyOf(version), "${again.session.historyOf(version)}")
  }

  @Test
  fun `a record that comes late is no other app`() {
    val (alice, bob) = team("Alice", "Bob")
    alice.edit { task("a").setAttribute("name", "Design v2") }
    alice.save()
    alice.computer.upload()
    // Bob gets the file, then goes offline before the person file comes.
    bob.computer.download(only = "plan.gan")
    bob.computer.online = false
    bob.poll()
    clock.advance(SharingSession.RECORD_WAIT_MS)
    bob.poll()
    assertEquals("Design v2", bob.document.name("a"))
    bob.computer.online = true
    bob.computer.sync()
    bob.poll()
    clock.advance(SharingSession.OTHER_APP_WAIT_MS)
    bob.poll()
    assertTrue(WarningKind.OTHER_APP !in bob.ui.warnings())
  }

  @Test
  fun `a half-written file is never merged, and is reported after 10 minutes`() {
    val (alice, bob) = team("Alice", "Bob")
    alice.edit { task("a").setAttribute("name", "Design v2") }
    assertTrue(alice.save())
    alice.computer.sync()
    bob.computer.download(halfOf = "plan.gan")
    bob.poll()
    assertEquals("Design", bob.document.name("a"))
    assertTrue(bob.ui.notices.isEmpty())
    clock.advance(SharingSession.BROKEN_LIMIT_MS)
    bob.poll()
    assertEquals(listOf(WarningKind.FILE_BROKEN), bob.ui.warnings())
    bob.computer.download()
    bob.poll()
    assertEquals("Design v2", bob.document.name("a"))
  }

  @Test
  fun `a save waits until the file reads complete`() {
    val (alice, bob) = team("Alice", "Bob")
    alice.edit { task("a").setAttribute("name", "Design v2") }
    assertTrue(alice.save())
    alice.computer.sync()
    bob.computer.download(halfOf = "plan.gan")
    bob.edit { task("b").setAttribute("name", "Bob's build") }
    var saved: Boolean? = null
    bob.session.save { saved = it }
    assertNull(saved, "waiting")
    bob.computer.download()
    bob.runLater()
    assertEquals(true, saved)
    assertEquals("Design v2", bob.disk().name("a"))
    assertEquals("Bob's build", bob.disk().name("b"))
  }

  @Test
  fun `after a crash while writing, the app writes its save again before opening`() {
    val (alice) = team("Alice")
    alice.edit { task("a").setAttribute("name", "Design v2") }
    val written = alice.project.bytes
    // As if the app had recorded the write and crashed halfway through it.
    val fp = alice.store.put(written)
    alice.store.state = alice.store.state.copy(pendingWrite = fp)
    alice.file.writeBytes(written.copyOf(written.size / 3))
    assertTrue(SharingSession.repairBeforeOpen(alice.file, alice.store))
    assertEquals("Design v2", alice.disk().name("a"))
    assertNull(alice.store.state.pendingWrite)
    assertFalse(SharingSession.repairBeforeOpen(alice.file, alice.store), "a readable file is left alone")
  }

  @Test
  fun `a deleted project file is reported, and saving writes it back`() {
    val (alice) = team("Alice")
    alice.file.delete()
    alice.poll()
    assertEquals(listOf(WarningKind.FILE_MISSING), alice.ui.warnings())
    alice.edit { task("a").setAttribute("name", "Design v2") }
    assertTrue(alice.save())
    assertEquals("Design v2", alice.disk().name("a"))
  }

  // ---------------------------------------------------------------------------------------------------------------
  // Presence

  @Test
  fun `who's in is shown at once, gone at once on close and after 2 minutes on a crash`() {
    val (alice, bob, carol) = team("Alice", "Bob", "Carol")
    syncAll(listOf(alice, bob, carol))
    alice.session.heartbeat()
    assertEquals(listOf("Bob" to true, "Carol" to true), alice.ui.presence.map { it.name to it.isIn })
    bob.session.closed()
    bob.computer.sync()
    alice.computer.sync()
    alice.session.heartbeat()
    assertEquals(listOf("Bob" to false, "Carol" to true), alice.ui.presence.map { it.name to it.isIn })
    // Carol's app stops without closing: her counter stops. Still in after 90 seconds, out after 2 minutes.
    repeat(3) {
      clock.advance(SharingSession.HEARTBEAT_MS)
      alice.session.heartbeat()
      alice.computer.sync()
    }
    assertEquals(listOf("Bob" to false, "Carol" to true), alice.ui.presence.map { it.name to it.isIn })
    clock.advance(SharingSession.HEARTBEAT_MS)
    alice.session.heartbeat()
    assertEquals(listOf("Bob" to false, "Carol" to false), alice.ui.presence.map { it.name to it.isIn })
  }
}
