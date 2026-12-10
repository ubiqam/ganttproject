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
package net.sourceforge.ganttproject.gui.taskproperties

import biz.ganttproject.core.model.task.ConstraintType
import net.sourceforge.ganttproject.task.Task
import net.sourceforge.ganttproject.task.dependency.TaskDependency
import java.util.Date

/** A link to a predecessor of a task, as it will be once the task dialog's OK is pressed. */
data class PendingLink(
  val predecessor: Task,
  val type: ConstraintType,
  val lag: Int,
  val hardness: TaskDependency.Hardness
)

/** Why the scheduler puts a task on a start other than the one typed. */
sealed class StartReason {
  /** A link of the task, or of its summary task ([isInherited]), to [predecessor]. */
  data class Link(val predecessor: Task, val hardness: TaskDependency.Hardness, val isInherited: Boolean) : StartReason()
  /** The earliest start of the task. */
  data class EarliestStart(val date: Date) : StartReason()
}

data class ScheduledStart(val start: Date, val reason: StartReason?)

/**
 * The start which the dependency scheduler will give a task without subtasks once the task dialog's OK is pressed,
 * the user having typed [typedStart]. It follows SchedulerImpl.schedule:
 * - a rubber link only pushes the task later, to the date it allows;
 * - a strong link puts the task exactly on the date it gives, earlier or later;
 * - the links of the summary tasks apply to their subtasks too;
 * - the earliest start pushes the task later, and if the task has no links, it pins the task to that date.
 *
 * GanttProject Ubiqam edition: the task dialog shows the conflict next to the start date instead of letting the
 * scheduler move the task to another date silently.
 */
fun scheduledStart(task: Task, typedStart: Date, duration: Int, links: List<PendingLink>, earliestStart: Date?): ScheduledStart {
  val manager = task.manager
  val calendar = manager.calendar
  val length = manager.createLength(duration.toLong())
  val typedEnd = calendar.shiftDate(typedStart, length)
  fun shifted(date: Date, lag: Int): Date = if (lag == 0) date else calendar.shiftDate(date, manager.createLength(lag.toLong()))

  class Edge(val acceptable: Date, val isWeak: Boolean, val reason: StartReason)

  val edges = mutableListOf<Edge>()
  links.forEach { link ->
    val reason = StartReason.Link(link.predecessor, link.hardness, false)
    val isRubber = link.hardness == TaskDependency.Hardness.RUBBER
    when (link.type) {
      ConstraintType.finishstart, ConstraintType.startstart -> {
        val base = if (link.type == ConstraintType.finishstart) link.predecessor.end.time else link.predecessor.start.time
        val acceptable = shifted(base, link.lag)
        val isActive = if (isRubber) acceptable.after(typedStart) else acceptable != typedStart
        edges.add(Edge(acceptable, !isActive && isRubber, reason))
      }
      ConstraintType.finishfinish, ConstraintType.startfinish -> {
        val base = if (link.type == ConstraintType.finishfinish) link.predecessor.end.time else link.predecessor.start.time
        val acceptableEnd = calendar.shiftDate(base, manager.createLength(link.lag.toLong()))
        val isActive = if (isRubber) typedEnd.before(acceptableEnd) else typedEnd != acceptableEnd
        val acceptable = if (isActive) calendar.shiftDate(acceptableEnd, length.reverse()) else typedStart
        edges.add(Edge(acceptable, !isActive && isRubber, reason))
      }
    }
  }
  // The links of the summary tasks, as they are now.
  var supertask = manager.taskHierarchy.getContainer(task)
  while (supertask != null && supertask != manager.rootTask) {
    supertask.dependenciesAsDependant.toArray().forEach { dep ->
      val collision = dep.constraint.collision
      val isWeak = !collision.isActive && dep.hardness == TaskDependency.Hardness.RUBBER
      edges.add(Edge(collision.acceptableStart.time, isWeak, StartReason.Link(dep.dependee, dep.hardness, true)))
    }
    supertask = manager.taskHierarchy.getContainer(supertask)
  }

  var lower: Edge? = null
  val strong = edges.filter { !it.isWeak }
  if (strong.isNotEmpty()) {
    lower = edges.maxByOrNull { it.acceptable }
  } else if (edges.isNotEmpty()) {
    lower = edges.maxByOrNull { it.acceptable }?.takeIf { it.acceptable.after(typedStart) }
  }
  var start = lower?.acceptable ?: typedStart
  var reason: StartReason? = lower?.reason
  if (earliestStart != null) {
    if (edges.isEmpty() || earliestStart.after(start)) {
      start = earliestStart
      reason = StartReason.EarliestStart(earliestStart)
    }
  }
  return ScheduledStart(start, reason)
}

/** True if [a] and [b] are the same start for the calendar of [task]: a start on a day off is the next working day. */
fun isSameStart(task: Task, a: Date, b: Date): Boolean {
  val calendar = task.manager.calendar
  return calendar.findClosestWorkingTime(a) == calendar.findClosestWorkingTime(b)
}
