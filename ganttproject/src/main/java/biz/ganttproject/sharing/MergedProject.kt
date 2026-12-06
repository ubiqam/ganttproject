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

import org.w3c.dom.Element
import org.w3c.dom.Document as XmlDocument

/** The merged project, before it is written as a file. */
internal class MergedProject(
  /** Your version of the file: what the merge doesn't touch (view settings) is kept from it. */
  val template: XmlDocument,
  val project: Fields,
  val taskColumns: List<ColumnItem>,
  val personColumns: List<ColumnItem>,
  /** Task fields by key, the parent included. */
  val tasks: Map<String, Fields>,
  val expanded: Map<String, String?>,
  /** The keys of each task's children in order; the top-level tasks are under null. */
  val children: Map<String?, List<String>>,
  val taskNumbers: Map<String, Int>,
  val links: Map<LinkKey, Fields>,
  /** People in order. */
  val people: Map<String, Fields>,
  val personNumbers: Map<String, Int>,
  val assignments: Map<AssignmentKey, Fields>,
  val daysOff: Set<DayOffKey>,
  val holidays: Map<String, Fields>,
  val roles: Map<String, Fields>,
  val baselines: Map<String, List<BaselineTask>>,
)

/**
 * Checks the merged project before it is written: nothing refers to a missing task or person, the numbers are
 * unique, the task tree is sound, and no link makes a loop or joins a task to a task inside it.
 */
internal fun checkMerged(m: MergedProject): List<String> {
  val problems = mutableListOf<String>()
  fun duplicates(numbers: Collection<Int>) = numbers.groupBy { it }.filter { it.value.size > 1 }.keys
  duplicates(m.taskNumbers.values).forEach { problems.add("Two tasks have the number $it") }
  duplicates(m.personNumbers.values).forEach { problems.add("Two people have the number $it") }

  // The tree: every task once, reached from the top.
  val reached = LinkedHashMap<String, Int>()
  fun walk(parent: String?, depth: Int) {
    if (depth > m.tasks.size) return
    m.children[parent].orEmpty().forEach { key ->
      reached[key] = (reached[key] ?: 0) + 1
      if (m.tasks[key]?.get(PARENT) != parent) problems.add("Task $key is listed under the wrong parent")
      walk(key, depth + 1)
    }
  }
  walk(null, 0)
  m.tasks.keys.filter { reached[it] != 1 }.forEach { problems.add("Task $it is not in the task tree once") }
  reached.keys.filter { it !in m.tasks }.forEach { problems.add("The task tree lists a missing task $it") }

  fun ancestors(key: String): Set<String> {
    val result = LinkedHashSet<String>()
    var p = m.tasks[key]?.get(PARENT)
    while (p != null && result.add(p)) p = m.tasks[p]?.get(PARENT)
    return result
  }
  m.links.keys.forEach { link ->
    when {
      link.pred !in m.tasks || link.succ !in m.tasks -> problems.add("A link refers to a missing task: $link")
      link.pred == link.succ -> problems.add("A task is linked to itself: ${link.pred}")
      link.pred in ancestors(link.succ) || link.succ in ancestors(link.pred) ->
        problems.add("A link joins a task to a task inside it: $link")
    }
  }
  if (hasLinkLoop(m)) problems.add("The links make a loop")
  m.assignments.keys.forEach {
    if (it.task !in m.tasks || it.person !in m.people) problems.add("An assignment refers to a missing task or person: $it")
  }
  m.daysOff.forEach { if (it.person !in m.people) problems.add("Days off refer to a missing person: $it") }
  return problems
}

private fun hasLinkLoop(m: MergedProject): Boolean {
  val edges = HashMap<String, MutableList<String>>()
  fun edge(from: String, to: String) = edges.getOrPut(from) { mutableListOf() }.add(to)
  m.tasks.forEach { (key, fields) ->
    edge("s:$key", "e:$key")
    fields[PARENT]?.let { p -> edge("s:$p", "s:$key"); edge("e:$key", "e:$p") }
  }
  m.links.forEach { (key, fields) ->
    when (fields["type"]) {
      "1" -> edge("s:${key.pred}", "s:${key.succ}")
      "3" -> edge("e:${key.pred}", "e:${key.succ}")
      "4" -> edge("s:${key.pred}", "e:${key.succ}")
      else -> edge("e:${key.pred}", "s:${key.succ}")
    }
  }
  // Kahn's algorithm: a loop leaves nodes that never reach zero incoming edges.
  val incoming = HashMap<String, Int>()
  edges.forEach { (from, targets) -> incoming.putIfAbsent(from, 0); targets.forEach { incoming[it] = (incoming[it] ?: 0) + 1 } }
  val queue = ArrayDeque(incoming.filter { it.value == 0 }.keys)
  var seen = 0
  while (queue.isNotEmpty()) {
    val node = queue.removeFirst()
    seen++
    edges[node].orEmpty().forEach { next ->
      val left = incoming.getValue(next) - 1
      incoming[next] = left
      if (left == 0) queue.addLast(next)
    }
  }
  return seen < incoming.size
}

