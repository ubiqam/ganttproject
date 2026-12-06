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
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The merge rules of the design, one test per rule (see "Merge rules" in the stage 1 design). */
class ProjectMergeTest {
  private val base = sample()

  // --- One side changed a field: that change is taken. -------------------------------------------------------

  @Test
  fun `each side's change to a field is taken`() {
    val yours = edit(base) { task("a").setAttribute("name", "Design v2") }
    val theirs = edit(base) { task("b").setAttribute("duration", "8"); person("pb").setAttribute("phone", "555") }
    val merged = mergeClean(base, yours, theirs).document!!
    assertEquals("Design v2", merged.task("a").getAttribute("name"))
    assertEquals("8", merged.task("b").getAttribute("duration"))
    assertEquals("555", merged.person("pb").getAttribute("phone"))
  }

  @Test
  fun `their changes are listed as incoming`() {
    val theirs = edit(base) { task("b").setAttribute("name", "Build v2") }
    val result = mergeClean(base, base, theirs)
    assertEquals(listOf(IncomingChange("Task 2 Build", "Name", "Build", "Build v2")), result.incoming)
  }

  @Test
  fun `nothing changed on either side gives the same project`() {
    val merged = mergeClean(base, base, base).document!!
    assertEquals(listOf("a", "b", "c"), merged.childUids(null))
    assertEquals(listOf("d", "e"), merged.childUids("c"))
    assertNotNull(merged.linkElement("a", "b"))
    assertNotNull(merged.assignment("a", "pa"))
    assertEquals("Design notes", merged.notes("a"))
    assertEquals("Alice", merged.customValue("a", "Owner"))
  }

  // --- Both changed the same field to the same value: taken without asking. -----------------------------------

  @Test
  fun `the same change on both sides is no clash`() {
    val change: org.w3c.dom.Document.() -> Unit = { task("a").setAttribute("start", "2026-01-06") }
    val merged = mergeClean(base, edit(base, change), edit(base, change)).document!!
    assertEquals("2026-01-06", merged.task("a").getAttribute("start"))
  }

  // --- Both changed the same field differently: a clash, settled by choosing. ---------------------------------

  @Test
  fun `different changes to the same field are a clash`() {
    val yours = edit(base) { task("b").setAttribute("name", "Build (mine)") }
    val theirs = edit(base) { task("b").setAttribute("name", "Build (theirs)") }
    val clash = ProjectMerge(base, yours, theirs).merge().conflicts.single()
    assertEquals(Conflict("task:b:name", Conflict.Kind.FIELD, "Task 2 Build (mine)", "Name", "Build (mine)", "Build (theirs)"), clash)
    assertEquals("Build (mine)", mergeChoosing(base, yours, theirs, Side.YOURS, "task:b:name").document!!.task("b").getAttribute("name"))
    assertEquals("Build (theirs)", mergeChoosing(base, yours, theirs, Side.THEIRS, "task:b:name").document!!.task("b").getAttribute("name"))
  }

  @Test
  fun `every kind of item clashes on a field`() {
    val yours = edit(base) {
      person("pb").setAttribute("name", "Bobby")
      linkElement("a", "b")!!.setAttribute("difference", "1")
      assignment("a", "pa")!!.setAttribute("load", "50.0")
      setCustomValue("a", "Owner", "Carol")
      documentElement.setAttribute("name", "Mine")
    }
    val theirs = edit(base) {
      person("pb").setAttribute("name", "Robert")
      linkElement("a", "b")!!.setAttribute("difference", "2")
      assignment("a", "pa")!!.setAttribute("load", "80.0")
      setCustomValue("a", "Owner", "Dan")
      documentElement.setAttribute("name", "Theirs")
    }
    val merged = mergeChoosing(base, yours, theirs, Side.YOURS,
      "person:pb:name", "link:a>b:difference", "assignment:a@pa:load", "task:a:c:Owner", "project:name").document!!
    assertEquals("Bobby", merged.person("pb").getAttribute("name"))
    assertEquals("1", merged.linkElement("a", "b")!!.getAttribute("difference"))
    assertEquals("50.0", merged.assignment("a", "pa")!!.getAttribute("load"))
    assertEquals("Carol", merged.customValue("a", "Owner"))
    assertEquals("Mine", merged.documentElement.getAttribute("name"))
  }

