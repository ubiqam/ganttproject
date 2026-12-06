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
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import org.w3c.dom.Element
import kotlin.random.Random
import org.w3c.dom.Document as XmlDocument

/**
 * Random edits to two copies of a project, merged with random choices for the clashes. Checked on every merge:
 * the merged project passes the check; a change made on one side only is in the result; and merging the result
 * again with either side changes nothing.
 */
class RandomMergeTest {
  @Test
  fun `random edits on two sides merge soundly`() {
    repeat(ROUNDS) { round ->
      val random = Random(round)
      val base = randomProject(random)
      val yours = edit(base) { repeat(random.nextInt(1, 8)) { randomEdit(random, "y") } }
      val theirs = edit(base) { repeat(random.nextInt(1, 8)) { randomEdit(random, "t") } }
      try {
        checkMerge(base, yours, theirs, random)
      } catch (e: Throwable) {
        throw AssertionError("Round $round failed: ${e.message}", e)
      }
    }
    // The random edits reach every kind of clash, and renumbering.
    println("Clashes seen: $seen")
    Conflict.Kind.values().forEach { kind -> assertTrue((seen[kind.name] ?: 0) > 0, "no $kind clash in $ROUNDS rounds: $seen") }
    assertTrue((seen["renumbered"] ?: 0) > 0, "no renumbering in $ROUNDS rounds: $seen")
  }

  private val seen = HashMap<String, Int>()

  @Test
  fun `three copies merge soundly, one after the other`() {
    repeat(ROUNDS / 4) { round ->
      val random = Random(10_000 + round)
      val base = randomProject(random)
      val first = edit(base) { repeat(random.nextInt(1, 6)) { randomEdit(random, "a") } }
      val second = edit(base) { repeat(random.nextInt(1, 6)) { randomEdit(random, "b") } }
      val third = edit(base) { repeat(random.nextInt(1, 6)) { randomEdit(random, "c") } }
      try {
        // The first saves; the second merges with it and saves; the third merges with that.
        val saved = checkMerge(base, second, first, random)
        checkMerge(base, third, saved, random)
      } catch (e: Throwable) {
        throw AssertionError("Round $round failed: ${e.message}", e)
      }
    }
  }

  private fun checkMerge(base: XmlDocument, yours: XmlDocument, theirs: XmlDocument, random: Random): XmlDocument {
    val merge = ProjectMerge(base, yours, theirs)
    val choices = HashMap<String, Side>()
    var result = merge.merge()
    var rounds = 0
    while (result.document == null) {
      if (result.problems.isNotEmpty()) fail<Unit>("problems: ${result.problems}")
      if (result.conflicts.isEmpty()) fail<Unit>("no document and no clash")
      result.conflicts.forEach {
        choices[it.id] = if (random.nextBoolean()) Side.YOURS else Side.THEIRS
        seen.merge(it.kind.name, 1, Int::plus)
      }
      result = merge.merge(choices)
      if (++rounds > 20) fail<Unit>("clashes keep coming: ${result.conflicts}")
    }
    val merged = result.document!!
    if (result.renumberedTasks.isNotEmpty() || result.renumberedPeople.isNotEmpty()) seen.merge("renumbered", 1, Int::plus)
    val asked = choices.keys
    oneSidedChangesKept(base, yours, theirs, merged, asked)
    // Merging the result again with either side changes nothing.
    assertEquals(canonical(merged), canonical(mergeClean(yours, yours, merged).document!!), "merge(yours, yours, result)")
    assertEquals(canonical(merged), canonical(mergeClean(theirs, merged, theirs).document!!), "merge(theirs, result, theirs)")
    // The merged file reads back as it was written.
    assertEquals(canonical(merged), canonical(readProjectXml(writeProjectXml(merged))))
    return merged
  }

