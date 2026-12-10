/*
Copyright 2025 Dmitry Barashev, BarD Software s.r.o
Modified by Ubiqam in 2026 (GanttProject Ubiqam edition): part-time resources; everything checked on OK; the task
saved before its links.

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

import javafx.collections.FXCollections
import net.sourceforge.ganttproject.gui.UIFacade
import net.sourceforge.ganttproject.resource.HumanResourceManager
import net.sourceforge.ganttproject.roles.RoleManager
import net.sourceforge.ganttproject.storage.ProjectDatabase
import net.sourceforge.ganttproject.task.PartTimeScheduler
import net.sourceforge.ganttproject.task.Task
import net.sourceforge.ganttproject.task.TaskMutator

class TaskPropertiesController(private val task: Task, roleManager: RoleManager, resourceManager: HumanResourceManager,
                               private val projectDatabase: ProjectDatabase, private val uiFacade: UIFacade) {

  private val mainPanel = lazy {
    MainPropertiesPanel(task, uiFacade.getCurrentTaskView()).also {
      it.defaultColor = uiFacade.ganttChart.taskDefaultColorOption
      it.validationErrors.subscribe(::updateErrors)
    }
  }
  val mainPropertiesPanel by mainPanel

  private val linksPanel = lazy {
    TaskDependenciesPanelFx(task).also {
      it.errors.subscribe(::updateErrors)
    }
  }
  val predecessorsPanel by linksPanel

  private val peoplePanel = lazy {
    TaskResourcesPanel(task,  resourceManager, roleManager).also { panel ->
      panel.onAssignmentsChanged = { mainPropertiesPanel.setLoads(panel.pendingLoads) }
      panel.errors.subscribe(::updateErrors)
    }
  }
  val resourcesPanel by peoplePanel

  private val columnsPanel = lazy {
    // Part-time resources (Ubiqam edition): the work is typed on the General tab, and the other columns of the
    // feature are kept up to date by the application.
    val partTime = PartTimeScheduler.of(task.manager)
    val hidden = setOfNotNull(partTime?.workDef(), partTime?.stateDef(), partTime?.flagDef())
    CustomColumnsPanel(task.manager.customPropertyManager, projectDatabase, CustomColumnsPanel.Type.TASK,
      uiFacade.undoManager, task.customValues.copyOf(), uiFacade.taskColumnList) { it in hidden }.also {
      it.errors.subscribe(::updateErrors)
    }
  }
  val customPropertiesPanel by columnsPanel

  /** What is wrong in the dialog, from all the tabs; the first one is shown next to the buttons. */
  val validationErrors = FXCollections.observableArrayList<String>()

  private fun updateErrors() {
    val all = mutableListOf<String>()
    if (mainPanel.isInitialized()) all.addAll(mainPanel.value.validationErrors)
    if (linksPanel.isInitialized()) all.addAll(linksPanel.value.errors)
    if (peoplePanel.isInitialized()) all.addAll(peoplePanel.value.errors)
    if (columnsPanel.isInitialized()) all.addAll(columnsPanel.value.errors)
    if (all != validationErrors) {
      validationErrors.setAll(all)
    }
  }

  /**
   * Checks everything when OK is pressed: the values of each tab, then the start against the links as edited.
   * Returns the index of the tab to show if something is wrong (the dialog stays open), or null.
   */
  fun validate(): Int? {
    val linksOk = predecessorsPanel.validate()
    val peopleOk = resourcesPanel.validate()
    val columnsOk = customPropertiesPanel.validate()
    val mainOk = mainPropertiesPanel.validate(predecessorsPanel.pendingLinks())
    updateErrors()
    return when {
      !mainOk -> 0
      !linksOk -> 1
      !peopleOk -> 2
      !columnsOk -> 3
      else -> null
    }
  }

  /** The changes of the task itself, to be committed before [saveLinksAndAssignments]. */
  fun save(): TaskMutator =
    task.createMutator().also { mutator ->
      mainPropertiesPanel.save(mutator)
      customPropertiesPanel.save {
        mutator.setCustomProperties(mainPropertiesPanel.withPartTimeValues(it))
      }
      resourcesPanel.commit(mutator)
    }

  /**
   * Applies the people and the links, once the task itself is saved: a link added while the task's own changes
   * were not committed yet moved only the start of the task, and the work was lost (Ubiqam edition).
   */
  fun saveLinksAndAssignments() {
    resourcesPanel.commitAssignments()
    predecessorsPanel.commit()
  }

  fun cancel() {
    customPropertiesPanel.cancel()
  }

}