  @Test
  fun `a note is one field`() {
    val yours = edit(base) { setNotes("a", "Design notes\nplus mine") }
    val theirs = edit(base) { setNotes("a", "Design notes\nplus theirs") }
    val clash = ProjectMerge(base, yours, theirs).merge().conflicts.single()
    assertEquals("task:a:notes", clash.id)
    assertEquals("Design notes\nplus mine", clash.yours)
    assertEquals("Design notes\nplus theirs", clash.theirs)
  }

  // --- One side added an item. ---------------------------------------------------------------------------------

  @Test
  fun `items added on either side are added`() {
    val yours = edit(base) { addTask(tasksElement(), 6, "y1", "Mine"); addPerson(2, "py", "Carol") }
    val theirs = edit(base) { addTask(task("c"), 7, "t1", "Theirs"); link("t1", "b") }
    val merged = mergeClean(base, yours, theirs).document!!
    assertEquals("Mine", merged.task("y1").getAttribute("name"))
    assertEquals(listOf("d", "e", "t1"), merged.childUids("c"))
    assertNotNull(merged.linkElement("t1", "b"))
    assertEquals("Carol", merged.person("py").getAttribute("name"))
  }

  @Test
  fun `an added task whose number theirs took gets a new number, and what refers to it follows`() {
    val yours = edit(base) {
      addTask(tasksElement(), 6, "y1", "Mine")
      link("a", "y1")
      assign("y1", "pb")
    }
    val theirs = edit(base) { addTask(tasksElement(), 6, "t1", "Theirs") }
    val result = mergeClean(base, yours, theirs)
    val merged = result.document!!
    assertEquals("6", merged.task("t1").getAttribute("id"))
    assertEquals("7", merged.task("y1").getAttribute("id"))
    assertEquals(mapOf(6 to 7), result.renumberedTasks)
    assertEquals("7", merged.linkElement("a", "y1")!!.getAttribute("id"))
    assertNotNull(merged.assignment("y1", "pb"))
  }

  @Test
  fun `an added person whose number theirs took gets a new number, with assignments and days off`() {
    val yours = edit(base) { addPerson(2, "py", "Carol"); assign("b", "py") }
    val theirs = edit(base) { addPerson(2, "pt", "Dan") }
    val result = mergeClean(base, yours, theirs)
    val merged = result.document!!
    assertEquals("2", merged.person("pt").getAttribute("id"))
    assertEquals("3", merged.person("py").getAttribute("id"))
    assertNotNull(merged.assignment("b", "py"))
    assertEquals(mapOf(2 to 3), result.renumberedPeople)
  }

  // --- One side deleted an item the other didn't touch: deleted. ------------------------------------------------

  @Test
  fun `an untouched item deleted on one side is deleted`() {
    val yours = edit(base) { task("a").setAttribute("name", "Design v2") }
    val theirs = edit(base) {
      removeTask("b")
      elements("vacation").forEach { it.parentNode.removeChild(it) }
    }
    val merged = mergeClean(base, yours, theirs).document!!
    assertNull(merged.taskOrNull("b"))
    assertNull(merged.linkElement("a", "b"))
    assertEquals(0, merged.elements("vacation").size)
    assertEquals("Design v2", merged.task("a").getAttribute("name"))
  }

  @Test
  fun `deleting a summary deletes its subtasks`() {
    val theirs = edit(base) { removeTask("c") }
    val merged = mergeClean(base, base, theirs).document!!
    assertNull(merged.taskOrNull("c"))
    assertNull(merged.taskOrNull("d"))
    assertNull(merged.taskOrNull("e"))
  }

  // --- One side deleted an item the other changed: keep it with the changes, or delete it. ---------------------

