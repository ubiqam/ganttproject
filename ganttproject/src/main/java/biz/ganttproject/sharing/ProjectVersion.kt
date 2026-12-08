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
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.OutputKeys
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult
import org.w3c.dom.Document as XmlDocument

/**
 * The values of one item of a project (a task, a person, a link...), by field name. A field that is missing and
 * a field without a value mean the same: values are never null and never empty.
 */
typealias Fields = Map<String, String>

/** Field-name prefix of a custom column's value; the column is named after the prefix. */
internal const val CUSTOM = "c:"
/** Field name of a task's place in the task tree: the key of its parent task, missing at the top level. */
internal const val PARENT = "parent"
internal const val NOTES = "notes"
/** Field-name prefix of a person's pay rates; the rate's name comes after it. */
internal const val RATE = "rate:"

/** The hidden person column that holds a person's permanent identifier. */
const val PERSON_ID_COLUMN = "Id (auto)"

/** A task of one version of the project. [key] is its permanent identifier, the same in every version. */
internal class TaskItem(val key: String, val number: Int, val fields: Fields, val expanded: String?)

/** A person of one version of the project. */
internal class PersonItem(val key: String, val number: Int, val fields: Fields)

/** A custom column, matched by [name] between versions; [id] is this version's own code for it (tpc0...). */
internal class ColumnItem(val name: String, val id: String, val fields: Fields)

/** A link from task [pred] to task [succ] (by task keys). */
internal data class LinkKey(val pred: String, val succ: String)

/** An assignment of person [person] to task [task] (by keys). */
internal data class AssignmentKey(val task: String, val person: String)

/** A person's days off, from [start] to [end]. */
internal data class DayOffKey(val person: String, val start: String, val end: String)

/** A baseline task: the task's key, or "#<number>" for a task the version doesn't have, and its other values. */
internal data class BaselineTask(val task: String, val fields: Fields)

/**
 * One version of a project file (the base, yours or theirs), with every item filed under a key that is the same
 * in all three versions (see [Keys]).
 */
internal class ProjectVersion(raw: RawProject, keys: Keys) {
  val document: XmlDocument = raw.document

  val project: Fields
  val taskColumns: Map<String, ColumnItem>
  val personColumns: Map<String, ColumnItem>
  val tasks = LinkedHashMap<String, TaskItem>()
  /** The keys of each task's children in order; the top-level tasks are under null. */
  val children = HashMap<String?, MutableList<String>>()
  val links = LinkedHashMap<LinkKey, Fields>()
  val people = LinkedHashMap<String, PersonItem>()
  val assignments = LinkedHashMap<AssignmentKey, Fields>()
  val daysOff = LinkedHashSet<DayOffKey>()
  /** Holidays by "year-month-day" (the year is empty for a holiday every year). */
  val holidays = LinkedHashMap<String, Fields>()
  /** The project's own roles, by id. */
  val roles = LinkedHashMap<String, Fields>()
  val baselines = LinkedHashMap<String, List<BaselineTask>>()

