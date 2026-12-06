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
package biz.ganttproject.app

import net.sourceforge.ganttproject.chart.Chart
import net.sourceforge.ganttproject.chart.TimelineChart
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy
import java.util.Date
import javax.swing.SwingUtilities

/** The chart of a tab opened starts on the date of the chart left (Gantt and Resources Chart tabs). */
class AlignStartDateTest {
  private class FakeChart(var startDate: Date)

  /** A chart that only knows its start date. */
  private inline fun <reified T : Chart> chart(fake: FakeChart): T =
    Proxy.newProxyInstance(javaClass.classLoader, arrayOf(T::class.java)) { _, method, args ->
      when (method.name) {
        "getStartDate" -> fake.startDate
        "setStartDate" -> { fake.startDate = args[0] as Date; null }
        else -> throw UnsupportedOperationException(method.name)
      }
    } as T

  private fun waitForSwing() = SwingUtilities.invokeAndWait {}

  @Test
  fun `the chart shown starts where the chart left starts`() {
    val gantt = FakeChart(Date(1_796_515_200_000)) // moved to today in the Gantt tab
    val resources = FakeChart(Date(1_792_886_400_000)) // where both started when the project was opened
    alignStartDate(chart<TimelineChart>(gantt), chart<TimelineChart>(resources))
    waitForSwing()
    assertEquals(gantt.startDate, resources.startDate)
  }

  @Test
  fun `a chart without a timeline is left alone`() {
    val gantt = FakeChart(Date(1_796_515_200_000))
    val other = FakeChart(Date(1_792_886_400_000))
    alignStartDate(chart<TimelineChart>(gantt), chart<Chart>(other))
    alignStartDate(chart<Chart>(other), chart<TimelineChart>(gantt))
    waitForSwing()
    assertEquals(Date(1_792_886_400_000), other.startDate)
    assertEquals(Date(1_796_515_200_000), gantt.startDate)
  }
}