  @Test
  fun `a deleted task that the other side changed is a clash`() {
    val yours = edit(base) { task("b").setAttribute("name", "Build v2"); assign("b", "pb") }
    val theirs = edit(base) { removeTask("b") }
    val clash = ProjectMerge(base, yours, theirs).merge().conflicts.single()
    assertEquals(Conflict("task:b:deleted", Conflict.Kind.DELETED, "Task 2 Build v2", null, Conflict.CHANGED, Conflict.DELETED), clash)

    val kept = mergeChoosing(base, yours, theirs, Side.YOURS, "task:b:deleted").document!!
    assertEquals("Build v2", kept.task("b").getAttribute("name"))
    assertNotNull(kept.linkElement("a", "b"), "the link that went only because the task went comes back")
    assertNotNull(kept.assignment("b", "pb"))

    val deleted = mergeChoosing(base, yours, theirs, Side.THEIRS, "task:b:deleted").document!!
    assertNull(deleted.taskOrNull("b"))
    assertNull(deleted.assignment("b", "pb"))
  }

  @Test
  fun `a deleted branch with a change inside is one clash, and keeping it keeps the whole branch`() {
    val yours = edit(base) { task("d").setAttribute("duration", "4"); addTask(task("c"), 6, "y1", "Mine") }
    val theirs = edit(base) { removeTask("c") }
    val kept = mergeChoosing(base, yours, theirs, Side.YOURS, "task:c:deleted").document!!
    assertEquals(listOf("d", "e", "y1"), kept.childUids("c"))
    assertEquals("4", kept.task("d").getAttribute("duration"))
    val deleted = mergeChoosing(base, yours, theirs, Side.THEIRS, "task:c:deleted").document!!
    assertNull(deleted.taskOrNull("c"))
    assertNull(deleted.taskOrNull("y1"))
  }

  @Test
  fun `a link added to a task deleted on the other side is a clash`() {
    val yours = edit(base) { link("d", "b") }
    val theirs = edit(base) { removeTask("d") }
    val deleted = mergeChoosing(base, yours, theirs, Side.THEIRS, "task:d:deleted").document!!
    assertNull(deleted.taskOrNull("d"))
    assertEquals(1, deleted.elements("depend").count { it.getAttribute("id") == deleted.task("b").getAttribute("id") })
  }

  @Test
  fun `a deleted person with new assignments on the other side is a clash`() {
    val yours = edit(base) { assign("b", "pb") }
    val theirs = edit(base) {
      val bob = person("pb")
      bob.parentNode.removeChild(bob)
      elements("vacation").forEach { it.parentNode.removeChild(it) }
    }
    val kept = mergeChoosing(base, yours, theirs, Side.YOURS, "person:pb:deleted").document!!
    assertNotNull(kept.assignment("b", "pb"))
    assertEquals(1, kept.elements("vacation").size, "days off that went only because the person went come back")
    val deleted = mergeChoosing(base, yours, theirs, Side.THEIRS, "person:pb:deleted").document!!
    assertNull(deleted.personOrNull("pb"))
    assertEquals(0, deleted.elements("vacation").size)
    assertEquals(1, deleted.elements("allocation").size)
  }

  @Test
  fun `a deleted link whose type the other side changed is a clash`() {
    val yours = edit(base) { linkElement("a", "b")!!.setAttribute("type", "1") }
    val theirs = edit(base) { linkElement("a", "b")!!.let { it.parentNode.removeChild(it) } }
    assertEquals("1", mergeChoosing(base, yours, theirs, Side.YOURS, "link:a>b:deleted").document!!.linkElement("a", "b")!!.getAttribute("type"))
    assertNull(mergeChoosing(base, yours, theirs, Side.THEIRS, "link:a>b:deleted").document!!.linkElement("a", "b"))
  }

  // --- Moves. --------------------------------------------------------------------------------------------------

  @Test
  fun `a task moved on one side is moved`() {
    val yours = edit(base) { moveTask("b", task("c")) }
    val theirs = edit(base) { task("e").setAttribute("name", "Test v2") }
    val merged = mergeClean(base, yours, theirs).document!!
    assertEquals(listOf("d", "e", "b"), merged.childUids("c"))
    assertEquals(listOf("a", "c"), merged.childUids(null))
  }

  @Test
  fun `a task moved within its parent keeps its new position while others add tasks`() {
    val yours = edit(base) { moveTask("e", task("c"), task("d")) }
    val theirs = edit(base) { addTask(task("c"), 6, "t1", "Theirs") }
    assertEquals(listOf("e", "d", "t1"), mergeClean(base, yours, theirs).document!!.childUids("c"))
  }

