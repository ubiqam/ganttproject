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
import org.junit.jupiter.api.Assertions.assertTrue
import org.w3c.dom.Element
import org.w3c.dom.Document as XmlDocument

/**
 * A small made-up project: tasks Design (a) and Build (b) linked a → b, a summary Phase (c) with Docs (d) and
 * Test (e), people Alice (pa) and Bob (pb), a task column Owner, a person column Team, a holiday, days off.
 */
internal const val SAMPLE = """<?xml version="1.0" encoding="UTF-8"?>
<project name="Sample" company="" webLink="" view-date="2026-01-05" view-index="0" version="3.4.3400" locale="en_US">
  <description><![CDATA[Made-up project for the merge tests.]]></description>
  <view zooming-state="default:2" id="gantt-chart"/>
  <calendars>
    <day-types>
      <day-type id="0"/>
      <day-type id="1"/>
      <default-week id="1" name="default" sun="1" mon="0" tue="0" wed="0" thu="0" fri="0" sat="1"/>
      <only-show-weekends value="false"/>
      <overriden-day-types/>
      <days/>
    </day-types>
    <date year="2026" month="12" date="25" type="HOLIDAY"><![CDATA[Christmas]]></date>
  </calendars>
  <tasks empty-milestones="true">
    <taskproperties>
      <taskproperty id="tpd0" name="type" type="default" valuetype="icon"/>
      <taskproperty id="tpc0" name="Owner" type="custom" valuetype="text"/>
    </taskproperties>
    <task id="1" uid="a" name="Design" meeting="false" start="2026-01-05" duration="5" complete="0" expand="true">
      <notes><![CDATA[Design notes]]></notes>
      <depend id="2" type="2" difference="0" hardness="Strong"/>
      <customproperty taskproperty-id="tpc0" value="Alice"/>
    </task>
    <task id="2" uid="b" name="Build" meeting="false" start="2026-01-12" duration="5" complete="0" expand="true"/>
    <task id="3" uid="c" name="Phase" meeting="false" start="2026-01-05" duration="10" complete="0" expand="true">
      <task id="4" uid="d" name="Docs" meeting="false" start="2026-01-05" duration="3" complete="0" expand="true"/>
      <task id="5" uid="e" name="Test" meeting="false" start="2026-01-08" duration="7" complete="0" expand="true"/>
    </task>
  </tasks>
  <resources>
    <custom-property-definition id="tpc0" name="Id (auto)" type="text" default-value=""/>
    <custom-property-definition id="tpc1" name="Team" type="text" default-value=""/>
    <resource id="0" name="Alice" function="Default:1" contacts="" phone="">
      <custom-property definition-id="tpc0" value="pa"/>
    </resource>
    <resource id="1" name="Bob" function="Default:1" contacts="" phone="">
      <custom-property definition-id="tpc0" value="pb"/>
      <custom-property definition-id="tpc1" value="Hardware"/>
    </resource>
  </resources>
  <allocations>
    <allocation task-id="1" resource-id="0" function="Default:1" responsible="true" load="100.0"/>
  </allocations>
  <vacations>
    <vacation start="2026-02-02" end="2026-02-06" resourceid="1"/>
  </vacations>
  <previous/>
  <roles roleset-name="Default"/>
</project>
"""

internal fun doc(xml: String): XmlDocument = readProjectXml(xml.trim().toByteArray())

internal fun sample(): XmlDocument = doc(SAMPLE)

/** A copy of [base] with [change] applied. */
internal fun edit(base: XmlDocument, change: XmlDocument.() -> Unit): XmlDocument =
  (base.cloneNode(true) as XmlDocument).apply(change)

internal fun XmlDocument.elements(name: String): List<Element> {
  val list = getElementsByTagName(name)
  return (0 until list.length).map { list.item(it) as Element }
}

internal fun XmlDocument.task(uid: String): Element = elements("task").first { it.getAttribute("uid") == uid }
internal fun XmlDocument.taskOrNull(uid: String): Element? = elements("task").firstOrNull { it.getAttribute("uid") == uid }
internal fun XmlDocument.taskByNumber(number: Int): Element = elements("task").first { it.getAttribute("id") == number.toString() }
internal fun XmlDocument.tasksElement(): Element = elements("tasks").first()

internal fun XmlDocument.addTask(parent: Element, number: Int, uid: String, name: String, start: String = "2026-03-02", duration: Int = 2): Element {
  val task = createElement("task")
  task.setAttribute("id", number.toString())
  task.setAttribute("uid", uid)
  task.setAttribute("name", name)
  task.setAttribute("meeting", "false")
  task.setAttribute("start", start)
  task.setAttribute("duration", duration.toString())
  task.setAttribute("complete", "0")
  task.setAttribute("expand", "true")
  parent.appendChild(task)
  return task
}

internal fun XmlDocument.removeTask(uid: String) {
  val task = task(uid)
  // Its subtasks, links to them and their assignments go with it, as in GanttProject.
  val inside = task.getElementsByTagName("task").let { list -> (0 until list.length).map { list.item(it) as Element } }
  val numbers = (listOf(task) + inside).map { it.getAttribute("id") }.toSet()
  task.parentNode.removeChild(task)
  elements("depend").filter { it.getAttribute("id") in numbers }.forEach { it.parentNode.removeChild(it) }
  elements("allocation").filter { it.getAttribute("task-id") in numbers }.forEach { it.parentNode.removeChild(it) }
}

internal fun XmlDocument.moveTask(uid: String, newParent: Element, before: Element? = null) {
  val task = task(uid)
  task.parentNode.removeChild(task)
  newParent.insertBefore(task, before)
}