/** Writes the merged project as a file, keeping from yours what the merge doesn't touch. */
internal fun writeMerged(m: MergedProject): XmlDocument {
  val doc = m.template.cloneNode(true) as XmlDocument
  val root = doc.documentElement
  val project = m.project

  fun element(name: String, vararg attributes: Pair<String, String?>): Element = doc.createElement(name).also { el ->
    attributes.forEach { (attr, value) -> if (value != null) el.setAttribute(attr, value) }
  }
  fun Element.clear(vararg names: String) {
    names.forEach { name -> children(name).forEach { removeChild(it) } }
  }
  /** The top-level element [name], created in its usual place if yours doesn't have it. */
  fun section(name: String): Element = root.child(name) ?: element(name).also { created ->
    val later = TOP_LEVEL_ORDER.drop(TOP_LEVEL_ORDER.indexOf(name) + 1)
    val next = later.firstNotNullOfOrNull { root.child(it) }
    root.insertBefore(created, next)
  }
  fun cdata(parent: Element, name: String, text: String, vararg attributes: Pair<String, String?>) =
    parent.appendChild(element(name, *attributes).also { it.appendChild(doc.createCDATASection(text)) })

  root.setAttribute("name", project["name"] ?: "")
  root.setAttribute("company", project["company"] ?: "")
  root.setAttribute("webLink", project["webLink"] ?: "")
  root.clear("description")
  project["description"]?.let { description ->
    val created = element("description").also { it.appendChild(doc.createCDATASection(description)) }
    root.insertBefore(created, root.firstChild)
  }

  // Calendar and holidays.
  val calendars = section("calendars")
  project["calendar"]?.let { calendars.setAttribute("base-id", it) } ?: calendars.removeAttribute("base-id")
  calendars.child("day-types")?.let { dayTypes ->
    project["weekends"]?.let { weekends ->
      dayTypes.child("default-week")?.let { week ->
        weekends.split(",").forEach { pair ->
          val (day, value) = pair.split("=", limit = 2).let { it[0] to it.getOrElse(1) { "" } }
          week.setAttribute(day, value)
        }
      }
    }
    project["only-show-weekends"]?.let { value -> dayTypes.child("only-show-weekends")?.setAttribute("value", value) }
  }
  calendars.clear("date")
  m.holidays.forEach { (key, fields) ->
    val (year, month, day) = key.split("-", limit = 3)
    val attributes = arrayOf("year" to year, "month" to month, "date" to day, "type" to fields["type"], "color" to fields["color"])
    val title = fields["title"]
    if (title != null) cdata(calendars, "date", title, *attributes) else calendars.appendChild(element("date", *attributes))
  }

  // Tasks.
  val tasks = section("tasks")
  project["empty-milestones"]?.let { tasks.setAttribute("empty-milestones", it) } ?: tasks.removeAttribute("empty-milestones")
  val properties = tasks.child("taskproperties") ?: element("taskproperties").also { tasks.insertBefore(it, tasks.firstChild) }
  properties.children("taskproperty").filter { it.getAttribute("type") == "custom" }.forEach { properties.removeChild(it) }
  m.taskColumns.forEach { column ->
    val el = element("taskproperty", "id" to column.id, "name" to column.name)
    column.fields.forEach { (name, value) -> if (name != "simple-select") el.setAttribute(name, value) }
    column.fields["simple-select"]?.let { el.appendChild(element("simple-select", "select" to it)) }
    properties.appendChild(el)
  }
  tasks.clear("task")
  val taskColumnIds = m.taskColumns.associate { it.name to it.id }
  val linksFrom = m.links.entries.groupBy { it.key.pred }
  fun writeTask(parent: Element, key: String) {
    val fields = m.tasks.getValue(key)
    val el = element("task", "id" to m.taskNumbers.getValue(key).toString(), "uid" to key.takeUnless { it.startsWith("#") })
    val names = TASK_ATTRIBUTE_ORDER.filter { it in fields } + fields.keys.filter { it !in TASK_ATTRIBUTE_ORDER }
    names.forEach { name ->
      if (name != NOTES && name != PARENT && !name.startsWith(CUSTOM)) el.setAttribute(name, fields.getValue(name))
    }
    m.expanded[key]?.let { el.setAttribute("expand", it) }
    fields[NOTES]?.let { cdata(el, "notes", it) }
    linksFrom[key].orEmpty().forEach { (link, values) ->
      el.appendChild(element("depend", "id" to m.taskNumbers.getValue(link.succ).toString(),
        "type" to values["type"], "difference" to values["difference"], "hardness" to values["hardness"]))
    }
    m.taskColumns.forEach { column ->
      fields[CUSTOM + column.name]?.let { value ->
        el.appendChild(element("customproperty", "taskproperty-id" to taskColumnIds[column.name], "value" to value))
      }
    }
    m.children[key].orEmpty().forEach { writeTask(el, it) }
    parent.appendChild(el)
  }
  m.children[null].orEmpty().forEach { writeTask(tasks, it) }

  // People, assignments, days off.
  val resources = section("resources")
  resources.clear("custom-property-definition", "resource")
  m.personColumns.forEach { column ->
    val el = element("custom-property-definition", "id" to column.id, "name" to column.name)
    column.fields.forEach { (name, value) -> el.setAttribute(name, value) }
    resources.appendChild(el)
  }
  val idColumn = m.personColumns.find { it.name == PERSON_ID_COLUMN }
  m.people.forEach { (key, fields) ->
    val el = element("resource", "id" to m.personNumbers.getValue(key).toString())
    fields.forEach { (name, value) -> if (!name.startsWith(CUSTOM) && !name.startsWith(RATE)) el.setAttribute(name, value) }
    fields.forEach { (name, value) -> if (name.startsWith(RATE)) el.appendChild(element("rate", "name" to name.removePrefix(RATE), "value" to value)) }
    if (idColumn != null && !key.startsWith("#")) el.appendChild(element("custom-property", "definition-id" to idColumn.id, "value" to key))
    m.personColumns.forEach { column ->
      val value = fields[CUSTOM + column.name]
      if (column.name != PERSON_ID_COLUMN && value != null && value != column.fields["default-value"]) {
        el.appendChild(element("custom-property", "definition-id" to column.id, "value" to value))
      }
    }
    resources.appendChild(el)
  }
  val allocations = section("allocations")
  allocations.clear("allocation")
  m.assignments.forEach { (key, fields) ->
    allocations.appendChild(element("allocation", "task-id" to m.taskNumbers.getValue(key.task).toString(),
      "resource-id" to m.personNumbers.getValue(key.person).toString(), "function" to fields["function"],
      "responsible" to fields["responsible"], "load" to fields["load"]))
  }
  val vacations = section("vacations")
  vacations.clear("vacation")
  m.daysOff.forEach { off ->
    vacations.appendChild(element("vacation", "start" to off.start, "end" to off.end,
      "resourceid" to m.personNumbers.getValue(off.person).toString()))
  }

  // Baselines.
  val previous = section("previous")
  previous.clear("previous-tasks")
  m.baselines.forEach { (name, entries) ->
    val baseline = element("previous-tasks", "name" to name)
    entries.forEach { entry ->
      val number = m.taskNumbers[entry.task]?.toString() ?: entry.task.removePrefix("#")
      val el = element("previous-task", "id" to number)
      entry.fields.forEach { (attr, value) -> el.setAttribute(attr, value) }
      baseline.appendChild(el)
    }
    previous.appendChild(baseline)
  }

  // Roles: the role sets in use, then the project's own roles.
  root.clear("roles")
  project["role-sets"]?.split(",")?.forEach { root.appendChild(element("roles", "roleset-name" to it)) }
  if (m.roles.isNotEmpty()) {
    val roles = element("roles")
    m.roles.forEach { (id, fields) -> roles.appendChild(element("role", "id" to id, "name" to fields["name"])) }
    root.appendChild(roles)
  }
  return doc
}

private val TOP_LEVEL_ORDER = listOf("description", "view", "calendars", "tasks", "resources", "allocations", "vacations", "previous", "roles")

/** Task attributes in the order GanttProject writes them. */
private val TASK_ATTRIBUTE_ORDER = listOf("name", "color", "shape", "meeting", "project", "start", "duration", "complete",
  "thirdDate", "thirdDate-constraint", "priority", "webLink", "cost-manual-value", "cost-calculated")
