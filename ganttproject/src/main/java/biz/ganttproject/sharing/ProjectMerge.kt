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

import net.sourceforge.ganttproject.task.PartTimeRule
import net.sourceforge.ganttproject.task.PartTimeScheduler
import org.w3c.dom.Document as XmlDocument

/** The two sides of a merge: your open project, and the file that someone else saved. */
enum class Side {
  YOURS, THEIRS;

  val other: Side get() = if (this == YOURS) THEIRS else YOURS
}

/** A clash that a person has to settle: both sides changed the same thing differently. */
data class Conflict(
  /** Stable between runs of the same merge, so that a choice can be passed back. */
  val id: String,
  val kind: Kind,
  /** What it is about: "Task 12 Regfile write tool", "Bob", "Holiday 2026-12-25". */
  val item: String,
  /** The field, for a [Kind.FIELD] clash: "Name", "Work (days)". */
  val field: String?,
  /** Your value, or what you did with the item ([DELETED], [CHANGED]). */
  val yours: String?,
  /** Their value, or what they did with the item. */
  val theirs: String?,
) {
  enum class Kind {
    /** Both changed the same field to different values. */
    FIELD,
    /** One side deleted the item, the other changed it: keep it with the changes, or delete it. */
    DELETED,
    /** Both moved a task to different places. */
    MOVED,
    /** Each side's changes are fine alone, but together they make a loop of links or of the task tree. */
    LOOP,
  }

  companion object {
    const val DELETED = "deleted"
    const val CHANGED = "changed"
  }
}

/** A change that came with their version, for the list behind "Show". */
data class IncomingChange(val item: String, val field: String?, val old: String?, val new: String?)

class MergeResult(
  /** The merged project; null while a clash is unsettled or if the merged project failed the check. */
  val document: XmlDocument?,
  /** The clashes not settled by the choices passed in. */
  val conflicts: List<Conflict>,
  val incoming: List<IncomingChange>,
  /** What failed the check of the merged project; empty when it passed. */
  val problems: List<String>,
  /** Tasks added on your side whose numbers were taken by theirs: old number to new number. */
  val renumberedTasks: Map<Int, Int>,
  val renumberedPeople: Map<Int, Int>,
)

/**
 * Three-way merge of a project: [base] is the file as it was when you last opened, saved or refreshed it,
 * [yours] is your open project, [theirs] is the file on disk now.
 *
 * Items are matched by key (see [Keys]); a change is anything that differs from the base. Every change from both
 * sides is taken, and only a field that both sides changed differently is a clash. [merge] returns the clashes
 * that the choices passed in don't settle; when there are none, it returns the merged project.
 */
class ProjectMerge(base: XmlDocument, yours: XmlDocument, theirs: XmlDocument) {
  private val b: ProjectVersion
  private val y: ProjectVersion
  private val t: ProjectVersion

  init {
    val (vb, vy, vt) = readVersions(base, yours, theirs)
    b = vb; y = vy; t = vt
  }

  fun merge(choices: Map<String, Side> = emptyMap()): MergeResult = Run(choices).result

  private fun version(side: Side) = if (side == Side.YOURS) y else t

