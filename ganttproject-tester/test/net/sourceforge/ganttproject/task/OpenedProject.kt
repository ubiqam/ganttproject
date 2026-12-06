/*
Copyright 2026 Ubiqam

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
package net.sourceforge.ganttproject.task

import biz.ganttproject.app.TwoPhaseBarrierImpl
import biz.ganttproject.customproperty.CustomPropertyDefinition
import kotlinx.coroutines.CoroutineScope
import net.sourceforge.ganttproject.GPLogger
import net.sourceforge.ganttproject.GanttProjectImpl
import net.sourceforge.ganttproject.IGanttProject
import net.sourceforge.ganttproject.ProjectOpenActivityCompleted
import net.sourceforge.ganttproject.ProjectOpenStateMachine
import net.sourceforge.ganttproject.export.ConsoleUIFacade
import net.sourceforge.ganttproject.gui.UIFacade
import net.sourceforge.ganttproject.importer.BufferProject
import net.sourceforge.ganttproject.storage.LazyProjectDatabaseProxy
import net.sourceforge.ganttproject.storage.SQL_PROJECT_DATABASE_OPTIONS
import net.sourceforge.ganttproject.storage.SqlProjectDatabaseImpl
import org.h2.jdbcx.JdbcDataSource
import org.junit.jupiter.api.Assertions.assertEquals
import java.io.File
import java.lang.reflect.Proxy
import java.util.UUID
import kotlin.coroutines.EmptyCoroutineContext

/** A project file opened by the same code as in the application, see [openProject]. */
internal class OpenedProject(val project: BufferProject, val scheduler: PartTimeScheduler?, val changedOnOpen: Boolean) {
  val tasks: Map<String, Task> get() = project.taskManager.tasks.associateBy { it.name }
  fun dates(): Map<String, String> = tasks.mapValues { (_, t) -> "${t.start} ${t.end} ${t.duration.length}" }
}

/**
 * Reads [file] and, unless [withPartTime] is false, opens it the way the application does, with its project
 * database. Fails if an error is shown to the user, or if the database doesn't hold the tasks' work and state.
 */
internal fun openProject(file: File, withPartTime: Boolean = true): OpenedProject {
  if (!withPartTime) {
    val project = BufferProject(GanttProjectImpl(), ConsoleUIFacade(null))
    project.documentManager.getDocument(file.absolutePath).read()
    project.taskManager.algorithmCollection.scheduler.run()  // as in ProjectOpenStrategy
    return OpenedProject(project, null, false)
  }
  // Set up as in GanttProjectBase. Each database has its own name, so the projects of a test are independent.
  lateinit var taskManager: TaskManagerImpl
  val database = LazyProjectDatabaseProxy({
    SqlProjectDatabaseImpl(JdbcDataSource().apply { setURL("jdbc:h2:mem:${UUID.randomUUID()}$SQL_PROJECT_DATABASE_OPTIONS") })
  }, { taskManager }, {})
  val base = GanttProjectImpl()
  taskManager = TaskManager.Access.newInstance(null, base.taskManager.config, database::createTaskUpdateBuilder) as TaskManagerImpl
  val project = BufferProject(taskManager, database, base.roleManager, base.activeCalendar, ConsoleUIFacade(null))
  taskManager.addTaskListener(database.createTaskEventListener())
  val scheduler = PartTimeScheduler(taskManager, project.humanResourceManager, { it() }, { })
  taskManager.customPropertyManager.addListener(database.createTaskCustomPropertyListener())
  // The project listeners of GanttProjectBase, in its order.
  val projectListeners = listOf(database.createProjectEventListener(), scheduler.createProjectEventListener())
  var changed = false
  scheduler.ui = object : PartTimeScheduler.Ui {
    override fun showColumns(taskColumns: List<CustomPropertyDefinition>, resourceColumns: List<CustomPropertyDefinition>) {}
    override fun projectChangedOnOpen() {
      changed = true
    }
  }

  val errors = mutableListOf<Any?>()
  GPLogger.setUIFacade(Proxy.newProxyInstance(OpenedProject::class.java.classLoader, arrayOf(UIFacade::class.java)) { _, method, args ->
    if (method.name == "showErrorDialog") errors.add(args?.firstOrNull())
    null
  } as UIFacade)
  try {
    // The steps of the application: the open project is closed, the file is read and the project is opened.
    projectListeners.forEach { it.projectClosed() }
    val document = project.documentManager.getDocument(file.absolutePath)
    document.read()
    TwoPhaseBarrierImpl<IGanttProject>("Project opened").let { opened ->  // as in GanttProjectImpl.fireProjectOpened
      projectListeners.forEach { it.projectOpened(opened, opened) }
      opened.activate(project)
    }
    // The file was read as is; then the scheduler moves the tasks to fit their links (ProjectOpenStrategy.Step2).
    taskManager.algorithmCollection.scheduler.run()
    // When the tables show the project, its database is filled (LazyProjectDatabaseProxy calls this method of
    // its listener, which is internal to the application's module).
    val databaseListener = database.createProjectEventListener()
    databaseListener.javaClass.getMethod("whenTablesInitialized", IGanttProject::class.java).invoke(databaseListener, project)
    // Then the opening is complete.
    val openSteps = ProjectOpenStateMachine(project, CoroutineScope(EmptyCoroutineContext))
    scheduler.createProjectOpenActivityBuilder()(openSteps)
    openSteps.stateCompleted.resolve(ProjectOpenActivityCompleted(project, document))
  } finally {
    GPLogger.setUIFacade(null)
  }
  assertEquals(emptyList<Any?>(), errors, "errors shown when opening ${file.name}")
  assertStoredInDatabase(project, database, scheduler)
  return OpenedProject(project, scheduler, changed)
}

/** The project database holds the same work and state as the tasks. */
private fun assertStoredInDatabase(project: IGanttProject, database: LazyProjectDatabaseProxy, scheduler: PartTimeScheduler) {
  val columns = listOfNotNull(scheduler.workDef(), scheduler.stateDef())
  project.taskManager.tasks.forEach { task ->
    val where = columns.joinToString(" AND ", prefix = "num = ${task.taskID} AND ") { def ->
      when (val value = task.customValues.getValue(def)) {
        null -> "${def.id} IS NULL"
        is Number -> "ABS(${def.id} - $value) < 1e-9"
        else -> "${def.id} = '$value'"
      }
    }
    assertEquals(listOf(task), database.findTasks(where, project.taskManager::getTask), task.name)
  }
}

/** Writes [opened] to [file] with the same code as the application, and returns [file]. */
internal fun saveProject(opened: OpenedProject, file: File): File =
  file.also {
    it.createNewFile()  // the document writer reads the existing file first, as when saving in the application
    opened.project.documentManager.getDocument(it.absolutePath).write()
  }
