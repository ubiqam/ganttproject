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
package net.sourceforge.ganttproject.resource

import biz.ganttproject.core.calendar.GanttDaysOff
import biz.ganttproject.core.time.CalendarFactory
import biz.ganttproject.impex.msproject2.initLocale
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** A person has no load of a task on their days off (GanttProject Ubiqam edition). */
class LoadDistributionDaysOffTest {
  @BeforeEach
  fun setUp() = initLocale()

  private fun day(d: Int) = CalendarFactory.createGanttCalendar(2026, 0, d)
  private fun off(from: Int, until: Int) = GanttDaysOff(day(from), day(until))
  private fun parts(start: Int, end: Int, vararg daysOff: GanttDaysOff) =
    LoadDistribution.withoutDaysOff(day(start).time, day(end).time, daysOff.toList()).map {
      CalendarFactory.createGanttCalendar(it[0]).toLocalDate().dayOfMonth to CalendarFactory.createGanttCalendar(it[1]).toLocalDate().dayOfMonth
    }

  @Test
  fun `days off cut the task load`() {
    assertEquals(listOf(5 to 15), parts(5, 15))
    assertEquals(listOf(5 to 7, 9 to 15), parts(5, 15, off(7, 9)))
    assertEquals(listOf(9 to 15), parts(5, 15, off(1, 9)))
    assertEquals(listOf(5 to 12), parts(5, 15, off(12, 20)))
    assertEquals(emptyList<Pair<Int, Int>>(), parts(5, 15, off(1, 20)))
    assertEquals(listOf(5 to 15), parts(5, 15, off(1, 5), off(15, 20)))
    assertEquals(listOf(5 to 6, 8 to 10, 12 to 15), parts(5, 15, off(6, 8), off(10, 12)))
  }
}
