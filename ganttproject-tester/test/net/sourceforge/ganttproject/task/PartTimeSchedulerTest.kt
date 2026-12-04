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
package net.sourceforge.ganttproject.task

import biz.ganttproject.app.Barrier
import biz.ganttproject.app.BarrierEntrance
import biz.ganttproject.app.OnBarrierReached
import biz.ganttproject.core.time.CalendarFactory
import biz.ganttproject.customproperty.CustomPropertyClass
import biz.ganttproject.customproperty.CustomPropertyDefinition
import biz.ganttproject.impex.msproject2.initLocale
import java.lang.reflect.Proxy
import net.sourceforge.ganttproject.IGanttProject
import net.sourceforge.ganttproject.TestSetupHelper
import net.sourceforge.ganttproject.resource.HumanResource
import net.sourceforge.ganttproject.resource.HumanResourceManager
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class PartTimeRuleTest {
  private fun apply(duration: Int, work: Double?, state: String?, rate: Double, complete: Boolean = false) =
    PartTimeRule.apply(duration, work, state, rate, complete)

  @Test
  fun `a task seen for the first time keeps its duration`() {
    assertEquals(PartTimeRule.Result(5, 5.0, "5@100"), apply(5, null, null, 100.0))
    // a shared task: two full-timers, 3 days -> 6 days of work
    assertEquals(PartTimeRule.Result(3, 6.0, "3@200"), apply(3, null, null, 200.0))
    assertEquals(PartTimeRule.Result(14, 10.5, "14@75"), apply(14, null, null, 75.0))
  }

  @Test
  fun `work typed before there is a state is used`() {
    assertEquals(PartTimeRule.Result(3, 3.0, "3@100"), apply(5, 3.0, null, 100.0))
  }

  @Test
  fun `half pace doubles the duration`() {
    assertEquals(PartTimeRule.Result(10, 5.0, "10@50"), apply(5, 5.0, "5@100", 50.0))
  }

  @Test
  fun `two full-timers halve the duration`() {
    assertEquals(PartTimeRule.Result(5, 10.0, "5@200"), apply(10, 10.0, "10@100", 200.0))
  }

  @Test
  fun `the pooled exercise`() {
    // 10 days of work; Alice 50% available at 50% load, Bob 100% available at 50% load -> pace 75%
    val rate = PartTimeRule.rate(listOf(50.0 to 50.0, 100.0 to 50.0))
    assertEquals(75.0, rate)
    assertEquals(PartTimeRule.Result(14, 10.0, "14@75"), apply(10, 10.0, "10@100", rate))
  }

  @Test
  fun `partial days are rounded up`() {
    assertEquals(17, apply(5, 5.0, "5@100", 30.0).duration)
    assertEquals(2, apply(3, 3.0, "3@100", 200.0).duration)
    assertEquals(1, apply(1, 1.0, "1@100", 200.0).duration)
  }

  @Test
  fun `consistent values are left alone`() {
    assertEquals(PartTimeRule.Result(10, 5.0, "10@50"), apply(10, 5.0, "10@50", 50.0))
    assertEquals(PartTimeRule.Result(3, 0.99, "3@33"), apply(3, 0.99, "3@33", 33.0))
  }

  @Test
  fun `a changed duration becomes the new work`() {
    // e.g. the bar was dragged from 10 to 8 days while the pace is 50%
    assertEquals(PartTimeRule.Result(8, 4.0, "8@50"), apply(8, 5.0, "10@50", 50.0))
    // two full-timers, dragged from 5 to 7 days
    assertEquals(PartTimeRule.Result(7, 14.0, "7@200"), apply(7, 10.0, "5@200", 200.0))
  }

  @Test
  fun `a changed duration and pace`() {
    // duration edited elsewhere while the pace was 100, then the pace became 50
    assertEquals(PartTimeRule.Result(16, 8.0, "16@50"), apply(8, 5.0, "5@100", 50.0))
  }

  @Test
  fun `finished tasks keep their duration`() {
    assertEquals(PartTimeRule.Result(5, 2.5, "5@50"), apply(5, 5.0, "5@100", 50.0, complete = true))
  }

  @Test
  fun `availability and load must be at least 10 and at most 100`() {
    assertTrue(PartTimeRule.isValidPercent(10.0))
    assertFalse(PartTimeRule.isValidPercent(9.9))
    assertTrue(PartTimeRule.isValidPercent(10.5))
    assertTrue(PartTimeRule.isValidPercent(11.0))
    assertTrue(PartTimeRule.isValidPercent(100.0))
    assertFalse(PartTimeRule.isValidPercent(100.5))
    assertFalse(PartTimeRule.isValidPercent(0.0))
    assertFalse(PartTimeRule.isValidPercent(null))
    assertEquals(10.0, PartTimeRule.validPercent(10.0))
    assertEquals(100.0, PartTimeRule.validPercent(9.0))
    assertEquals(100.0, PartTimeRule.validPercent(-5.0))
    assertEquals(100.0, PartTimeRule.validPercent(150.0))
    assertEquals(12.5, PartTimeRule.validPercent(12.5))
  }

  @Test
  fun `pace adds up the people`() {
    assertEquals(100.0, PartTimeRule.rate(emptyList()))
    assertEquals(200.0, PartTimeRule.rate(listOf(100.0 to 100.0, 100.0 to 100.0)))
    // invalid or missing values count as 100
    assertEquals(50.0, PartTimeRule.rate(listOf(50.0 to null)))
    assertEquals(50.0, PartTimeRule.rate(listOf(5.0 to 50.0)))
    assertEquals(50.0, PartTimeRule.rate(listOf(50.0 to 0.0)))
  }

  @Test
  fun `states are compared as numbers`() {
    assertTrue(PartTimeRule.sameState("14@75", "14@75.00000000000001"))
    assertFalse(PartTimeRule.sameState("14@75", "13@75"))
    assertFalse(PartTimeRule.sameState("14@75", null))
    assertTrue(PartTimeRule.sameNumber(6.0, 6.000000000000001))
  }
}

