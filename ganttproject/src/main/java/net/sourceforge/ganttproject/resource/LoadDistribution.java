/*
 * This code is provided under the terms of GPL version 3.
 * Please see LICENSE file for details
 * (C) Dmitry Barashev, GanttProject team, 2004-2008
 * Modified by Ubiqam in 2026 (GanttProject Ubiqam edition): no load of a task on the days off of the person.
 */
package net.sourceforge.ganttproject.resource;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;

import biz.ganttproject.core.calendar.GanttDaysOff;

import net.sourceforge.ganttproject.task.ResourceAssignment;
import net.sourceforge.ganttproject.task.Task;
import net.sourceforge.ganttproject.task.TaskActivity;

/**
 * Represents load of of one particular resource in the given time range
 */
public class LoadDistribution {
  public static class Load {
    public float load;

    public final Task refTask;

    Load(Date startDate, Date endDate, float load, Task ref) {
      this.load = load;
      this.refTask = ref;
      this.startDate = startDate;
      this.endDate = endDate;
    }

    @Override
    public String toString() {
      return "start=" + this.startDate + " load=" + this.load + " refTask = " + this.refTask;
    }

    public boolean isResourceUnavailable() {
      return load == -1;
    }

    public final Date startDate;
    public final Date endDate;
  }

  private final List<Load> myTasksLoads = new ArrayList<Load>();

  public LoadDistribution(HumanResource resource) {
    ResourceAssignment[] assignments = resource.getAssignments();
    List<GanttDaysOff> daysOff = resource.getDaysOff();
    for (ResourceAssignment assignment : assignments) {
      processAssignment(assignment, daysOff);
    }
    processDaysOff(resource);
  }

  private void processDaysOff(HumanResource resource) {
    // No null check: getDaysOff() hands out a final, never-null view of the resource's days off.
    for (GanttDaysOff dayOff : resource.getDaysOff()) {
      Date dayOffStart = dayOff.getStart().getTime();
      Date dayOffEnd = dayOff.getFinish().getTime();
      myTasksLoads.add(new Load(dayOffStart, dayOffEnd, -1, null));
    }
  }

  private void processAssignment(ResourceAssignment assignment, List<GanttDaysOff> daysOff) {
    Task task = assignment.getTask();
    for (TaskActivity ta : task.getActivities()) {
      if (ta.getIntensity() != 0) {
        // A person doesn't work on a task on their days off: the task takes longer instead.
        for (Date[] part : withoutDaysOff(ta.getStart(), ta.getEnd(), daysOff)) {
          myTasksLoads.add(new Load(part[0], part[1], assignment.getLoad(), task));
        }
      }
    }
  }

  /** The parts of [start, end) which are not in any of [daysOff] (each from its start, inclusive, to its finish, exclusive). */
  static List<Date[]> withoutDaysOff(Date start, Date end, List<GanttDaysOff> daysOff) {
    List<Date[]> parts = new ArrayList<>();
    parts.add(new Date[] {start, end});
    for (GanttDaysOff dayOff : daysOff) {
      Date offStart = dayOff.getStart().getTime();
      Date offEnd = dayOff.getFinish().getTime();
      List<Date[]> remaining = new ArrayList<>();
      for (Date[] part : parts) {
        if (!offEnd.after(part[0]) || !offStart.before(part[1])) {
          remaining.add(part);
          continue;
        }
        if (part[0].before(offStart)) {
          remaining.add(new Date[] {part[0], offStart});
        }
        if (offEnd.before(part[1])) {
          remaining.add(new Date[] {offEnd, part[1]});
        }
      }
      parts = remaining;
    }
    return parts;
  }

  /**
   * @return a list of lists of <code>Load</code> instances. Each list contains
   *         a set of <code>Load</code>
   */
  public List<Load> getTasksLoads() {
    return myTasksLoads;
  }
}