  private inner class Run(private val choices: Map<String, Side>) {
    private val open = LinkedHashMap<String, Conflict>()
    private val incoming = mutableListOf<IncomingChange>()
    private val problems = mutableListOf<String>()
    val result: MergeResult

    init {
      result = mergeAll()
    }

    /** The side chosen for a clash; an unsettled clash is noted, and their side is taken meanwhile. */
    private fun decide(conflict: Conflict): Side = choices[conflict.id] ?: run {
      open.putIfAbsent(conflict.id, conflict)
      Side.THEIRS
    }

    private fun mergeAll(): MergeResult {
      // Columns first: a task's or person's custom values exist only for the columns that the merge keeps.
      val taskColumns = mergeColumns("task-column", b.taskColumns, y.taskColumns, t.taskColumns) { side, name ->
        valuesChanged(version(side).tasks.mapValues { it.value.fields }, b.tasks.mapValues { it.value.fields }, name)
      }
      val personColumns = mergeColumns("person-column", b.personColumns, y.personColumns, t.personColumns) { side, name ->
        valuesChanged(version(side).people.mapValues { it.value.fields }, b.people.mapValues { it.value.fields }, name)
      }
      val project = mergeFields("project", "Project", b.project, y.project, t.project)

      val tasks = TaskMerge(taskColumns)
      val people = mergePeople(personColumns)
      val keptPeople = people.keys
      val assignments = mergeItems("assignment", b.assignments, y.assignments, t.assignments,
        label = { "Assignment of ${personLabel(it.person)} to ${taskLabel(it.task)}" },
        cascade = { side, key -> key.task !in version(side).tasks || key.person !in version(side).people },
      ).filterKeys { it.task in tasks.kept && it.person in keptPeople }
      val daysOff = mergeDaysOff().filterTo(LinkedHashSet()) { it.person in keptPeople }
      val holidays = mergeItems("holiday", b.holidays, y.holidays, t.holidays, label = { "Holiday $it" })
      val roles = mergeItems("role", b.roles, y.roles, t.roles, label = { "Role ${it}" })
      // A baseline is one value: the merge takes one side's whole baseline.
      val baselines = mergeItems("baseline",
        b.baselines.mapValues { baselineFields(it.value) }, y.baselines.mapValues { baselineFields(it.value) },
        t.baselines.mapValues { baselineFields(it.value) }, label = { "Baseline $it" },
      ).mapValues { (name, merged) -> listOf(y, t, b).mapNotNull { it.baselines[name] }.first { baselineFields(it) == merged } }

      val taskNumbers = numbers(tasks.order, t.tasks.mapValues { it.value.number }, y.tasks.mapValues { it.value.number })
      val personNumbers = numbers(people.keys.toList(), t.people.mapValues { it.value.number }, y.people.mapValues { it.value.number })
      val merged = MergedProject(
        template = y.document,
        project = project,
        taskColumns = columnIds(taskColumns, y.taskColumns, t.taskColumns, "tpc"),
        personColumns = columnIds(personColumns, y.personColumns, t.personColumns, "tpc"),
        tasks = tasks.fields,
        expanded = tasks.kept.associateWith { (y.tasks[it] ?: t.tasks[it])?.expanded },
        children = tasks.children,
        taskNumbers = taskNumbers.numbers,
        links = tasks.links,
        people = people,
        personNumbers = personNumbers.numbers,
        assignments = assignments,
        daysOff = daysOff,
        holidays = holidays,
        roles = roles,
        baselines = baselines,
      )
      problems.addAll(checkMerged(merged))
      val document = if (open.isEmpty() && problems.isEmpty()) writeMerged(merged) else null
      return MergeResult(document, open.values.toList(), incoming, problems, taskNumbers.renumbered, personNumbers.renumbered)
    }

    // -----------------------------------------------------------------------------------------------------------
    // The three-way rule

    /** The merged value of one field; [clash] picks a side when both changed it differently. */
    private fun mergeValue(base: String?, yours: String?, theirs: String?, clash: () -> Side): String? = when {
      yours == theirs -> yours
      yours == base -> theirs
      theirs == base -> yours
      else -> if (clash() == Side.YOURS) yours else theirs
    }

    /**
     * Merges the fields of an item that both sides have; [base] is null for an item that both added. The fields
     * in [quietly] are recalculated by the app after the merge: when both changed them, theirs is taken
     * without asking.
     */
    private fun mergeFields(id: String, item: String, base: Fields?, yours: Fields, theirs: Fields,
                            quietly: Set<String> = emptySet(), skip: Set<String> = emptySet()): MutableMap<String, String> {
      val result = LinkedHashMap<String, String>()
      val names = LinkedHashSet<String>().apply { addAll(yours.keys); addAll(theirs.keys); base?.let { addAll(it.keys) } }
      for (name in names) {
        if (name in skip) continue
        val bv = base?.get(name)
        val yv = yours[name]
        val tv = theirs[name]
        val value = mergeValue(bv, yv, tv) {
          if (name in quietly) Side.THEIRS
          else decide(Conflict("$id:$name", if (name == PARENT) Conflict.Kind.MOVED else Conflict.Kind.FIELD, item,
            fieldLabel(name), display(name, yv), display(name, tv)))
        }
        if (value != null) result[name] = value
        if (value == tv && tv != yv && tv != bv && name !in quietly) {
          incoming.add(IncomingChange(item, fieldLabel(name), display(name, bv), display(name, tv)))
        }
      }
      return result
    }

    /**
     * Merges one kind of item by key. An item deleted on one side and changed on the other is a clash, unless
     * [cascade] says that the side deleted it only because it deleted something the item refers to: then the item
     * stays, and goes later if what it refers to went. [changedBesides] tells whether a side changed what refers
     * to the item, which also counts as changing it.
     */
    private fun <K> mergeItems(kind: String, base: Map<K, Fields>, yours: Map<K, Fields>, theirs: Map<K, Fields>,
                               label: (K) -> String,
                               changedBesides: (Side, K) -> Boolean = { _, _ -> false },
                               cascade: (Side, K) -> Boolean = { _, _ -> false },
                               quietly: (K) -> Set<String> = { emptySet() }): LinkedHashMap<K, Fields> {
      val result = LinkedHashMap<K, Fields>()
      val keys = LinkedHashSet<K>().apply { addAll(yours.keys); addAll(theirs.keys) }
      for (key in keys) {
        val bf = base[key]
        val yf = yours[key]
        val tf = theirs[key]
        val id = "$kind:${keyText(key)}"
        when {
          yf != null && tf != null -> result[key] = mergeFields(id, label(key), bf, yf, tf, quietly(key))
          yf != null && bf == null -> result[key] = yf
          tf != null && bf == null -> {
            result[key] = tf
            incoming.add(IncomingChange(label(key), null, null, "added"))
          }
          else -> {
            // Deleted on one side, still there on the other.
            val keeper = if (yf != null) Side.YOURS else Side.THEIRS
            val kept = yf ?: tf!!
            val deleter = keeper.other
            if (cascade(deleter, key)) {
              result[key] = kept
            } else if (kept != bf || changedBesides(keeper, key)) {
              if (decideDeletion(id, label(key), deleter) == keeper) result[key] = kept
              else if (deleter == Side.THEIRS) incoming.add(IncomingChange(label(key), null, null, "deleted"))
            } else if (deleter == Side.THEIRS) {
              incoming.add(IncomingChange(label(key), null, null, "deleted"))
            }
          }
        }
      }
      return result
    }

    private fun decideDeletion(id: String, item: String, deleter: Side): Side = decide(Conflict("$id:deleted",
      Conflict.Kind.DELETED, item, null,
      if (deleter == Side.YOURS) Conflict.DELETED else Conflict.CHANGED,
      if (deleter == Side.THEIRS) Conflict.DELETED else Conflict.CHANGED))

    // -----------------------------------------------------------------------------------------------------------
    // Columns

    /** Column definitions by name; a column deleted on one side and used on the other is a clash. */
    private fun mergeColumns(kind: String, base: Map<String, ColumnItem>, yours: Map<String, ColumnItem>,
                             theirs: Map<String, ColumnItem>, valuesChanged: (Side, String) -> Boolean): Map<String, Fields> =
      mergeItems(kind, base.mapValues { it.value.fields }, yours.mapValues { it.value.fields },
        theirs.mapValues { it.value.fields }, label = { "Column $it" }, changedBesides = valuesChanged)

    private fun valuesChanged(side: Map<String, Fields>, base: Map<String, Fields>, column: String): Boolean =
      side.any { (key, fields) -> fields[CUSTOM + column] != base[key]?.get(CUSTOM + column) }

    /**
     * A side's fields with the values of the columns that it deleted, but that the merge kept, put back as they
     * were in the base: deleting a column is then not a change of every value in it.
     */
    private fun withKeptColumns(fields: Fields, base: Fields?, side: Side, columns: Set<String>, versionColumns: (Side) -> Set<String>): Fields {
      val deleted = columns - versionColumns(side)
      if (deleted.isEmpty() || base == null) return fields
      val result = LinkedHashMap(fields)
      deleted.forEach { name -> base[CUSTOM + name]?.let { result[CUSTOM + name] = it } }
      return result
    }

    private fun columnIds(merged: Map<String, Fields>, yours: Map<String, ColumnItem>, theirs: Map<String, ColumnItem>,
                          defaultPrefix: String): List<ColumnItem> {
      val used = HashSet<String>()
      val result = mutableListOf<ColumnItem>()
      merged.keys.filter { it in yours }.forEach { name -> yours.getValue(name).id.let { used.add(it); result.add(ColumnItem(name, it, merged.getValue(name))) } }
      val prefix = (yours.values + theirs.values).firstOrNull()?.id?.trimEnd { it.isDigit() }?.ifEmpty { null } ?: defaultPrefix
      var next = 0
      merged.keys.filter { it !in yours }.forEach { name ->
        val theirId = theirs[name]?.id
        val id = if (theirId != null && theirId !in used) theirId else {
          while ("$prefix$next" in used || (yours.values + theirs.values).any { it.id == "$prefix$next" }) next++
          "$prefix$next"
        }
        used.add(id)
        result.add(ColumnItem(name, id, merged.getValue(name)))
      }
      return result
    }

    // -----------------------------------------------------------------------------------------------------------
    // Tasks

    private inner class TaskMerge(columns: Map<String, Fields>) {
      /** The tasks that the merge keeps. */
      val kept = LinkedHashSet<String>()
      val parent = HashMap<String, String?>()
      /** The side whose change gave a task its parent; null when neither side moved it. */
      private val parentFrom = HashMap<String, Side?>()
      /** The side whose values a task takes when only one side has it. */
      private val onlyIn = HashMap<String, Side>()
      val links: LinkedHashMap<LinkKey, Fields>
      val children = HashMap<String?, MutableList<String>>()
      val order = mutableListOf<String>()
      val fields = LinkedHashMap<String, Fields>()
      private val columnNames = columns.keys
      private val calculated = calculatedColumns(columns)

      init {
        val touchedYours = touched(Side.YOURS)
        val touchedTheirs = touched(Side.THEIRS)
        val dropped = HashSet<String>()
        deletions(Side.THEIRS, touchedYours, dropped)
        deletions(Side.YOURS, touchedTheirs, dropped)
        for (key in y.tasks.keys + t.tasks.keys) {
          if (key in dropped || key in kept) continue
          val inYours = key in y.tasks
          val inTheirs = key in t.tasks
          val inBase = key in b.tasks
          when {
            inYours && inTheirs -> kept.add(key)
            inYours && !inBase -> { kept.add(key); onlyIn[key] = Side.YOURS }
            inTheirs && !inBase -> {
              kept.add(key); onlyIn[key] = Side.THEIRS
              incoming.add(IncomingChange(taskLabel(key), null, null, "added"))
            }
          }
        }
        mergeParents()
        links = mergeLinks()
        fixLoops()
        orderChildren()
        mergeTaskFields()
      }

      /**
       * The tasks that [side] changed: their fields, their links, their assignments, or the tasks under them.
       * Values that the app recalculated, such as the dates of a summary, don't count.
       */
      private fun touched(side: Side): Set<String> {
        val v = version(side)
        val sideCalculated = calculatedColumns(v.taskColumns.mapValues { it.value.fields })
        val strongSuccessors = v.links.filter { it.value["hardness"] == "Strong" }.keys.map { it.succ }.toSet()
        val result = HashSet<String>()
        v.tasks.values.forEach { task ->
          val base = b.tasks[task.key]
          if (base == null) {
            result.add(task.key)
          } else {
            val derived = HashSet(sideCalculated)
            if (!v.children[task.key].isNullOrEmpty()) derived.addAll(SUMMARY_FIELDS)
            if (task.key in strongSuccessors) derived.add("start")
            if (!workUnitChanged(base.fields, task.fields)) derived.addAll(WORK_UNIT)
            if ((base.fields.keys + task.fields.keys).any { it !in derived && base.fields[it] != task.fields[it] }) result.add(task.key)
          }
          // A task added or moved under another changes that one too.
          if (base == null || base.fields[PARENT] != task.fields[PARENT]) task.fields[PARENT]?.let { result.add(it) }
        }
        (v.links.keys + b.links.keys).forEach { key ->
          if (v.links[key] != b.links[key]) { result.add(key.pred); result.add(key.succ) }
        }
        (v.assignments.keys + b.assignments.keys).forEach { key ->
          if (v.assignments[key] != b.assignments[key]) result.add(key.task)
        }
        return result
      }

      /**
       * Tasks that [deleter] deleted and the other side still has. A deleted task goes with everything under it,
       * so each deleted branch is one clash, if the other side changed anything in it: keeping it keeps the
       * whole branch as the other side has it, with its changes.
       */
      private fun deletions(deleter: Side, touchedByKeeper: Set<String>, dropped: MutableSet<String>) {
        val keeper = version(deleter.other)
        val gone = b.tasks.keys.filter { it in keeper.tasks && it !in version(deleter).tasks }.toSet()
        val roots = gone.filter { keeper.parentOf(it) !in gone }
        for (root in roots) {
          val branch = mutableListOf<String>()
          fun collect(key: String) {
            if (key in gone || key !in b.tasks) {
              branch.add(key)
              keeper.children[key]?.forEach { collect(it) }
            }
          }
          collect(root)
          val changed = branch.any { it in touchedByKeeper || it !in b.tasks }
          val keep = changed && decideDeletion("task:$root", taskLabel(root), deleter) == deleter.other
          if (keep) {
            branch.forEach { kept.add(it); onlyIn[it] = deleter.other }
          } else {
            dropped.addAll(branch)
            if (deleter == Side.THEIRS) incoming.add(IncomingChange(taskLabel(root), null, null, "deleted"))
          }
        }
      }

      private fun mergeParents() {
        for (key in kept) {
          val side = onlyIn[key]
          if (side != null) {
            parent[key] = version(side).parentOf(key)
            parentFrom[key] = if (key in b.tasks && b.parentOf(key) == parent[key]) null else side
          } else {
            val bp = b.parentOf(key)
            val yp = y.parentOf(key)
            val tp = t.parentOf(key)
            val value = mergeValue(bp, yp, tp) {
              decide(Conflict("task:$key:$PARENT", Conflict.Kind.MOVED, taskLabel(key), fieldLabel(PARENT),
                display(PARENT, yp), display(PARENT, tp)))
            }
            parent[key] = value
            parentFrom[key] = when {
              key in b.tasks && value == bp -> null
              value == tp && tp != yp -> Side.THEIRS
              value == yp && yp != tp -> Side.YOURS
              else -> null
            }
          }
        }
        // A task whose parent went is put under the nearest ancestor that stayed.
        for (key in kept) {
          var p = parent[key]
          val seen = HashSet<String>()
          while (p != null && p !in kept && seen.add(p)) {
            p = y.parentOf(p).takeIf { p in y.tasks } ?: t.parentOf(p).takeIf { p in t.tasks } ?: b.parentOf(p)
          }
          parent[key] = if (p in kept) p else null
        }
      }

      private fun mergeLinks(): LinkedHashMap<LinkKey, Fields> {
        val merged = mergeItems("link", b.links, y.links, t.links,
          label = { "Link from ${taskLabel(it.pred)} to ${taskLabel(it.succ)}" },
          cascade = { side, key -> key.pred !in version(side).tasks || key.succ !in version(side).tasks },
        )
        return LinkedHashMap(merged.filterKeys { it.pred in kept && it.succ in kept && it.pred != it.succ })
      }

      /** Side whose change made a link what it is, or null for a link as in the base. */
      private fun linkFrom(key: LinkKey): Side? {
        val value = links[key]
        return when {
          value == b.links[key] -> null
          value == t.links[key] && t.links[key] != y.links[key] -> Side.THEIRS
          value == y.links[key] -> Side.YOURS
          else -> Side.THEIRS
        }
      }

      /**
       * Each side's version is sound, but both together can make a loop: a task inside its own subtask, a loop of
       * links, or a link between a task and a task inside it. Each such loop is a clash; the side not chosen
       * loses the changes that made the loop.
       */
      private fun fixLoops() {
        var rounds = 0
        while (rounds++ < kept.size + links.size + 2) {
          val loop = findTreeLoop() ?: findLinkLoop() ?: return
          val bySide = loop.groupBy { it.side }
          val yours = bySide[Side.YOURS].orEmpty()
          val theirs = bySide[Side.THEIRS].orEmpty()
          if (yours.isEmpty() || theirs.isEmpty()) {
            problems.add("The project has a loop that no merge made: ${loop.joinToString { it.text }}")
            val fixable = loop.filter { it.side != null }
            if (fixable.isEmpty()) return
            fixable.forEach { it.drop(Side.THEIRS) }
            continue
          }
          val id = "loop:" + loop.map { it.id }.sorted().joinToString(",")
          val chosen = decide(Conflict(id, Conflict.Kind.LOOP, loop.joinToString(", ") { it.item }, null,
            yours.joinToString("; ") { it.text }, theirs.joinToString("; ") { it.text }))
          (if (chosen == Side.YOURS) theirs else yours).forEach { it.drop(chosen) }
        }
      }

      /** A change that is part of a loop; [drop] undoes it in favour of [keep]'s side. */
      private inner class LoopPart(val id: String, val item: String, val text: String, val side: Side?, val undo: (Side) -> Unit) {
        fun drop(keep: Side) = undo(keep)
      }

      private fun moveBack(key: String, keep: Side) {
        val v = version(keep)
        parent[key] = (if (key in v.tasks) v.parentOf(key) else b.parentOf(key)).takeIf { it in kept }
        parentFrom[key] = if (parent[key] == b.parentOf(key)) null else keep
      }

      private fun treePart(key: String) = LoopPart("tree:$key", taskLabel(key),
        "${taskLabel(key)} moved under ${display(PARENT, parent[key])}", parentFrom[key]) { keep -> moveBack(key, keep) }

      private fun linkPart(key: LinkKey) = LoopPart("link:${key.pred}>${key.succ}", taskLabel(key.pred),
        "link from ${taskLabel(key.pred)} to ${taskLabel(key.succ)}", linkFrom(key)) { keep ->
        // The link as the kept side has it, or no link if that side doesn't have it.
        val kept = version(keep).links[key]
        if (kept == null) links.remove(key) else links[key] = kept
      }

      private fun findTreeLoop(): List<LoopPart>? {
        for (start in kept) {
          val path = LinkedHashSet<String>()
          var node: String? = start
          while (node != null && path.add(node)) node = parent[node]
          if (node != null) {
            val cycle = path.dropWhile { it != node }
            return cycle.map { treePart(it) }
          }
        }
        return null
      }

      private fun ancestors(key: String): List<String> {
        val result = mutableListOf<String>()
        var p = parent[key]
        val seen = HashSet<String>()
        while (p != null && seen.add(p)) { result.add(p); p = parent[p] }
        return result
      }

      /**
       * A loop as GanttProject sees it: a link counts from the end or start of one task to the end or start of
       * another, a task's start comes before its end, a summary's start before its subtasks' starts, and
       * subtasks' ends before the summary's end. A link between a task and a task inside it is not allowed.
       */
      private fun findLinkLoop(): List<LoopPart>? {
        for (key in links.keys) {
          val predAncestors = ancestors(key.pred)
          val succAncestors = ancestors(key.succ)
          if (key.succ in predAncestors || key.pred in succAncestors) {
            val (inner, outer) = if (key.succ in predAncestors) key.pred to key.succ else key.succ to key.pred
            val path = listOf(inner) + ancestors(inner).takeWhile { it != outer }
            return listOf(linkPart(key)) + path.map { treePart(it) }
          }
        }
        // Graph nodes: "s:<key>" and "e:<key>"; each edge remembers the change it comes from.
        val edges = HashMap<String, MutableList<Pair<String, LoopPart?>>>()
        fun edge(from: String, to: String, part: LoopPart?) = edges.getOrPut(from) { mutableListOf() }.add(to to part)
        for (key in kept) {
          edge("s:$key", "e:$key", null)
          parent[key]?.let { p ->
            val part = if (parentFrom[key] != null) treePart(key) else null
            edge("s:$p", "s:$key", part)
            edge("e:$key", "e:$p", part)
          }
        }
        for ((key, value) in links) {
          val part = if (linkFrom(key) != null) linkPart(key) else null
          when (value["type"]) {
            "1" -> edge("s:${key.pred}", "s:${key.succ}", part)
            "3" -> edge("e:${key.pred}", "e:${key.succ}", part)
            "4" -> edge("s:${key.pred}", "e:${key.succ}", part)
            else -> edge("e:${key.pred}", "s:${key.succ}", part)
          }
        }
        // Depth-first search for a cycle; parts[i] is the change behind the edge into nodes[i].
        val state = HashMap<String, Int>()
        val nodes = mutableListOf<String>()
        val parts = mutableListOf<LoopPart?>()
        fun visit(node: String): List<LoopPart?>? {
          state[node] = 1
          nodes.add(node)
          for ((next, part) in edges[node].orEmpty()) {
            when (state[next]) {
              1 -> return parts.subList(nodes.indexOf(next) + 1, parts.size) + part
              null -> {
                parts.add(part)
                visit(next)?.let { return it }
                parts.removeAt(parts.size - 1)
              }
            }
          }
          nodes.removeAt(nodes.size - 1)
          state[node] = 2
          return null
        }
        for (node in edges.keys.sorted()) {
          if (state[node] == null) {
            nodes.clear()
            parts.clear()
            parts.add(null)
            visit(node)?.let { found -> return found.filterNotNull().distinctBy { it.id } }
          }
        }
        return null
      }

      /**
       * Orders the children of each task. A task keeps the position that its side gave it: where theirs has it,
       * unless you moved or added it; then after the task that comes before it in yours. Moving one task to
       * different positions on both sides is a clash.
       */
      private fun orderChildren() {
        val byParent = kept.groupBy { parent[it] }
        val positionFrom = HashMap<String, Side>()
        for ((p, keys) in byParent) {
          val movedYours = moved(p, Side.YOURS)
          val movedTheirs = moved(p, Side.THEIRS)
          for (key in keys) {
            positionFrom[key] = when {
              onlyIn[key] != null -> onlyIn.getValue(key)
              parentFrom[key] != null -> parentFrom.getValue(key)!!
              key in movedYours && key in movedTheirs -> decide(Conflict("task:$key:position", Conflict.Kind.MOVED,
                taskLabel(key), "Position", "moved", "moved"))
              key in movedYours -> Side.YOURS
              else -> Side.THEIRS
            }
          }
        }
        for ((p, keys) in byParent) {
          val set = keys.toSet()
          val sequence = t.children[p].orEmpty().filter { it in set && positionFrom[it] == Side.THEIRS }.toMutableList()
          var front = 0
          for (key in y.children[p].orEmpty()) {
            if (key !in set) continue
            val at = sequence.indexOf(key)
            if (positionFrom[key] == Side.THEIRS && at >= 0) continue
            if (at >= 0) sequence.removeAt(at)
            val yoursOrder = y.children[p].orEmpty()
            val before = yoursOrder.subList(0, yoursOrder.indexOf(key)).lastOrNull { it in sequence }
            if (before == null) sequence.add(front++, key) else sequence.add(sequence.indexOf(before) + 1, key)
          }
          keys.filter { it !in sequence }.forEach { sequence.add(it) }
          children[p] = sequence
        }
        fun walk(p: String?) { children[p].orEmpty().forEach { order.add(it); walk(it) } }
        walk(null)
      }

      /**
       * The tasks under [p] that [side] moved to another position among their siblings: those not in the longest
       * common sequence of the siblings that the base and that side both have under [p].
       */
      private fun moved(p: String?, side: Side): Set<String> {
        val v = version(side)
        val baseList = b.children[p].orEmpty().filter { v.parentOf(it) == p && it in v.tasks }
        val sideList = v.children[p].orEmpty().filter { it in b.tasks && b.parentOf(it) == p }
        val common = longestCommon(baseList, sideList).toSet()
        return sideList.filter { it !in common }.toSet()
      }

      private fun mergeTaskFields() {
        val summary = kept.filter { !children[it].isNullOrEmpty() }.toSet()
        val strongSuccessors = links.filter { it.value["hardness"] == "Strong" }.keys.map { it.succ }.toSet()
        val usesWork = WORK in columnNames
        for (key in order) {
          val quietly = HashSet<String>(calculated)
          if (key in summary) quietly.addAll(SUMMARY_FIELDS)
          if (key in strongSuccessors) quietly.add("start")
          val side = onlyIn[key]
          val result: MutableMap<String, String> = if (side != null) {
            LinkedHashMap(version(side).tasks.getValue(key).fields)
          } else {
            val base = b.tasks[key]?.fields
            val yours = withKeptColumns(y.tasks.getValue(key).fields, base, Side.YOURS, columnNames) { s -> version(s).taskColumns.keys }
            val theirs = withKeptColumns(t.tasks.getValue(key).fields, base, Side.THEIRS, columnNames) { s -> version(s).taskColumns.keys }
            val unit = if (usesWork && key !in summary && listOfNotNull(base, yours, theirs).any { it[CUSTOM + WORK] != null }) {
              workUnit(key, base, yours, theirs)
            } else null
            val skip = mutableSetOf(PARENT)
            if (unit != null) skip.addAll(WORK_UNIT)
            mergeFields("task:$key", taskLabel(key), base, yours, theirs, quietly, skip).also { merged ->
              unit?.let { source -> WORK_UNIT.forEach { name -> source[name]?.let { merged[name] = it } ?: merged.remove(name) } }
            }
          }
          result.remove(PARENT)
          parent[key]?.let { result[PARENT] = it }
          result.keys.removeAll { it.startsWith(CUSTOM) && it.removePrefix(CUSTOM) !in columnNames }
          fields[key] = result
        }
      }

      /**
       * A part-time task's work, duration and state travel together, from the side that changed them: a side
       * changed them if it changed the work, or changed the duration without updating the state (as the
       * official GanttProject does). A duration that the app recalculated after a change of pace is not a
       * change: it is recalculated again after the merge.
       */
      private fun workUnit(key: String, base: Fields?, yours: Fields, theirs: Fields): Fields {
        val yoursChanged = workUnitChanged(base, yours)
        val theirsChanged = workUnitChanged(base, theirs)
        return when {
          yoursChanged && theirsChanged -> {
            val same = PartTimeRule.sameNumber(yours[CUSTOM + WORK]?.toDoubleOrNull(), theirs[CUSTOM + WORK]?.toDoubleOrNull()) &&
              yours["duration"] == theirs["duration"]
            if (same || decide(Conflict("task:$key:work", Conflict.Kind.FIELD, taskLabel(key), WORK,
                workText(yours), workText(theirs))) == Side.THEIRS) theirs else yours
          }
          yoursChanged -> yours
          else -> {
            if (theirsChanged) incoming.add(IncomingChange(taskLabel(key), WORK, base?.let { workText(it) }, workText(theirs)))
            theirs
          }
        }
      }

      private fun workText(fields: Fields) = "${fields[CUSTOM + WORK] ?: "-"} days of work, duration ${fields["duration"] ?: "-"}"
    }

    // -----------------------------------------------------------------------------------------------------------
    // People, days off, baselines

    private fun mergePeople(columns: Map<String, Fields>): LinkedHashMap<String, Fields> {
      val columnNames = columns.keys
      fun touched(side: Side): Set<String> {
        val v = version(side)
        val result = HashSet<String>()
        (v.assignments.keys + b.assignments.keys).forEach { if (v.assignments[it] != b.assignments[it]) result.add(it.person) }
        (v.daysOff + b.daysOff).forEach { if ((it in v.daysOff) != (it in b.daysOff)) result.add(it.person) }
        return result
      }
      val touchedYours = touched(Side.YOURS)
      val touchedTheirs = touched(Side.THEIRS)
      fun adjusted(side: Side) = version(side).people.mapValues { (key, person) ->
        withKeptColumns(person.fields, b.people[key]?.fields, side, columnNames) { s -> version(s).personColumns.keys }
      }
      val merged = mergeItems("person", b.people.mapValues { it.value.fields }, adjusted(Side.YOURS), adjusted(Side.THEIRS),
        label = { personLabel(it) },
        changedBesides = { side, key -> key in (if (side == Side.YOURS) touchedYours else touchedTheirs) },
      )
      // Their order of people, unless only you reordered them; added people come at the end.
      val theirOrder = t.people.keys.toList()
      val baseOrder = b.people.keys.toList()
      val main = if (theirOrder.filter { it in b.people } == baseOrder.filter { it in t.people }) y.people.keys.toList() else theirOrder
      val ordered = LinkedHashMap<String, Fields>()
      (main + y.people.keys + t.people.keys).forEach { key -> merged[key]?.let { fields ->
        ordered[key] = fields.filterKeys { !it.startsWith(CUSTOM) || it.removePrefix(CUSTOM) in columnNames }
      } }
      return ordered
    }

    private fun mergeDaysOff(): Set<DayOffKey> {
      val result = LinkedHashSet<DayOffKey>()
      for (key in y.daysOff + t.daysOff) {
        val inBase = key in b.daysOff
        val inYours = key in y.daysOff
        val inTheirs = key in t.daysOff
        val keep = when {
          inYours && inTheirs -> true
          !inBase -> true
          // Removed on one side: kept only if that side removed it because it deleted the person.
          inYours -> key.person !in t.people
          else -> key.person !in y.people
        }
        if (keep) result.add(key)
      }
      return result
    }

    private fun baselineFields(tasks: List<BaselineTask>): Fields =
      fields { put("tasks", tasks.joinToString("\n") { "${it.task} ${it.fields}" }) }

    // -----------------------------------------------------------------------------------------------------------
    // Numbers

    private inner class Numbers(val numbers: Map<String, Int>, val renumbered: Map<Int, Int>)

    /**
     * Each item keeps its number from theirs, or from yours if theirs doesn't have it. An item of yours whose
     * number theirs gave to another item gets the next free number.
     */
    private fun numbers(keys: List<String>, theirs: Map<String, Int>, yours: Map<String, Int>): Numbers {
      val result = LinkedHashMap<String, Int>()
      val used = HashSet<Int>()
      keys.forEach { key -> theirs[key]?.let { result[key] = it; used.add(it) } }
      val renumbered = LinkedHashMap<Int, Int>()
      var next = ((theirs.values + yours.values).maxOrNull() ?: -1) + 1
      keys.forEach { key ->
        if (key in result) return@forEach
        val own = yours[key]
        if (own != null && own !in used) {
          result[key] = own; used.add(own)
        } else {
          while (next in used) next++
          result[key] = next; used.add(next)
          if (own != null) renumbered[own] = next
        }
      }
      return Numbers(keys.associateWith { result.getValue(it) }, renumbered)
    }

    // -----------------------------------------------------------------------------------------------------------
    // Texts

    private fun taskLabel(key: String?): String {
      if (key == null) return "the top level"
      val task = y.tasks[key] ?: t.tasks[key] ?: b.tasks[key] ?: return "task $key"
      return "Task ${task.number} ${task.fields["name"] ?: ""}".trim()
    }

    private fun personLabel(key: String): String =
      (y.people[key] ?: t.people[key] ?: b.people[key])?.fields?.get("name") ?: "person $key"

    private fun display(field: String, value: String?): String? = if (field == PARENT) taskLabel(value) else value

    private fun keyText(key: Any?): String = when (key) {
      is LinkKey -> "${key.pred}>${key.succ}"
      is AssignmentKey -> "${key.task}@${key.person}"
      else -> key.toString()
    }
  }