class PartTimeSchedulerTest {
  private lateinit var taskManager: TaskManager
  private lateinit var resourceManager: HumanResourceManager
  private lateinit var scheduler: PartTimeScheduler
  private var nextResourceId = 1

  @BeforeEach
  fun setUp() {
    initLocale()
    val builder = TestSetupHelper.newTaskManagerBuilder()
    taskManager = builder.build()
    resourceManager = builder.resourceManager
    scheduler = PartTimeScheduler(taskManager, resourceManager, { it() }, { })
    scheduler.activate()
  }

  private fun task(duration: Int, name: String = "task"): Task {
    val task = taskManager.createTask()
    task.move(taskManager.rootTask)
    task.name = name
    task.createMutator().also {
      it.setStart(CalendarFactory.createGanttCalendar(2026, 0, 5))
      it.setDuration(taskManager.createLength(duration.toLong()))
      it.commit()
    }
    return task
  }

  private fun person(availability: Int, resourceManager: HumanResourceManager = this.resourceManager): HumanResource {
    val id = nextResourceId++
    val result = resourceManager.newResourceBuilder().withName("person $id").withID(id).build()
    if (availability != 100) scheduler.setAvailability(result, availability)
    return result
  }

  private fun Task.assign(person: HumanResource, load: Int = 100): ResourceAssignment =
    assignmentCollection.addAssignment(person).also { it.load = load.toFloat() }

  private val Task.days get() = duration.length

  @Test
  fun `a new task keeps its duration and gets work`() {
    val t = task(5)
    assertEquals(5, t.days)
    assertEquals(5.0, scheduler.work(t))
    assertEquals("5@100", scheduler.state(t))
  }

  @Test
  fun `assigning a half-time person doubles the duration`() {
    val t = task(5)
    t.assign(person(50))
    assertEquals(10, t.days)
    assertEquals(5.0, scheduler.work(t))
  }

  @Test
  fun `a second full-timer halves the duration`() {
    val t = task(10)
    t.assign(person(100))
    t.assign(person(100))
    assertEquals(5, t.days)
    assertEquals(10.0, scheduler.work(t))
  }

  @Test
  fun `the pooled exercise`() {
    val t = task(10)
    t.assign(person(50), load = 50)
    t.assign(person(100), load = 50)
    assertEquals(14, t.days)
    assertEquals(10.0, scheduler.work(t))
    assertEquals("14@75", scheduler.state(t))
  }

  @Test
  fun `changing a load recalculates the duration`() {
    val t = task(4)
    val a = t.assign(person(100))
    assertEquals(4, t.days)
    a.load = 50f
    assertEquals(8, t.days)
  }

  @Test
  fun `changing availability stretches and shrinks the tasks`() {
    val p = person(100)
    val t1 = task(4)
    val t2 = task(3)
    t1.assign(p)
    t2.assign(p)
    scheduler.setAvailability(p, 25)
    assertEquals(16, t1.days)
    assertEquals(12, t2.days)
    scheduler.setAvailability(p, 100)
    assertEquals(4, t1.days)
    assertEquals(3, t2.days)
  }