internal fun XmlDocument.link(pred: String, succ: String, type: String = "2", hardness: String = "Strong"): Element {
  val depend = createElement("depend")
  depend.setAttribute("id", task(succ).getAttribute("id"))
  depend.setAttribute("type", type)
  depend.setAttribute("difference", "0")
  depend.setAttribute("hardness", hardness)
  val predTask = task(pred)
  predTask.insertBefore(depend, predTask.getElementsByTagName("task").let { if (it.length > 0) it.item(0) else null })
  return depend
}

internal fun XmlDocument.linkElement(pred: String, succ: String): Element? {
  val number = taskOrNull(succ)?.getAttribute("id") ?: return null
  val predTask = taskOrNull(pred) ?: return null
  return predTask.children("depend").firstOrNull { it.getAttribute("id") == number }
}

internal fun XmlDocument.person(id: String): Element = elements("resource").first { person ->
  person.children("custom-property").any { it.getAttribute("definition-id") == personColumnId(PERSON_ID_COLUMN) && it.getAttribute("value") == id }
}

internal fun XmlDocument.personOrNull(id: String): Element? = runCatching { person(id) }.getOrNull()

internal fun XmlDocument.personColumnId(name: String): String =
  elements("custom-property-definition").first { it.getAttribute("name") == name }.getAttribute("id")

internal fun XmlDocument.addPerson(number: Int, id: String, name: String): Element {
  val person = createElement("resource")
  person.setAttribute("id", number.toString())
  person.setAttribute("name", name)
  person.setAttribute("function", "Default:1")
  person.setAttribute("contacts", "")
  person.setAttribute("phone", "")
  val value = createElement("custom-property")
  value.setAttribute("definition-id", personColumnId(PERSON_ID_COLUMN))
  value.setAttribute("value", id)
  person.appendChild(value)
  elements("resources").first().appendChild(person)
  return person
}

internal fun XmlDocument.assign(task: String, person: String, load: String = "100.0"): Element {
  val allocation = createElement("allocation")
  allocation.setAttribute("task-id", task(task).getAttribute("id"))
  allocation.setAttribute("resource-id", person(person).getAttribute("id"))
  allocation.setAttribute("function", "Default:1")
  allocation.setAttribute("responsible", "false")
  allocation.setAttribute("load", load)
  elements("allocations").first().appendChild(allocation)
  return allocation
}

internal fun XmlDocument.assignment(task: String, person: String): Element? {
  val taskNumber = taskOrNull(task)?.getAttribute("id") ?: return null
  val personNumber = personOrNull(person)?.getAttribute("id") ?: return null
  return elements("allocation").firstOrNull { it.getAttribute("task-id") == taskNumber && it.getAttribute("resource-id") == personNumber }
}

internal fun XmlDocument.customValue(task: String, column: String): String? {
  val id = elements("taskproperty").firstOrNull { it.getAttribute("name") == column }?.getAttribute("id") ?: return null
  return task(task).children("customproperty").firstOrNull { it.getAttribute("taskproperty-id") == id }?.getAttribute("value")
}

internal fun XmlDocument.setCustomValue(task: String, column: String, value: String) {
  val id = elements("taskproperty").first { it.getAttribute("name") == column }.getAttribute("id")
  val taskElement = task(task)
  val element = taskElement.children("customproperty").firstOrNull { it.getAttribute("taskproperty-id") == id }
    ?: createElement("customproperty").also {
      it.setAttribute("taskproperty-id", id)
      taskElement.insertBefore(it, taskElement.getElementsByTagName("task").let { list -> if (list.length > 0) list.item(0) else null })
    }
  element.setAttribute("value", value)
}

internal fun XmlDocument.notes(task: String): String? = task(task).child("notes")?.textContent

internal fun XmlDocument.setNotes(task: String, text: String) {
  val taskElement = task(task)
  taskElement.child("notes")?.let { taskElement.removeChild(it) }
  val notes = createElement("notes")
  notes.appendChild(createCDATASection(text))
  taskElement.insertBefore(notes, taskElement.firstChild)
}

/** The uids of the tasks under [parent] (null: the top level), in order. */
internal fun XmlDocument.childUids(parent: String?): List<String> {
  val element = if (parent == null) tasksElement() else task(parent)
  return element.children("task").map { it.getAttribute("uid") }
}

/** Merges, and checks that the merge settled everything and passed the check. */
internal fun mergeClean(base: XmlDocument, yours: XmlDocument, theirs: XmlDocument): MergeResult {
  val result = ProjectMerge(base, yours, theirs).merge()
  assertEquals(emptyList<Conflict>(), result.conflicts, "no clash expected")
  assertEquals(emptyList<String>(), result.problems)
  assertNotNull(result.document)
  return result
}

/** Merges, expecting exactly the clashes [ids], and merges again with [choice] for all of them. */
internal fun mergeChoosing(base: XmlDocument, yours: XmlDocument, theirs: XmlDocument, choice: Side, vararg ids: String): MergeResult {
  val merge = ProjectMerge(base, yours, theirs)
  val first = merge.merge()
  assertEquals(ids.toSet(), first.conflicts.map { it.id }.toSet(), "clashes: ${first.conflicts}")
  assertTrue(first.document == null)
  val result = merge.merge(ids.associateWith { choice })
  assertEquals(emptyList<Conflict>(), result.conflicts)
  assertEquals(emptyList<String>(), result.problems)
  assertNotNull(result.document)
  return result
}