  /** A task's name or notes, or a person's name, changed on one side only, is in the result when the item is. */
  private fun oneSidedChangesKept(base: XmlDocument, yours: XmlDocument, theirs: XmlDocument, merged: XmlDocument, asked: Set<String>) {
    for (task in base.elements("task")) {
      val uid = task.getAttribute("uid")
      val y = yours.taskOrNull(uid) ?: continue
      val t = theirs.taskOrNull(uid) ?: continue
      val m = merged.taskOrNull(uid) ?: fail("task $uid, kept on both sides, is missing")
      for (attr in listOf("name", "priority")) {
        val bv = task.getAttribute(attr)
        val yv = y.getAttribute(attr)
        val tv = t.getAttribute(attr)
        if (yv != bv && tv == bv) assertEquals(yv, m.getAttribute(attr), "your $attr of $uid")
        if (tv != bv && yv == bv) assertEquals(tv, m.getAttribute(attr), "their $attr of $uid")
        if (yv != bv && tv != bv && yv != tv) assertEquals(true, "task:$uid:$attr" in asked, "clash on $attr of $uid was asked")
      }
    }
    for (person in base.elements("resource")) {
      val id = person.children("custom-property").first().getAttribute("value")
      val y = yours.personOrNull(id) ?: continue
      val t = theirs.personOrNull(id) ?: continue
      val m = merged.personOrNull(id) ?: fail("person $id, kept on both sides, is missing")
      val bv = person.getAttribute("name")
      if (y.getAttribute("name") != bv && t.getAttribute("name") == bv) assertEquals(y.getAttribute("name"), m.getAttribute("name"))
      if (t.getAttribute("name") != bv && y.getAttribute("name") == bv) assertEquals(t.getAttribute("name"), m.getAttribute("name"))
    }
    // Tasks that one side added are there unless a deletion on the other side took them.
    for (side in listOf(yours, theirs)) {
      for (task in side.elements("task")) {
        val uid = task.getAttribute("uid")
        if (base.taskOrNull(uid) != null) continue
        if (merged.taskOrNull(uid) == null && asked.none { it.endsWith(":deleted") }) fail<Unit>("added task $uid is missing")
      }
    }
  }

  // ------------------------------------------------------------------------------------------------------------

  /** A project of 5 to 25 tasks in a random tree, with links, people, assignments and days off. */
  private fun randomProject(random: Random): XmlDocument = edit(sample()) {
    tasksElement().children("task").forEach { tasksElement().removeChild(it) }
    elements("allocation").forEach { it.parentNode.removeChild(it) }
    var number = 1
    repeat(random.nextInt(5, 26)) {
      val parents = listOf(tasksElement()) + elements("task")
      val parent = if (random.nextInt(3) == 0) parents.random(random) else tasksElement()
      addTask(parent, number, "u$number", "Task $number", start = "2026-01-${(5 + random.nextInt(20)).toString().padStart(2, '0')}",
        duration = random.nextInt(1, 10))
      number++
    }
    repeat(random.nextInt(0, 6)) { randomLink(random) }
    repeat(random.nextInt(0, 6)) {
      val task = leafTasks().random(random).getAttribute("uid")
      val person = listOf("pa", "pb").random(random)
      if (assignment(task, person) == null) assign(task, person)
    }
  }

  private fun XmlDocument.leafTasks(): List<Element> = elements("task").filter { it.children("task").isEmpty() }

  private fun XmlDocument.nextNumber(): Int = (elements("task").maxOfOrNull { it.getAttribute("id").toInt() } ?: 0) + 1

  private fun XmlDocument.nextPersonNumber(): Int = (elements("resource").maxOfOrNull { it.getAttribute("id").toInt() } ?: -1) + 1

  private fun XmlDocument.isSound(): Boolean {
    val version = RawProject(this).let { raw -> ProjectVersion(raw, Keys(raw, raw, raw)) }
    val merged = MergedProject(this, version.project, emptyList(), emptyList(), version.tasks.mapValues { it.value.fields },
      emptyMap(), version.children, version.tasks.mapValues { it.value.number }, version.links, version.people.mapValues { it.value.fields },
      version.people.mapValues { it.value.number }, version.assignments, version.daysOff, emptyMap(), emptyMap(), emptyMap())
    return checkMerged(merged).isEmpty()
  }

  private fun XmlDocument.randomLink(random: Random) {
    val tasks = elements("task")
    if (tasks.size < 2) return
    val pred = tasks.random(random).getAttribute("uid")
    val succ = tasks.random(random).getAttribute("uid")
    if (pred == succ || linkElement(pred, succ) != null) return
    val depend = link(pred, succ, type = listOf("1", "2", "3", "4").random(random), hardness = listOf("Strong", "Rubber").random(random))
    if (!isSound()) depend.parentNode.removeChild(depend)
  }