  @Test
  fun `removing a person changes the pace`() {
    val p = person(100)
    val q = person(100)
    val t = task(10)
    t.assign(p)
    t.assign(q)
    assertEquals(5, t.days)
    t.assignmentCollection.getAssignment(q).delete()
    assertEquals(10, t.days)
    t.assignmentCollection.getAssignment(p).delete()
    assertEquals(10, t.days)  // nobody assigned counts as one full-timer
  }

  @Test
  fun `editing work recalculates the duration`() {
    val t = task(5)
    t.assign(person(50))
    t.customValues.setValue(scheduler.workDef()!!, 3.0)
    assertEquals(6, t.days)
  }

  @Test
  fun `dragging the bar keeps the new duration and updates the work`() {
    val t = task(10)
    t.assign(person(100))
    t.assign(person(100))
    assertEquals(5, t.days)
    t.createMutator().also {
      it.setDuration(taskManager.createLength(7L))
      it.commit()
    }
    assertEquals(7, t.days)
    assertEquals(14.0, scheduler.work(t))
    assertEquals("7@200", scheduler.state(t))
  }

  @Test
  fun `finished tasks keep their duration`() {
    val p = person(100)
    val t = task(5)
    t.assign(p)
    t.createMutator().also {
      it.setCompletionPercentage(100)
      it.commit()
    }
    scheduler.setAvailability(p, 50)
    assertEquals(5, t.days)
  }

  @Test
  fun `dependent tasks move when a task is stretched`() {
    val a = task(5, "a")
    val b = task(3, "b")
    taskManager.dependencyCollection.createDependency(b, a)
    assertEquals(a.end, b.start)
    a.assign(person(50))
    assertEquals(10, a.days)
    assertEquals(a.end, b.start)
    assertEquals(3, b.days)
  }

  @Test
  fun `summary tasks follow their subtasks and milestones are left alone`() {
    val parent = task(1, "parent")
    val child = task(4, "child")
    child.move(parent)
    val milestone = task(1, "milestone")
    milestone.createMutator().also {
      it.setMilestone(true)
      it.commit()
    }
    val p = person(50)
    child.assign(p)
    milestone.assign(p)
    assertEquals(8, child.days)
    assertEquals(child.end, parent.end)
    assertEquals(milestone.start, milestone.end)
  }

  @Test
  fun `activating keeps the durations of shared tasks`() {
    val builder = TestSetupHelper.newTaskManagerBuilder()
    val tm = builder.build()
    val rm = builder.resourceManager
    val plain = PartTimeScheduler(tm, rm, { it() }, { })
    val t = tm.createTask()
    t.move(tm.rootTask)
    t.createMutator().also {
      it.setDuration(tm.createLength(3L))
      it.commit()
    }
    t.assignmentCollection.addAssignment(rm.newResourceBuilder().withName("x").withID(1).build()).load = 100f
    t.assignmentCollection.addAssignment(rm.newResourceBuilder().withName("y").withID(2).build()).load = 100f
    plain.activate()
    assertEquals(3, t.duration.length)
    assertEquals(6.0, plain.work(t))
    assertEquals("3@200", plain.state(t))
  }

  @Test
  fun `projects without the columns are left alone`() {
    val builder = TestSetupHelper.newTaskManagerBuilder()
    val tm = builder.build()
    val plain = PartTimeScheduler(tm, builder.resourceManager, { it() }, { })
    assertFalse(plain.isActive)
    val t = tm.createTask()
    t.move(tm.rootTask)
    t.createMutator().also {
      it.setDuration(tm.createLength(5L))
      it.commit()
    }
    t.assignmentCollection.addAssignment(builder.resourceManager.newResourceBuilder().withName("x").withID(1).build())
    t.assignmentCollection.addAssignment(builder.resourceManager.newResourceBuilder().withName("y").withID(2).build())
    assertEquals(5, t.duration.length)
    assertNull(plain.workDef())
  }

  private fun newProject(): Triple<TaskManager, HumanResourceManager, PartTimeScheduler> {
    val builder = TestSetupHelper.newTaskManagerBuilder()
    val tm = builder.build()
    return Triple(tm, builder.resourceManager, PartTimeScheduler(tm, builder.resourceManager, { it() }, { }))
  }

  private fun TaskManager.plainTask(days: Long): Task = createTask().also { t ->
    t.move(rootTask)
    t.createMutator().also {
      it.setDuration(createLength(days))
      it.commit()
    }
  }

