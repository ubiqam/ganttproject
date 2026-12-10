/*
Copyright 2025 Dmitry Barashev,  BarD Software s.r.o
Modified by Ubiqam in 2026 (GanttProject Ubiqam edition): a test for a duration changed twice in a row.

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
package net.sourceforge.ganttproject.gui.taskproperties

import biz.ganttproject.core.option.ObservableBoolean
import biz.ganttproject.core.option.ObservableDate
import com.google.common.util.concurrent.MoreExecutors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.asCoroutineDispatcher
import net.sourceforge.ganttproject.TestSetupHelper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.util.concurrent.Executor
import org.w3c.util.DateParser
import java.time.format.DateTimeFormatter

class TaskDatesControllerTest {
  @Test
  fun `basic dates controller test`() {
    val coroutineScope = CoroutineScope(MoreExecutors.directExecutor().asCoroutineDispatcher())
    val task = TestSetupHelper.newTaskManagerBuilder().build().newTaskBuilder().withName("task1").build()
    val milestoneOption = ObservableBoolean("foo", false)
    TaskDatesController(task, milestoneOption, coroutineScope).let {
      it.startDateOption.set(LocalDate.parse("2025-09-22"), "picker")
      assertEquals("2025-09-22", it.startDateOption.toIsoDate())
      assertEquals("2025-09-22", it.displayEndDateOption.toIsoDate())
      assertEquals("2025-09-23", it.endDateOption.toIsoDate())
    }

  }

  // GanttProject Ubiqam edition: the duration changed twice before the dispatcher caught up (Work typed as "2",
  // then "20") moved the start back by the difference.
  @Test
  fun `a duration changed twice in a row keeps the start`() {
    val queue = ArrayDeque<Runnable>()
    val coroutineScope = CoroutineScope(Executor { queue.addLast(it) }.asCoroutineDispatcher())
    val taskManager = TestSetupHelper.newTaskManagerBuilder().build()
    val task = taskManager.newTaskBuilder().withName("task1")
      .withStartDate(DateParser.toJavaDate(LocalDate.parse("2025-09-22"))).withDuration(taskManager.createLength(10)).build()
    val milestoneOption = ObservableBoolean("foo", false)
    TaskDatesController(task, milestoneOption, coroutineScope).let {
      it.durationOption.set(2, "work")
      it.durationOption.set(20, "work")
      var runs = 0
      while (queue.isNotEmpty() && runs++ < 1000) queue.removeFirst().run()
      assertEquals(0, queue.size, "the dates kept changing each other")
      assertEquals("2025-09-22", it.startDateOption.toIsoDate())
      assertEquals(20, it.durationOption.value)
      assertEquals(DateTimeFormatter.ISO_DATE.format(DateParser.toLocalDate(
        task.manager.calendar.shiftDate(DateParser.toJavaDate(LocalDate.parse("2025-09-22")), task.manager.createLength(20)))),
        it.endDateOption.toIsoDate())
    }
  }
}

private fun ObservableDate.toIsoDate(): String? {
  return this.value?.let(DateTimeFormatter.ISO_DATE::format)
}