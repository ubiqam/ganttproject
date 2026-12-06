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
import javax.swing.SwingUtilities

/**
 * Makes the chart [to] start on the date that the chart [from] starts on. "Past" and "Future" scroll all the charts,
 * but dragging a chart, or jumping to the project start, today, the project end or the selection, moves only the
 * chart in view, so the other tab showed other dates until the project was opened again.
 */
internal fun alignStartDate(from: Chart, to: Chart) {
  if (from !is TimelineChart || to !is TimelineChart || from === to) return
  SwingUtilities.invokeLater {
    val date = from.startDate ?: return@invokeLater
    if (date != to.startDate) to.startDate = date
  }
}
