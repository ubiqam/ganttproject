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
package net.sourceforge.ganttproject.chart;

import biz.ganttproject.core.chart.canvas.Canvas;
import net.sourceforge.ganttproject.task.Task;

import java.awt.Color;
import java.util.List;

/**
 * Highlights the row of each selected task: a light band across the chart with a darker accent at its left edge.
 * It is painted on a canvas of its own, under the grid and the task bars, because clicks are matched against the shapes of the
 * task canvas only: a band there would be found instead of the bar it covers.
 */
class SelectedRowRendererImpl extends ChartRendererBase {
  static final Color ROW_COLOR = new Color(191, 219, 254);
  static final Color ACCENT_COLOR = new Color(37, 99, 235);
  private static final int ACCENT_WIDTH = 4;

  private final ChartModelImpl myModel;

  SelectedRowRendererImpl(ChartModelImpl model) {
    super(model);
    myModel = model;
  }

  @Override
  public void render() {
    Canvas canvas = getPrimitiveContainer();
    canvas.setOffset(0, getConfig().getHeaderHeight() - myModel.getVerticalOffset());
    int rowHeight = getConfig().getRowHeight();
    List<Task> rows = myModel.getVisibleTasks();
    for (int row = 0; row < rows.size(); row++) {
      if (myModel.isSelected(rows.get(row).getTaskID())) {
        canvas.createRectangle(0, row * rowHeight, getWidth(), rowHeight).setBackgroundColor(ROW_COLOR);
        canvas.createRectangle(0, row * rowHeight, ACCENT_WIDTH, rowHeight).setBackgroundColor(ACCENT_COLOR);
      }
    }
  }
}