  init {
    val root = raw.document.documentElement
    taskColumns = raw.taskColumns.associate { it.name to it }
    personColumns = raw.personColumns.associate { it.name to it }

    project = fields {
      put("name", root.attr("name"))
      put("company", root.attr("company"))
      put("webLink", root.attr("webLink"))
      put("description", root.child("description")?.textContent)
      put("empty-milestones", raw.tasksElement?.attr("empty-milestones"))
      raw.calendars?.let { calendars ->
        put("calendar", calendars.attr("base-id"))
        calendars.child("day-types")?.let { dayTypes ->
          dayTypes.child("default-week")?.let { week ->
            put("weekends", WEEK_DAYS.joinToString(",") { "$it=${week.attr(it) ?: ""}" })
          }
          put("only-show-weekends", dayTypes.child("only-show-weekends")?.attr("value"))
        }
      }
      put("role-sets", root.children("roles").mapNotNull { it.attr("roleset-name") }.sorted().joinToString(",").ifEmpty { null })
    }

    val taskColumnNames = raw.taskColumns.associate { it.id to it.name }
    val numberToTask = HashMap<Int, String>()
    raw.tasks.forEach { numberToTask[it.number] = keys.task(it) }
    raw.tasks.forEach { task ->
      val key = keys.task(task)
      val parentKey = task.parent?.let { keys.task(it) }
      val element = task.element
      val values = fields {
        element.attributeMap().forEach { (name, value) -> if (name !in TASK_KEY_ATTRS) put(name, value) }
        put(NOTES, element.child("notes")?.textContent)
        put(PARENT, parentKey)
        element.children("customproperty").forEach { value ->
          taskColumnNames[value.attr("taskproperty-id")]?.let { name -> put(CUSTOM + name, value.attr("value")) }
        }
      }
      tasks[key] = TaskItem(key, task.number, values, element.attr("expand"))
      children.getOrPut(parentKey) { mutableListOf() }.add(key)
    }
    raw.tasks.forEach { task ->
      task.element.children("depend").forEach { depend ->
        val succ = depend.attr("id")?.toIntOrNull()?.let { numberToTask[it] } ?: return@forEach
        links[LinkKey(keys.task(task), succ)] = fields {
          put("type", depend.attr("type"))
          put("difference", depend.attr("difference"))
          put("hardness", depend.attr("hardness"))
        }
      }
    }

    val personColumnNames = raw.personColumns.associate { it.id to it.name }
    val numberToPerson = HashMap<Int, String>()
    raw.people.forEach { person ->
      val key = keys.person(person)
      numberToPerson[person.number] = key
      val element = person.element
      people[key] = PersonItem(key, person.number, fields {
        element.attributeMap().forEach { (name, value) -> if (name != "id") put(name, value) }
        element.children("rate").forEach { rate -> rate.attr("name")?.let { put(RATE + it, rate.attr("value")) } }
        element.children("custom-property").forEach { value ->
          val name = personColumnNames[value.attr("definition-id")] ?: return@forEach
          if (name != PERSON_ID_COLUMN && value.attr("value") != raw.personColumnDefault(name)) {
            put(CUSTOM + name, value.attr("value"))
          }
        }
      })
    }
    raw.child("allocations")?.children("allocation")?.forEach { allocation ->
      val task = allocation.attr("task-id")?.toIntOrNull()?.let { numberToTask[it] } ?: return@forEach
      val person = allocation.attr("resource-id")?.toIntOrNull()?.let { numberToPerson[it] } ?: return@forEach
      assignments[AssignmentKey(task, person)] = fields {
        put("function", allocation.attr("function"))
        put("responsible", allocation.attr("responsible"))
        put("load", allocation.attr("load"))
      }
    }
    raw.child("vacations")?.children("vacation")?.forEach { vacation ->
      val person = vacation.attr("resourceid")?.toIntOrNull()?.let { numberToPerson[it] } ?: return@forEach
      daysOff.add(DayOffKey(person, vacation.attr("start") ?: "", vacation.attr("end") ?: ""))
    }
    raw.calendars?.children("date")?.forEach { date ->
      holidays["${date.attr("year") ?: ""}-${date.attr("month")}-${date.attr("date")}"] = fields {
        put("type", date.attr("type"))
        put("color", date.attr("color"))
        put("title", date.textContent)
      }
    }
    root.children("roles").filter { it.attr("roleset-name") == null }.forEach { roleList ->
      roleList.children("role").forEach { role ->
        role.attr("id")?.let { roles[it] = fields { put("name", role.attr("name")) } }
      }
    }
    raw.child("previous")?.children("previous-tasks")?.forEach { baseline ->
      val name = baseline.attr("name") ?: return@forEach
      baselines[name] = baseline.children("previous-task").map { entry ->
        val number = entry.attr("id")?.toIntOrNull()
        BaselineTask(number?.let { numberToTask[it] } ?: "#${entry.attr("id")}", fields {
          entry.attributeMap().forEach { (name, value) -> if (name != "id") put(name, value) }
        })
      }
    }
  }

  /** The task's parent key, or null at the top level. */
  fun parentOf(key: String): String? = tasks[key]?.fields?.get(PARENT)

  companion object {
    val WEEK_DAYS = listOf("sun", "mon", "tue", "wed", "thu", "fri", "sat")
    /** Task attributes that are not merged as fields: the number and key, and the expanded state (a view setting). */
    val TASK_KEY_ATTRS = setOf("id", "uid", "expand")
  }
}