  @Test
  fun `a task moved to different places on both sides is a clash`() {
    val yours = edit(base) { moveTask("b", task("c")) }
    val theirs = edit(base) { moveTask("b", task("d")) }
    assertEquals(listOf("d", "e", "b"), mergeChoosing(base, yours, theirs, Side.YOURS, "task:b:parent").document!!.childUids("c"))
    assertEquals(listOf("b"), mergeChoosing(base, yours, theirs, Side.THEIRS, "task:b:parent").document!!.childUids("d"))
  }

  @Test
  fun `a task moved to different positions under the same parent on both sides is a clash`() {
    val yours = edit(base) { moveTask("a", tasksElement(), null) }
    val theirs = edit(base) { moveTask("a", tasksElement(), task("c")) }
    assertEquals(listOf("b", "c", "a"), mergeChoosing(base, yours, theirs, Side.YOURS, "task:a:position").document!!.childUids(null))
    assertEquals(listOf("b", "a", "c"), mergeChoosing(base, yours, theirs, Side.THEIRS, "task:a:position").document!!.childUids(null))
  }

  // --- Loops. --------------------------------------------------------------------------------------------------

  @Test
  fun `links that make a loop only together are a clash`() {
    val yours = edit(base) { link("b", "d") }
    val theirs = edit(base) { link("d", "a") }
    val first = ProjectMerge(base, yours, theirs).merge()
    val clash = first.conflicts.single()
    assertEquals(Conflict.Kind.LOOP, clash.kind)
    val keepMine = ProjectMerge(base, yours, theirs).merge(mapOf(clash.id to Side.YOURS))
    assertEquals(emptyList<Conflict>(), keepMine.conflicts)
    assertNotNull(keepMine.document!!.linkElement("b", "d"))
    assertNull(keepMine.document!!.linkElement("d", "a"))
    val keepTheirs = ProjectMerge(base, yours, theirs).merge(mapOf(clash.id to Side.THEIRS))
    assertNull(keepTheirs.document!!.linkElement("b", "d"))
    assertNotNull(keepTheirs.document!!.linkElement("d", "a"))
  }

  @Test
  fun `moves that put a task inside its own subtask are a clash`() {
    val yours = edit(base) { moveTask("c", task("a")) }
    val theirs = edit(base) { moveTask("a", task("d")) }
    val clash = ProjectMerge(base, yours, theirs).merge().conflicts.single()
    assertEquals(Conflict.Kind.LOOP, clash.kind)
    val mine = ProjectMerge(base, yours, theirs).merge(mapOf(clash.id to Side.YOURS)).document!!
    assertEquals(listOf("c"), mine.childUids("a"))
    assertEquals(emptyList<String>(), mine.childUids("d"))
  }

  @Test
  fun `a link from a task to a summary that the other side moved it into is a clash`() {
    val yours = edit(base) { link("b", "c") }
    val theirs = edit(base) { moveTask("b", task("c")) }
    val clash = ProjectMerge(base, yours, theirs).merge().conflicts.single()
    assertEquals(Conflict.Kind.LOOP, clash.kind)
    val mine = ProjectMerge(base, yours, theirs).merge(mapOf(clash.id to Side.YOURS)).document!!
    assertNotNull(mine.linkElement("b", "c"))
    assertEquals(listOf("a", "b", "c"), mine.childUids(null))
  }

  // --- Columns and view settings. --------------------------------------------------------------------------------

  @Test
  fun `custom columns are matched by name, whatever their codes`() {
    // Theirs gave the column Owner another code and added a column Risk with Owner's code in yours.
    val theirs = doc(SAMPLE.replace("tpc0\" name=\"Owner\"", "tpc5\" name=\"Owner\"")
      .replace("taskproperty-id=\"tpc0\" value=\"Alice\"", "taskproperty-id=\"tpc5\" value=\"Bob\""))
      .let { edit(it) {
        val column = createElement("taskproperty")
        column.setAttribute("id", "tpc0"); column.setAttribute("name", "Risk"); column.setAttribute("type", "custom"); column.setAttribute("valuetype", "text")
        elements("taskproperties").first().appendChild(column)
        setCustomValue("b", "Risk", "High")
      } }
    val merged = mergeClean(base, base, theirs).document!!
    assertEquals("Bob", merged.customValue("a", "Owner"))
    assertEquals("High", merged.customValue("b", "Risk"))
    assertEquals("tpc0", merged.elements("taskproperty").first { it.getAttribute("name") == "Owner" }.getAttribute("id"))
    assertTrue(merged.elements("taskproperty").first { it.getAttribute("name") == "Risk" }.getAttribute("id") != "tpc0")
  }