  @Test
  fun `a file with the old full-time columns is upgraded and keeps its durations`() {
    val (tm, rm, s) = newProject()
    rm.customPropertyManager.createDefinition(CustomPropertyClass.INTEGER, PartTimeScheduler.AVAILABILITY_COLUMN, "100")
    val oldWork = tm.customPropertyManager.createDefinition(CustomPropertyClass.DOUBLE, PartTimeScheduler.LEGACY_WORK_COLUMN, null)
    val oldState = tm.customPropertyManager.createDefinition(CustomPropertyClass.TEXT, PartTimeScheduler.LEGACY_STATE_COLUMN, null)
    val t = tm.plainTask(4)
    t.customValues.setValue(oldWork, 4.0)
    t.customValues.setValue(oldState, "4@100")
    t.assignmentCollection.addAssignment(rm.newResourceBuilder().withName("x").withID(1).build()).load = 100f
    t.assignmentCollection.addAssignment(rm.newResourceBuilder().withName("y").withID(2).build()).load = 100f
    assertFalse(s.isActive)
    assertEquals(4, t.duration.length)  // not active yet: nothing happens

    s.upgrade()
    assertTrue(s.isActive)
    assertEquals(PartTimeScheduler.WORK_COLUMN, oldWork.name)  // renamed in place
    assertEquals(PartTimeScheduler.STATE_COLUMN, oldState.name)
    assertEquals(PartTimeScheduler.FLAG_VALUE, s.flagDef()!!.defaultValueAsString)
    assertEquals(4, t.duration.length)
    assertEquals(8.0, s.work(t))
    assertEquals("4@200", s.state(t))

    s.upgrade()  // doing it again changes nothing
    assertEquals(4, t.duration.length)
    assertEquals(8.0, s.work(t))
  }

  @Test
  fun `a stock file with a part-time person is upgraded and keeps its durations`() {
    val (tm, rm, s) = newProject()
    val availability = rm.customPropertyManager.createDefinition(CustomPropertyClass.INTEGER, PartTimeScheduler.AVAILABILITY_COLUMN, "100")
    val p = rm.newResourceBuilder().withName("x").withID(1).build()
    p.setValue(availability, 50)
    val t = tm.plainTask(10)
    t.assignmentCollection.addAssignment(p).load = 100f
    s.upgrade()
    assertEquals(10, t.duration.length)
    assertEquals(5.0, s.work(t))
    // from now on the rule applies
    s.setAvailability(p, 100)
    assertEquals(5, t.duration.length)
  }

  /** Opens the project as the application does, and returns how often the scheduler said it changed it. */
  private fun open(s: PartTimeScheduler): Int {
    var changed = 0
    s.ui = object : PartTimeScheduler.Ui {
      override fun showColumns(taskColumns: List<CustomPropertyDefinition>, resourceColumns: List<CustomPropertyDefinition>) {}
      override fun projectChangedOnOpen() {
        changed++
      }
    }
    val entrance = object : BarrierEntrance {
      override fun register(activity: String): OnBarrierReached = {}
    }
    // The scheduler doesn't look at the project it gets, so a stand-in will do.
    val project = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(IGanttProject::class.java)) { _, _, _ -> null }
    val barrier = Barrier<IGanttProject> { code -> code(project as IGanttProject) }
    s.createProjectEventListener().projectOpened(entrance, barrier)
    assertEquals(0, changed)  // nothing is done until the opening is complete
    s.completeOpen()
    return changed
  }

  @Test
  fun `opening says whether the project was changed`() {
    val (tm, rm, s) = newProject()
    val t = tm.plainTask(4)
    t.assignmentCollection.addAssignment(rm.newResourceBuilder().withName("x").withID(1).build()).load = 100f
    assertEquals(1, open(s))  // a stock project is upgraded
    assertEquals(4, t.duration.length)
    assertEquals(4.0, s.work(t))

    assertEquals(0, open(s))  // a flagged project that is up to date is left alone

    s.createProjectEventListener().projectClosed()
    t.createMutator().also {  // as if edited in stock GanttProject
      it.setDuration(tm.createLength(6L))
      it.commit()
    }
    assertEquals(1, open(s))  // brought up to date
    assertEquals(6, t.duration.length)
    assertEquals(6.0, s.work(t))
  }

  @Test
  fun `typed availability is checked`() {
    val def = scheduler.availabilityDef()
    assertTrue(PartTimeScheduler.isAllowedResourceValue(def, "50"))
    assertTrue(PartTimeScheduler.isAllowedResourceValue(def, ""))
    assertTrue(PartTimeScheduler.isAllowedResourceValue(def, "10"))
    assertFalse(PartTimeScheduler.isAllowedResourceValue(def, "9"))
    assertFalse(PartTimeScheduler.isAllowedResourceValue(def, "101"))
    assertFalse(PartTimeScheduler.isAllowedResourceValue(def, "abc"))
  }
}