/** A task as written in one file, before keys are given out. */
internal class RawTask(val number: Int, val uid: String?, val parent: RawTask?, val element: Element)

/** A person as written in one file, before keys are given out; [idValue] is the hidden identifier, if any. */
internal class RawPerson(val number: Int, val idValue: String?, val element: Element)

/** A project file read into elements. */
internal class RawProject(val document: XmlDocument) {
  private val root: Element = document.documentElement.also {
    require(it.tagName == "project") { "Not a GanttProject file: the root element is <${it.tagName}>" }
  }
  val tasksElement: Element? = root.child("tasks")
  val calendars: Element? = root.child("calendars")
  val resourcesElement: Element? = root.child("resources")
  val taskColumns: List<ColumnItem> =
    tasksElement?.child("taskproperties")?.children("taskproperty")?.filter { it.attr("type") == "custom" }?.mapNotNull { column ->
      val name = column.attr("name") ?: return@mapNotNull null
      ColumnItem(name, column.attr("id") ?: return@mapNotNull null, fields {
        column.attributeMap().forEach { (attr, value) -> if (attr != "id" && attr != "name") put(attr, value) }
        column.child("simple-select")?.let { put("simple-select", it.attr("select")) }
      })
    } ?: emptyList()
  val personColumns: List<ColumnItem> =
    resourcesElement?.children("custom-property-definition")?.mapNotNull { column ->
      val name = column.attr("name") ?: return@mapNotNull null
      ColumnItem(name, column.attr("id") ?: return@mapNotNull null, fields {
        column.attributeMap().forEach { (attr, value) -> if (attr != "id" && attr != "name") put(attr, value) }
      })
    } ?: emptyList()
  val tasks: List<RawTask> = mutableListOf<RawTask>().also { result ->
    fun collect(element: Element, parent: RawTask?) {
      element.children("task").forEach { taskElement ->
        val number = taskElement.attr("id")?.toIntOrNull() ?: return@forEach
        val task = RawTask(number, taskElement.attr("uid"), parent, taskElement)
        result.add(task)
        collect(taskElement, task)
      }
    }
    tasksElement?.let { collect(it, null) }
  }
  val people: List<RawPerson> = run {
    val idColumn = personColumns.find { it.name == PERSON_ID_COLUMN }?.id
    resourcesElement?.children("resource")?.mapNotNull { person ->
      val number = person.attr("id")?.toIntOrNull() ?: return@mapNotNull null
      val idValue = idColumn?.let { id -> person.children("custom-property").find { it.attr("definition-id") == id }?.attr("value") }
      RawPerson(number, idValue, person)
    } ?: emptyList()
  }

  fun child(name: String): Element? = root.child(name)

  fun personColumnDefault(name: String): String? = personColumns.find { it.name == name }?.fields?.get("default-value")
}

/**
 * Gives every task and person a key that is the same in the three versions: a task's uid, a person's hidden
 * identifier. A file written before those existed has none, and the app gives them out when it loads the file;
 * such a task or person is matched by its number with the version that has the identifier, so that the first
 * merge after the upgrade still matches everything. When two versions gave the same item different
 * identifiers, theirs is kept.
 */
internal class Keys(theirs: RawProject, yours: RawProject, base: RawProject) {
  private val taskKeys = HashMap<RawTask, String>()
  private val personKeys = HashMap<RawPerson, String>()

  init {
    val versions = listOf(theirs, yours, base)
    giveKeys(versions.map { version -> version.tasks.map { Triple(it, it.number, it.uid) } }, taskKeys)
    giveKeys(versions.map { version -> version.people.map { Triple(it, it.number, it.idValue) } }, personKeys)
  }

  fun task(task: RawTask): String = taskKeys.getValue(task)
  fun person(person: RawPerson): String = personKeys.getValue(person)

