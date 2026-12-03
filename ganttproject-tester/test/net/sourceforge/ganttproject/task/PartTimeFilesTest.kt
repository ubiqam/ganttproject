/*
Copyright 2026 Ubiqam

This file is part of GanttProject, an open-source project management tool.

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
package net.sourceforge.ganttproject.task

import biz.ganttproject.app.Barrier
import biz.ganttproject.app.BarrierEntrance
import biz.ganttproject.app.OnBarrierReached
import biz.ganttproject.customproperty.CustomPropertyDefinition
import biz.ganttproject.impex.msproject2.initLocale
import net.sourceforge.ganttproject.GanttProjectImpl
import net.sourceforge.ganttproject.IGanttProject
import net.sourceforge.ganttproject.export.ConsoleUIFacade
import net.sourceforge.ganttproject.importer.BufferProject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * End-to-end tests of the part-time resources with real project files: they are read and written by the same code
 * as in the application, and opened the way the application opens them. The sample plans are made up.
 */
class PartTimeFilesTest {
  @TempDir
  lateinit var tempDir: File

  @BeforeEach
  fun setUp() {
    initLocale()
  }

  private class Opened(val project: BufferProject, val scheduler: PartTimeScheduler?, val changedOnOpen: Boolean) {
    val tasks: Map<String, Task> get() = project.taskManager.tasks.associateBy { it.name }
    fun dates(): Map<String, String> = tasks.mapValues { (_, t) -> "${t.start} ${t.end} ${t.duration.length}" }
  }

  private fun sample(name: String): File =
    File(PartTimeFilesTest::class.java.getResource("/parttime/$name")!!.toURI())

  /** Reads [file] and, unless [withPartTime] is false, opens it the way the application does. */
  private fun open(file: File, withPartTime: Boolean = true): Opened {
    val project = BufferProject(GanttProjectImpl(), ConsoleUIFacade(null))
    project.documentManager.getDocument(file.absolutePath).read()
    if (!withPartTime) {
      return Opened(project, null, false)
    }
    val scheduler = PartTimeScheduler(project.taskManager, project.humanResourceManager, { it() }, { })
    var changed = false
    scheduler.ui = object : PartTimeScheduler.Ui {
      override fun showColumns(taskColumns: List<CustomPropertyDefinition>, resourceColumns: List<CustomPropertyDefinition>) {}
      override fun projectChangedOnOpen() {
        changed = true
      }
    }
    val entrance = object : BarrierEntrance {
      override fun register(activity: String): OnBarrierReached = {}
    }
    scheduler.createProjectEventListener().projectOpened(entrance, Barrier<IGanttProject> { it(project) })
    return Opened(project, scheduler, changed)
  }

  private fun save(opened: Opened, name: String): File =
    File(tempDir, name).also {
      it.createNewFile()  // the document writer reads the existing file first, as when saving in the application
      opened.project.documentManager.getDocument(it.absolutePath).write()
    }

  @Test
  fun `a stock file is upgraded and keeps every date`() {
    val before = open(sample("stock.gan"), withPartTime = false).dates()
    val opened = open(sample("stock.gan"))
    assertTrue(opened.changedOnOpen)
    assertEquals(before, opened.dates())
    val s = opened.scheduler!!
    assertNotNull(s.flagDef())
    assertEquals(10.0, s.work(opened.tasks["Design"]!!))
    assertEquals(6.0, s.work(opened.tasks["Build"]!!))   // Alice and Bob at 50% load each: pace 100%
    assertEquals(4.0, s.work(opened.tasks["Review"]!!))  // nobody assigned: one full-timer
    assertNull(s.work(opened.tasks["Release"]!!))        // milestone
    assertNull(s.work(opened.tasks["Phase"]!!))          // summary task
    opened.project.humanResourceManager.resources.forEach { assertEquals(100.0, s.availability(it)) }
  }

  @Test
  fun `a stock file with a part-time person keeps every date`() {
    val before = open(sample("stock-part-time-person.gan"), withPartTime = false).dates()
    val opened = open(sample("stock-part-time-person.gan"))
    assertEquals(before, opened.dates())
    // Alice 100% available and Bob 50% available, each at 50% load: pace 75%, so 6 days hold 4.5 days of work.
    assertEquals(4.5, opened.scheduler!!.work(opened.tasks["Build"]!!))
    assertEquals("6@75", opened.scheduler.state(opened.tasks["Build"]!!))
  }

  @Test
  fun `a file of the first part-time version is upgraded and keeps every date`() {
    val before = open(sample("legacy-full-time-days.gan"), withPartTime = false).dates()
    val opened = open(sample("legacy-full-time-days.gan"))
    assertEquals(before, opened.dates())
    val s = opened.scheduler!!
    val names = opened.project.taskManager.customPropertyManager.definitions.map { it.name }
    assertTrue(PartTimeScheduler.WORK_COLUMN in names)
    assertFalse(PartTimeScheduler.LEGACY_WORK_COLUMN in names)
    assertEquals(4.5, s.work(opened.tasks["Build"]!!))
  }

  @Test
  fun `a saved file opens again without any change`() {
    val first = open(sample("stock-part-time-person.gan"))
    val file = save(first, "saved.gan")
    val again = open(file)
    assertFalse(again.changedOnOpen)
    assertEquals(first.dates(), again.dates())
    first.tasks.forEach { (name, task) ->
      assertEquals(first.scheduler!!.work(task), again.scheduler!!.work(again.tasks[name]!!), name)
      assertEquals(first.scheduler.state(task), again.scheduler.state(again.tasks[name]!!), name)
    }
  }

  @Test
  fun `a file changed in the official app is brought up to date`() {
    val file = save(open(sample("stock.gan")), "saved.gan")
    // As if Design was stretched from 10 to 12 days in the official GanttProject, which knows nothing about work.
    val edited = File(tempDir, "edited.gan")
    edited.writeText(file.readText().replace(Regex("""(name="Design"[^>]*duration=")10(")"""), "$112$2"))
    val opened = open(edited)
    assertTrue(opened.changedOnOpen)
    assertEquals(12, opened.tasks["Design"]!!.duration.length)
    assertEquals(12.0, opened.scheduler!!.work(opened.tasks["Design"]!!))
  }
}
