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

import biz.ganttproject.core.calendar.WeekendCalendarImpl
import biz.ganttproject.core.model.task.ConstraintType
import biz.ganttproject.core.time.CalendarFactory
import biz.ganttproject.impex.msproject2.initLocale
import net.sourceforge.ganttproject.TestSetupHelper
import net.sourceforge.ganttproject.task.Task
import net.sourceforge.ganttproject.task.TaskManager
import net.sourceforge.ganttproject.task.dependency.TaskDependency
import net.sourceforge.ganttproject.task.dependency.TaskDependencyConstraint
import net.sourceforge.ganttproject.task.dependency.constraint.FinishFinishConstraintImpl
import net.sourceforge.ganttproject.task.dependency.constraint.FinishStartConstraintImpl
import net.sourceforge.ganttproject.task.dependency.constraint.StartFinishConstraintImpl
import net.sourceforge.ganttproject.task.dependency.constraint.StartStartConstraintImpl
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.Date

/**
 * The start check of the task dialog must predict exactly the start which the dependency scheduler gives the task.
 * Each case: the prediction is made for the typed start before the link exists (as in the dialog), then the link is
 * created, the scheduler runs, and the start it gave is compared with the prediction.
 */
class StartCheckTest {
  private lateinit var taskManager: TaskManager

  @BeforeEach
  fun setUp() {
    initLocale()
    taskManager = TestSetupHelper.newTaskManagerBuilder().withCalendar(WeekendCalendarImpl()).build()
  }

  // January 2026: Monday 5th to Friday 9th, Monday 12th...
  private fun day(d: Int) = CalendarFactory.createGanttCalendar(2026, 0, d)

  private fun task(name: String, start: Int, duration: Int): Task =
    taskManager.newTaskBuilder().withName(name).withStartDate(day(start).time)
      .withDuration(taskManager.createLength(duration.toLong())).build()

  private fun constraint(type: ConstraintType): TaskDependencyConstraint = when (type) {
    ConstraintType.finishstart -> FinishStartConstraintImpl()
    ConstraintType.startstart -> StartStartConstraintImpl()
    ConstraintType.finishfinish -> FinishFinishConstraintImpl()
    ConstraintType.startfinish -> StartFinishConstraintImpl()
  }

  private fun checkPrediction(type: ConstraintType, hardness: TaskDependency.Hardness, typedStart: Int, lag: Int): ScheduledStart {
    setUp()
    val predecessor = task("Design", 5, 3)   // Mon 5th to Wed 7th
    val task = task("Build", typedStart, 2)
    val predicted = scheduledStart(task, task.start.time, task.duration.length,
      listOf(PendingLink(predecessor, type, lag, hardness)), null)
    // As the task dialog does it: the link is added with its lag already set.
    taskManager.dependencyCollection.createMutator().also { mutator ->
      mutator.createDependency(task, predecessor, constraint(type), hardness).also {
        if (lag != 0) it.difference = lag
      }
      mutator.commit()
    }
    taskManager.algorithmCollection.scheduler.run()
    assertTrue(isSameStart(task, predicted.start, task.start.time),
      "$type $hardness typed=${day(typedStart)} lag=$lag: predicted ${predicted.start}, scheduled ${task.start}")
    return predicted
  }

  @Test
  fun `the prediction is what the scheduler does, for every type, hardness, typed start and lag`() {
    var cases = 0
    for (type in ConstraintType.values()) {
      for (hardness in TaskDependency.Hardness.values()) {
        for (typedStart in listOf(2, 5, 6, 8, 9, 12, 14, 19, 21)) {
          for (lag in listOf(0, 2, -1)) {
            checkPrediction(type, hardness, typedStart, lag)
            cases++
          }
        }
      }
    }
    assertEquals(4 * 2 * 9 * 3, cases)
  }

  @Test
  fun `a rubber link pushes an early start, and says why`() {
    val result = checkPrediction(ConstraintType.finishstart, TaskDependency.Hardness.RUBBER, 6, 0)
    val reason = result.reason as StartReason.Link
    assertEquals("Design", reason.predecessor.name)
  }

  @Test
  fun `a strong link pulls a late start back`() {
    val result = checkPrediction(ConstraintType.finishstart, TaskDependency.Hardness.STRONG, 19, 0)
    assertTrue(result.start.before(day(19).time))
  }

  @Test
  fun `a rubber link leaves a late start alone`() {
    val result = checkPrediction(ConstraintType.finishstart, TaskDependency.Hardness.RUBBER, 19, 0)
    assertEquals(day(19).time, result.start)
  }

  @Test
  fun `the earliest start pushes a task without links, and pins it`() {
    for ((typed, earliest) in listOf(6 to 12, 19 to 12)) {
      setUp()
      val task = task("Build", typed, 2)
      val predicted = scheduledStart(task, task.start.time, 2, emptyList(), day(earliest).time)
      task.createMutator().also { it.setThird(day(earliest), 1); it.commit() }
      taskManager.algorithmCollection.scheduler.run()
      assertTrue(isSameStart(task, predicted.start, task.start.time), "typed=$typed earliest=$earliest: ${task.start}")
      assertTrue(predicted.reason is StartReason.EarliestStart)
    }
  }

  @Test
  fun `the link of a summary task applies to its subtasks`() {
    val predecessor = task("Design", 5, 3)
    val summary = task("Phase", 12, 2)
    val child = task("Build", 12, 2)
    taskManager.taskHierarchy.move(child, summary)
    taskManager.dependencyCollection.createDependency(summary, predecessor, FinishStartConstraintImpl(),
      TaskDependency.Hardness.RUBBER)
    taskManager.algorithmCollection.scheduler.run()
    // The child is typed before the end of Design.
    val typed: Date = day(6).time
    val predicted = scheduledStart(child, typed, 2, emptyList(), null)
    val reason = predicted.reason as StartReason.Link
    assertTrue(reason.isInherited)
    child.createMutator().also { it.setStart(day(6)); it.commit() }
    taskManager.algorithmCollection.scheduler.run()
    assertTrue(isSameStart(child, predicted.start, child.start.time), "predicted ${predicted.start}, scheduled ${child.start}")
  }
}