  private fun <T> giveKeys(versions: List<List<Triple<T, Int, String?>>>, result: MutableMap<T, String>) {
    val sets = UnionFind()
    // Numbers that have an identifier in some version: those of a version without one are the same item.
    val identified = HashMap<Int, MutableList<String>>()
    versions.forEach { items -> items.forEach { (_, number, id) -> if (id != null) identified.getOrPut(number) { mutableListOf() }.add(id) } }
    versions.forEach { items ->
      items.forEach { (_, number, id) ->
        if (id == null) identified[number]?.forEach { sets.union("#$number", "=$it") }
      }
    }
    // The preferred name of each set: theirs' identifier, then yours', then the base's, then the number.
    val preferred = HashMap<String, String>()
    versions.forEach { items -> items.forEach { (_, _, id) -> if (id != null) preferred.putIfAbsent(sets.find("=$id"), id) } }
    versions.forEach { items -> items.forEach { (_, number, id) -> if (id == null) preferred.putIfAbsent(sets.find("#$number"), "#$number") } }
    versions.forEach { items ->
      items.forEach { (item, number, id) -> result[item] = preferred.getValue(sets.find(if (id != null) "=$id" else "#$number")) }
    }
  }

  private class UnionFind {
    private val parent = HashMap<String, String>()
    fun find(x: String): String {
      var root = x
      while (true) { root = parent[root]?.takeIf { it != root } ?: break }
      var node = x
      while (node != root) { val next = parent[node] ?: break; parent[node] = root; node = next }
      return root
    }
    fun union(a: String, b: String) {
      val ra = find(a)
      val rb = find(b)
      if (ra != rb) parent[ra] = rb
    }
  }
}

/** Reads the three versions with shared keys. */
internal fun readVersions(base: XmlDocument, yours: XmlDocument, theirs: XmlDocument): Triple<ProjectVersion, ProjectVersion, ProjectVersion> {
  val rawBase = RawProject(base)
  val rawYours = RawProject(yours)
  val rawTheirs = RawProject(theirs)
  val keys = Keys(rawTheirs, rawYours, rawBase)
  return Triple(ProjectVersion(rawBase, keys), ProjectVersion(rawYours, keys), ProjectVersion(rawTheirs, keys))
}

/**
 * The content of a project as text, with the values that a merge compares and no view settings: two files with the
 * same content hold the same project.
 */
internal fun projectContent(doc: XmlDocument): String {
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

// ---------------------------------------------------------------------------------------------------------------
// XML helpers

private val xmlFactory = DocumentBuilderFactory.newInstance().also {
  it.isValidating = false
  it.isNamespaceAware = false
  it.isCoalescing = true
  it.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
  it.setFeature("http://xml.org/sax/features/external-general-entities", false)
  it.setFeature("http://xml.org/sax/features/external-parameter-entities", false)
  it.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
  it.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "")
  it.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "")
}

/** Reads a project file. */
fun readProjectXml(bytes: ByteArray): XmlDocument =
  xmlFactory.newDocumentBuilder().parse(ByteArrayInputStream(bytes))

/** Writes a project document as a file. */
fun writeProjectXml(document: XmlDocument): ByteArray {
  val transformer = TransformerFactory.newInstance().newTransformer()
  transformer.setOutputProperty(OutputKeys.ENCODING, "UTF-8")
  transformer.setOutputProperty(OutputKeys.INDENT, "yes")
  return ByteArrayOutputStream().also { transformer.transform(DOMSource(document), StreamResult(it)) }.toByteArray()
}

internal fun Element.attr(name: String): String? = if (hasAttribute(name)) getAttribute(name) else null

internal fun Element.children(name: String): List<Element> {
  val result = mutableListOf<Element>()
  var node: Node? = firstChild
  while (node != null) {
    if (node is Element && node.tagName == name) result.add(node)
    node = node.nextSibling
  }
  return result
}

internal fun Element.child(name: String): Element? = children(name).firstOrNull()

internal fun Element.attributeMap(): Map<String, String> {
  val result = LinkedHashMap<String, String>()
  for (i in 0 until attributes.length) {
    val attribute = attributes.item(i)
    result[attribute.nodeName] = attribute.nodeValue
  }
  return result
}

/** Builds [Fields], leaving out missing and empty values. */
internal fun fields(build: FieldsBuilder.() -> Unit): Fields = FieldsBuilder().apply(build).result

internal class FieldsBuilder {
  val result = LinkedHashMap<String, String>()
  fun put(name: String, value: String?) {
    if (!value.isNullOrEmpty()) result[name] = value
  }
}