  companion object {
    private const val WORK = PartTimeScheduler.WORK_COLUMN
    private const val STATE = PartTimeScheduler.STATE_COLUMN
    private val WORK_UNIT = setOf(CUSTOM + WORK, "duration", CUSTOM + STATE)
    /** The values of a summary task, which the app calculates from the tasks under it. */
    private val SUMMARY_FIELDS = setOf("start", "duration", "complete", CUSTOM + WORK, CUSTOM + STATE)

    /** The task columns whose values the app calculates with a formula. */
    private fun calculatedColumns(columns: Map<String, Fields>): Set<String> =
      columns.filterValues { "simple-select" in it }.keys.map { CUSTOM + it }.toSet()

    /**
     * Whether a side changed a task's work, duration and state: it changed the work, or changed the duration
     * without updating the state (as the official GanttProject does). A duration that the app recalculated after
     * a change of pace is not a change.
     */
    private fun workUnitChanged(base: Fields?, side: Fields): Boolean {
      if (base == null) return true
      val work = side[CUSTOM + WORK]?.toDoubleOrNull()
      if (!PartTimeRule.sameNumber(work, base[CUSTOM + WORK]?.toDoubleOrNull())) return true
      val duration = side["duration"]
      val stateDuration = PartTimeRule.parseState(side[CUSTOM + STATE])?.first?.toString()
      return duration != base["duration"] && duration != stateDuration
    }

    internal fun fieldLabel(name: String): String = when {
      name.startsWith(CUSTOM) -> name.removePrefix(CUSTOM)
      name.startsWith(RATE) -> "Rate (${name.removePrefix(RATE)})"
      else -> FIELD_LABELS[name] ?: name
    }

    private val FIELD_LABELS = mapOf(
      "name" to "Name", "start" to "Start", "duration" to "Duration", "complete" to "Progress", NOTES to "Notes",
      PARENT to "Place in the task tree", "priority" to "Priority", "color" to "Colour", "webLink" to "Web link",
      "meeting" to "Milestone", "thirdDate" to "Earliest start", "thirdDate-constraint" to "Earliest start",
      "cost-manual-value" to "Cost", "cost-calculated" to "Cost calculated", "shape" to "Pattern",
      "function" to "Role", "contacts" to "E-mail", "phone" to "Phone", "load" to "Load", "responsible" to "Coordinator",
      "type" to "Type", "difference" to "Lag", "hardness" to "Hardness", "title" to "Title",
      "description" to "Description", "company" to "Organization", "calendar" to "Calendar", "weekends" to "Weekends",
      "only-show-weekends" to "Show weekends", "empty-milestones" to "Milestones",
    )
  }
}

/** The longest common subsequence of two lists of distinct items. */
internal fun <T> longestCommon(a: List<T>, b: List<T>): List<T> {
  if (a.isEmpty() || b.isEmpty()) return emptyList()
  val lengths = Array(a.size + 1) { IntArray(b.size + 1) }
  for (i in a.indices.reversed()) for (j in b.indices.reversed()) {
    lengths[i][j] = if (a[i] == b[j]) lengths[i + 1][j + 1] + 1 else maxOf(lengths[i + 1][j], lengths[i][j + 1])
  }
  val result = mutableListOf<T>()
  var i = 0
  var j = 0
  while (i < a.size && j < b.size) {
    when {
      a[i] == b[j] -> { result.add(a[i]); i++; j++ }
      lengths[i + 1][j] >= lengths[i][j + 1] -> i++
      else -> j++
    }
  }
  return result
}