  @Test
  fun `view settings are never merged`() {
    val yours = edit(base) {
      elements("view").first().setAttribute("zooming-state", "default:5")
      task("c").setAttribute("expand", "false")
    }
    val theirs = edit(base) {
      elements("view").first().setAttribute("zooming-state", "default:1")
      task("c").setAttribute("expand", "true")
      task("a").setAttribute("name", "Design v2")
    }
    val merged = mergeClean(base, yours, theirs).document!!
    assertEquals("default:5", merged.elements("view").first().getAttribute("zooming-state"))
    assertEquals("false", merged.task("c").getAttribute("expand"))
    assertEquals("Design v2", merged.task("a").getAttribute("name"))
  }

  // --- Values that the app recalculates. -------------------------------------------------------------------------

  @Test
  fun `a summary's dates, changed on both sides by changes to its subtasks, are no clash`() {
    val yours = edit(base) { task("d").setAttribute("duration", "12"); task("c").setAttribute("duration", "12") }
    val theirs = edit(base) { task("e").setAttribute("duration", "2"); task("c").setAttribute("duration", "6") }
    val merged = mergeClean(base, yours, theirs).document!!
    assertEquals("12", merged.task("d").getAttribute("duration"))
    assertEquals("2", merged.task("e").getAttribute("duration"))
  }

  @Test
  fun `the start of a task held by a strong link is no clash`() {
    val yours = edit(base) { task("a").setAttribute("duration", "6"); task("b").setAttribute("start", "2026-01-13") }
    val theirs = edit(base) { task("b").setAttribute("start", "2026-01-14") }
    assertNotNull(mergeClean(base, yours, theirs).document)
  }

  @Test
  fun `a deleted task that the other side's app only moved along a link is deleted`() {
    val yours = edit(base) { task("a").setAttribute("duration", "7"); task("b").setAttribute("start", "2026-01-14") }
    val theirs = edit(base) { removeTask("b") }
    val merged = mergeClean(base, yours, theirs).document!!
    assertNull(merged.taskOrNull("b"))
    assertEquals("7", merged.task("a").getAttribute("duration"))
  }

  /** The sample with part-time work: Build has 5 days of work, done at a pace of 100%. */
  private fun partTime(): org.w3c.dom.Document = edit(base) {
    val properties = elements("taskproperties").first()
    listOf("tpc1" to "Work (days)", "tpc2" to "Work state (auto)").forEach { (id, name) ->
      properties.appendChild(createElement("taskproperty").apply {
        setAttribute("id", id); setAttribute("name", name); setAttribute("type", "custom"); setAttribute("valuetype", "text")
      })
    }
    setCustomValue("b", "Work (days)", "5.0")
    setCustomValue("b", "Work state (auto)", "5@100")
  }

  @Test
  fun `a deleted task whose duration the other side's app recalculated is deleted, one whose work changed is a clash`() {
    val partTime = partTime()
    // Bob, half available, joined: the app stretched Build to 10 days, the work stays 5 days.
    val slower = edit(partTime) { assign("b", "pb"); task("b").setAttribute("duration", "10"); setCustomValue("b", "Work state (auto)", "10@50") }
    // The assignment is a change to Build, so take it out to see the recalculation alone.
    val recalculated = edit(slower) { assignment("b", "pb")!!.let { it.parentNode.removeChild(it) } }
    val deleted = edit(partTime) { removeTask("b") }
    assertNull(mergeClean(partTime, recalculated, deleted).document!!.taskOrNull("b"))

    val moreWork = edit(partTime) { setCustomValue("b", "Work (days)", "8.0"); task("b").setAttribute("duration", "8"); setCustomValue("b", "Work state (auto)", "8@100") }
    val kept = mergeChoosing(partTime, moreWork, deleted, Side.YOURS, "task:b:deleted").document!!
    assertEquals("8", kept.task("b").getAttribute("duration"))
  }

