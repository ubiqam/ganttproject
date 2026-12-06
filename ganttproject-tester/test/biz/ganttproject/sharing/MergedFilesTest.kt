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
package biz.ganttproject.sharing

import biz.ganttproject.impex.msproject2.initLocale
import net.sourceforge.ganttproject.task.OpenedProject
import net.sourceforge.ganttproject.task.Task
import net.sourceforge.ganttproject.task.openProject
import net.sourceforge.ganttproject.task.saveProject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.text.SimpleDateFormat

/**
 * Merges of real project files: two people edit copies of a project in GanttProject, their files are merged, and
 * the merged file is opened the way the application opens it. It must open without errors and hold the same plan
 * as if one person had made both sets of edits, part-time work and durations included.
 */
class MergedFilesTest {
  @TempDir
  lateinit var tempDir: File

  @BeforeEach
  fun setUp() {
    initLocale()
  }

  private fun partTimeSample(name: String): File =
    File(MergedFilesTest::class.java.getResource("/parttime/$name")!!.toURI())

  private fun houseSample(): File =
    listOf("../ganttproject-builder", "ganttproject-builder").map { File(it, "HouseBuildingSample.gan") }.first { it.exists() }

  // ------------------------------------------------------------------------------------------------------------
  // Edits, made with the same calls as the application's commands

  private fun OpenedProject.task(name: String): Task = project.taskManager.tasks.first { it.name == name }
  private fun OpenedProject.person(name: String) = project.humanResourceManager.resources.first { it.name == name }

  private fun OpenedProject.setDuration(name: String, days: Int) =
    task(name).createMutator().run {
      setDuration(project.taskManager.createLength(days.toLong()))
      commit()
    }

  private fun OpenedProject.rename(name: String, newName: String) =
    task(name).createMutator().run {
      setName(newName)
      commit()
    }

  private fun OpenedProject.setWork(name: String, work: Double) = task(name).customValues.setValue(scheduler!!.workDef()!!, work)

  private fun OpenedProject.addTask(name: String, start: String, days: Int) {
    project.taskManager.newTaskBuilder().withName(name).withStartDate(SimpleDateFormat("yyyy-MM-dd").parse(start))
      .withDuration(project.taskManager.createLength(days.toLong())).build()
  }

  private fun OpenedProject.delete(name: String) = project.taskManager.deleteTask(task(name))

  /** Assigns [person] to [name] full time, as the app does. */
  private fun OpenedProject.assign(name: String, person: String) {
    val task = task(name)
    require(task.assignments.none { it.resource.name == person }) { "$person is already assigned to $name" }
    task.assignmentCollection.addAssignment(person(person)).load = 100f
  }

  private fun OpenedProject.setAvailability(person: String, percent: Int) = scheduler!!.setAvailability(person(person), percent)

  private fun OpenedProject.link(pred: String, succ: String) {
    project.taskManager.dependencyCollection.createDependency(task(succ), task(pred))
  }

  // ------------------------------------------------------------------------------------------------------------

  /** What can be seen of a project: its tasks (by uid, a new task by name), their tree, links, work and people. */
  private fun OpenedProject.plan(baseUids: Set<String>): Map<String, String> {
    val manager = project.taskManager
    fun key(task: Task) = if (task === manager.rootTask) "top" else if (task.uid in baseUids) task.uid else "new ${task.name}"
    val result = sortedMapOf<String, String>()
    (manager.tasks.toList() + manager.rootTask).forEach { task ->
      result["children of ${key(task)}"] = manager.taskHierarchy.getNestedTasks(task).joinToString { key(it) }
      if (task === manager.rootTask) return@forEach
      result["task ${key(task)}"] = listOf(
        task.name, task.start, task.end, task.duration.length, task.completionPercentage,
        "work ${scheduler!!.work(task)}", "state ${scheduler.state(task)}",
        task.assignments.map { "${it.resource.name}@${it.load}" }.sorted(),
        task.dependenciesAsDependant.toArray().map { "${key(it.dependee)} ${it.constraint.type} ${it.hardness}" }.sorted(),
        // Values of formula columns are left out: the app calculates them when it shows them.
        task.customValues.customProperties.filter { !it.definition.isCalculated() }.map { "${it.definition.name}=${it.value}" }.sorted()
      ).joinToString(" | ")
    }
    project.humanResourceManager.resources.forEach { result["person ${it.name}"] = "availability ${scheduler!!.availability(it)}" }
    return result
  }

  private fun read(file: File) = readProjectXml(file.readBytes())

  /** Fails with the entries of the plans that differ. */
  private fun assertSamePlan(expected: Map<String, String>, actual: Map<String, String>, what: String) {
    val differences = (expected.keys + actual.keys).filter { expected[it] != actual[it] }
      .map { "$it\n  expected: ${expected[it]}\n  actual:   ${actual[it]}" }
    assertEquals("", differences.joinToString("\n"), what)
  }