  /** One random edit, as a person would make it in the app; [tag] marks the side's new items. */
  private fun XmlDocument.randomEdit(random: Random, tag: String) {
    val tasks = elements("task")
    when (random.nextInt(16)) {
      0, 1 -> tasks.randomOrNull(random)?.setAttribute("name", "${tag}name${random.nextInt(3)}")
      2 -> tasks.randomOrNull(random)?.setAttribute("duration", random.nextInt(1, 10).toString())
      3 -> tasks.randomOrNull(random)?.setAttribute("priority", random.nextInt(4).toString())
      4 -> tasks.randomOrNull(random)?.let { setNotes(it.getAttribute("uid"), "${tag}notes${random.nextInt(3)}") }
      5 -> tasks.randomOrNull(random)?.let { setCustomValue(it.getAttribute("uid"), "Owner", "${tag}owner${random.nextInt(3)}") }
      6, 7 -> {
        val parents = listOf(tasksElement()) + tasks
        val number = nextNumber()
        addTask(parents.random(random), number, "$tag$number-${random.nextInt(1000)}", "$tag new $number")
      }
      8 -> tasks.randomOrNull(random)?.let { removeTask(it.getAttribute("uid")) }
      9 -> tasks.randomOrNull(random)?.let { task ->
        val uid = task.getAttribute("uid")
        val inside = task.getElementsByTagName("task").let { list -> (0 until list.length).map { list.item(it) } }.toSet()
        val parents = (listOf(tasksElement()) + elements("task")).filter { it != task && it !in inside }
        val newParent = parents.random(random)
        val siblings = newParent.children("task").filter { it != task }
        moveTask(uid, newParent, siblings.randomOrNull(random))
        if (!isSound()) {
          // A move that breaks a link is not allowed in the app: undo it by moving back to the top.
          moveTask(uid, tasksElement())
          if (!isSound()) removeTask(uid)
        }
      }
      10 -> randomLink(random)
      11 -> elements("depend").randomOrNull(random)?.let { it.parentNode.removeChild(it) }
      12 -> elements("depend").randomOrNull(random)?.let { depend ->
        val old = depend.getAttribute("type")
        depend.setAttribute("type", listOf("1", "2", "3", "4").random(random))
        if (!isSound()) depend.setAttribute("type", old)
      }
      13 -> {
        val people = elements("resource")
        when (random.nextInt(3)) {
          0 -> addPerson(nextPersonNumber(), "$tag-p${random.nextInt(1000)}", "$tag person")
          1 -> people.randomOrNull(random)?.setAttribute("name", "${tag}person${random.nextInt(3)}")
          else -> people.randomOrNull(random)?.let { person ->
            val number = person.getAttribute("id")
            person.parentNode.removeChild(person)
            elements("allocation").filter { it.getAttribute("resource-id") == number }.forEach { it.parentNode.removeChild(it) }
            elements("vacation").filter { it.getAttribute("resourceid") == number }.forEach { it.parentNode.removeChild(it) }
          }
        }
      }
      14 -> {
        val task = leafTasks().randomOrNull(random) ?: return
        val person = elements("resource").randomOrNull(random) ?: return
        val id = person.children("custom-property").first().getAttribute("value")
        val existing = assignment(task.getAttribute("uid"), id)
        if (existing == null) assign(task.getAttribute("uid"), id, load = "${random.nextInt(1, 11) * 10}.0")
        else if (random.nextBoolean()) existing.parentNode.removeChild(existing)
        else existing.setAttribute("load", "${random.nextInt(1, 11) * 10}.0")
      }
      else -> elements("resource").randomOrNull(random)?.let { person ->
        val vacation = createElement("vacation")
        vacation.setAttribute("start", "2026-03-0${random.nextInt(1, 9)}")
        vacation.setAttribute("end", "2026-03-1${random.nextInt(0, 9)}")
        vacation.setAttribute("resourceid", person.getAttribute("id"))
        elements("vacations").first().appendChild(vacation)
      }
    }
  }

  companion object {
    private const val ROUNDS = 2000

    /**
     * The project as text that ignores what may differ without changing the project: view settings and the
     * order of attributes; tasks, links and assignments are listed by key.
     */
    fun canonical(doc: XmlDocument): String {
      val raw = RawProject(doc)
      val version = ProjectVersion(raw, Keys(raw, raw, raw))
      val text = StringBuilder()
      text.append("project ${version.project.toSortedMap()}\n")
      text.append("task columns ${version.taskColumns.mapValues { it.value.fields.toSortedMap() }.toSortedMap()}\n")
      text.append("person columns ${version.personColumns.mapValues { it.value.fields.toSortedMap() }.toSortedMap()}\n")
      fun tree(parent: String?, depth: Int) {
        version.children[parent].orEmpty().forEach { key ->
          val task = version.tasks.getValue(key)
          text.append("  ".repeat(depth)).append("task ${task.number} $key ${task.fields.toSortedMap()}\n")
          tree(key, depth + 1)
        }
      }
      tree(null, 0)
      version.links.entries.sortedBy { "${it.key}" }.forEach { text.append("link ${it.key} ${it.value.toSortedMap()}\n") }
      version.people.values.forEach { text.append("person ${it.number} ${it.key} ${it.fields.toSortedMap()}\n") }
      version.assignments.entries.sortedBy { "${it.key}" }.forEach { text.append("assignment ${it.key} ${it.value.toSortedMap()}\n") }
      version.daysOff.sortedBy { "$it" }.forEach { text.append("days off $it\n") }
      version.holidays.toSortedMap().forEach { text.append("holiday ${it.key} ${it.value.toSortedMap()}\n") }
      version.baselines.toSortedMap().forEach { text.append("baseline ${it.key} ${it.value}\n") }
      return text.toString()
    }
  }
}

private fun <T> List<T>.randomOrNull(random: Random): T? = if (isEmpty()) null else random(random)