  @Test
  fun `values of a formula column are no clash`() {
    val withFormula = edit(base) {
      elements("taskproperties").first().appendChild(createElement("taskproperty").apply {
        setAttribute("id", "tpc1"); setAttribute("name", "Label"); setAttribute("type", "custom"); setAttribute("valuetype", "text")
        appendChild(createElement("simple-select").apply { setAttribute("select", "duration || '/' || completion") })
      })
      setCustomValue("a", "Label", "5/0")
    }
    val yours = edit(withFormula) { task("a").setAttribute("duration", "7"); setCustomValue("a", "Label", "7/0") }
    val theirs = edit(withFormula) { task("a").setAttribute("complete", "50"); setCustomValue("a", "Label", "5/50") }
    val merged = mergeClean(withFormula, yours, theirs).document!!
    assertEquals("7", merged.task("a").getAttribute("duration"))
    assertEquals("50", merged.task("a").getAttribute("complete"))
    // The formula itself is kept.
    assertEquals("duration || '/' || completion", merged.elements("simple-select").single().getAttribute("select"))
  }

  // --- Holidays, people's identifiers, files without identifiers. -------------------------------------------------

  @Test
  fun `holidays are matched by date`() {
    val yours = edit(base) { elements("date").first().apply { textContent = ""; appendChild(createCDATASection("Xmas")) } }
    val theirs = edit(base) {
      val holiday = createElement("date")
      holiday.setAttribute("year", "2026"); holiday.setAttribute("month", "12"); holiday.setAttribute("date", "26"); holiday.setAttribute("type", "HOLIDAY")
      elements("calendars").first().appendChild(holiday)
    }
    val merged = mergeClean(base, yours, theirs).document!!
    assertEquals(listOf("Xmas", ""), merged.elements("date").map { it.textContent })
  }

  @Test
  fun `a file without identifiers matches tasks and people by number`() {
    val old = doc(SAMPLE.replace(Regex(" uid=\"[a-e]\""), "")
      .replace(Regex("""<custom-property definition-id="tpc0" value="p[ab]"/>"""), ""))
    // Yours: loaded by the app, which gave out identifiers; theirs: still without, changed by an older app.
    val yours = edit(old) {
      elements("task").forEachIndexed { i, task -> task.setAttribute("uid", "u$i") }
      val ids = listOf("i0", "i1")
      elements("resource").forEachIndexed { i, person ->
        val value = createElement("custom-property")
        value.setAttribute("definition-id", "tpc0"); value.setAttribute("value", ids[i])
        person.appendChild(value)
      }
      taskByNumber(1).setAttribute("name", "Design v2")
    }
    val theirs = edit(old) { taskByNumber(2).setAttribute("name", "Build v2"); elements("resource")[1].setAttribute("name", "Bobby") }
    val merged = mergeClean(old, yours, theirs).document!!
    assertEquals(5, merged.elements("task").size)
    assertEquals("Design v2", merged.taskByNumber(1).getAttribute("name"))
    assertEquals("Build v2", merged.taskByNumber(2).getAttribute("name"))
    assertEquals("u1", merged.taskByNumber(2).getAttribute("uid"))
    assertEquals("Bobby", merged.person("i1").getAttribute("name"))
  }

  @Test
  fun `deleting a column that the other side filled in is a clash`() {
    val yours = edit(base) { setCustomValue("b", "Owner", "Bob") }
    val theirs = edit(base) {
      elements("taskproperty").first { it.getAttribute("name") == "Owner" }.let { it.parentNode.removeChild(it) }
      elements("customproperty").forEach { it.parentNode.removeChild(it) }
    }
    val kept = mergeChoosing(base, yours, theirs, Side.YOURS, "task-column:Owner:deleted").document!!
    assertEquals("Bob", kept.customValue("b", "Owner"))
    assertEquals("Alice", kept.customValue("a", "Owner"))
    val deleted = mergeChoosing(base, yours, theirs, Side.THEIRS, "task-column:Owner:deleted").document!!
    assertTrue(deleted.elements("taskproperty").none { it.getAttribute("name") == "Owner" })
    assertEquals(0, deleted.elements("customproperty").size)
  }
}