  /**
   * Opens [sample] and saves it as the shared file. Two people open it and make [yours] and [theirs], then their
   * files are merged with [choice] for the clashes [clashes] (task name to field). The merged file must hold the
   * same plan as the file of one person who made [both] edits (by default [yours] then [theirs]), and must open
   * again unchanged.
   */
  private fun checkMerge(
    sample: File,
    yours: OpenedProject.() -> Unit,
    theirs: OpenedProject.() -> Unit,
    both: OpenedProject.() -> Unit = { yours(); theirs() },
    clashes: Map<String, String> = emptyMap(),
    choice: Side = Side.THEIRS
  ): OpenedProject {
    val shared = openProject(sample)
    val base = saveProject(shared, File(tempDir, "base.gan"))
    val clashIds = clashes.map { (task, field) -> "task:${shared.task(task).uid}:$field" }.toSet()
    val yoursFile = saveProject(openProject(base).apply(yours), File(tempDir, "yours.gan"))
    val theirsFile = saveProject(openProject(base).apply(theirs), File(tempDir, "theirs.gan"))
    val expected = openProject(base).apply(both)

    val merge = ProjectMerge(read(base), read(yoursFile), read(theirsFile))
    val first = merge.merge()
    assertEquals(clashIds, first.conflicts.map { it.id }.toSet(), "clashes: ${first.conflicts}")
    val result = merge.merge(clashIds.associateWith { choice })
    assertEquals(emptyList<Conflict>(), result.conflicts)
    assertEquals(emptyList<String>(), result.problems)
    val mergedFile = File(tempDir, "merged.gan").apply { writeBytes(writeProjectXml(result.document!!)) }

    val baseUids = openProject(base).project.taskManager.tasks.map { it.uid }.toSet()
    val merged = openProject(mergedFile)
    assertSamePlan(expected.plan(baseUids), merged.plan(baseUids), "the merged file")
    // Saved by the application and opened again, nothing changes.
    val again = openProject(saveProject(merged, File(tempDir, "again.gan")))
    assertFalse(again.changedOnOpen)
    assertSamePlan(merged.plan(baseUids), again.plan(baseUids), "the merged file saved and opened again")
    return merged
  }

  private val yoursEdits: OpenedProject.() -> Unit = {
    setDuration("Design", 12)   // Build, linked after it, starts later
    setWork("Build", 6.0)
    addTask("Extra", "2026-02-09", 3)
    assign("Review", "Carol")
  }

  private val theirsEdits: OpenedProject.() -> Unit = {
    setAvailability("Bob", 100)  // Build goes faster
    rename("Docs", "Documents")
    addTask("Tests", "2026-02-16", 2)
    link("Build", "Tests")
  }

  @Test
  fun `the edits of two people to a part-time file are merged`() {
    val merged = checkMerge(partTimeSample("stock-part-time-person.gan"), yoursEdits, theirsEdits)
    // 6 days of work by Alice and Bob, each at 50% load, both now fully available.
    assertEquals(6.0, merged.scheduler!!.work(merged.task("Build")))
    assertEquals(6, merged.task("Build").duration.length)
  }

  @Test
  fun `the edits of two people to a file of the official app are merged`() {
    checkMerge(partTimeSample("stock.gan"), yoursEdits, theirsEdits)
  }

  @Test
  fun `the edits of two people to a file of the first part-time version are merged`() {
    checkMerge(partTimeSample("legacy-full-time-days.gan"), yoursEdits, theirsEdits)
  }

  @Test
  fun `the edits of two people to the house building sample are merged`() {
    checkMerge(houseSample(), yours = {
      setDuration("Roof", 12)
      rename("Walls", "Painting")
      addTask("Garden", "2027-05-03", 5)
    }, theirs = {
      assign("Furniture", "Michelangelo")
      delete("Equipment planning")
      addTask("Pool", "2027-05-10", 10)
      link("Roof", "Pool")
    })
  }

  @Test
  fun `work changed by both people is a clash`() {
    val yours: OpenedProject.() -> Unit = { setWork("Build", 6.0) }
    val theirs: OpenedProject.() -> Unit = { setWork("Build", 3.0); rename("Docs", "Documents") }
    // The chosen work is the one made last by the person who made both edits.
    val keptYours = checkMerge(partTimeSample("stock-part-time-person.gan"), yours, theirs,
      both = { theirs(); yours() }, clashes = mapOf("Build" to "work"), choice = Side.YOURS)
    assertEquals(6.0, keptYours.scheduler!!.work(keptYours.task("Build")))
    val keptTheirs = checkMerge(partTimeSample("stock-part-time-person.gan"), yours, theirs,
      clashes = mapOf("Build" to "work"), choice = Side.THEIRS)
    assertEquals(3.0, keptTheirs.scheduler!!.work(keptTheirs.task("Build")))
  }
}
