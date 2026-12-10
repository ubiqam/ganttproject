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
import biz.ganttproject.core.calendar.GPCalendar
import biz.ganttproject.customproperty.CustomColumnsValues
import biz.ganttproject.customproperty.CustomPropertyClass
import biz.ganttproject.customproperty.CustomPropertyDefinition
import biz.ganttproject.customproperty.CustomPropertyHolder
import net.sourceforge.ganttproject.GPLogger
import net.sourceforge.ganttproject.ProjectEventListener
import net.sourceforge.ganttproject.IGanttProject
import net.sourceforge.ganttproject.ProjectOpenStateMachineBuilder
import net.sourceforge.ganttproject.document.Document
import net.sourceforge.ganttproject.resource.HumanResource
import net.sourceforge.ganttproject.resource.HumanResourceManager
import net.sourceforge.ganttproject.resource.ResourceEvent
import net.sourceforge.ganttproject.resource.ResourceView
import net.sourceforge.ganttproject.task.event.TaskHierarchyEvent
import net.sourceforge.ganttproject.task.event.TaskListenerAdapter
import java.util.Calendar
import java.util.Date
import java.util.WeakHashMap
import javax.swing.SwingUtilities
import kotlin.math.abs
import kotlin.math.ceil

/**
 * Part-time resources, pooled ("effort-driven") version: a task holds an amount of work, and its duration is
 * that work divided by the combined pace of the people assigned to it.
 *
 * The work is the one input: the duration is always calculated from it, day by day from the task's start, over
 * the project's working days. A person adds nothing on their days off, as on a holiday: a task whose only person
 * is off gets longer by that day, and a task shared by several people goes on at the pace of the others.
 * Progress makes no difference.
 *
 * Everything is kept in custom columns, so the project file stays readable by stock GanttProject
 * (and by the parttime.py script, which applies exactly the same rule):
 *  - resources: "Availability %" (at least 10, at most 100; empty means 100)
 *  - tasks: "Work (days)" (days of work for one full-time person), a hidden
 *    "Work state (auto)" = "<duration>@<pace>" as last written here, and the format flag: a hidden column
 *    "Work model (auto)" whose default value is "pooled-1".
 *
 * A file without the flag is upgraded when it is opened (see [upgrade]): its current durations are taken as
 * they are and every task's work is derived from them, so nothing moves. Files with the flag were saved by
 * this version; opening them only re-applies the rule, which changes nothing unless the file was edited
 * elsewhere (e.g. in stock GanttProject). See [PartTimeRule] for the rule applied to each task.
 */
class PartTimeScheduler @JvmOverloads constructor(
  private val taskManager: TaskManager,
  private val resourceManager: HumanResourceManager,
  /** Runs recalculation on the thread that owns the task model. Tests pass a direct executor. */
  private val modelThread: (() -> Unit) -> Unit = ::runOnSwingThread,
  /** Runs a recalculation that could not be done right away (a task was in the middle of an edit). */
  private val later: (() -> Unit) -> Unit = ::runOnSwingThreadSoon
) {
  private val queue = LinkedHashSet<Task>()
  private var isApplying = false
  private var isSuspended = false
  /** A project was opened, and its upgrade and recalculation wait until the opening is complete, see [completeOpen]. */
  private var isOpenPending = false
  /**
   * True while a project that was just opened is brought up to date: a duration that differs from the one this
   * program last wrote was changed in another program (e.g. stock GanttProject), and the work is derived from it.
   * At any other time the duration always follows the work.
   */
  private var isReconcilingOpen = false
  /** Counts the changes this scheduler made to tasks and resources. */
  private var changeCount = 0
  private var isLaterScheduled = false
  private var isActivationScheduled = false
  /** The thread of an edit that recalculates on its own thread, see [editNow]. */
  private var editThread: Thread? = null

  /** What the scheduler needs from the user interface; set by the application once its UI exists. */
  interface Ui {
    /** Shows columns that were just created, in the task table and in the resource table. */
    fun showColumns(taskColumns: List<CustomPropertyDefinition>, resourceColumns: List<CustomPropertyDefinition>)

    /** The project that was just opened was upgraded or brought up to date, so it differs from its file. */
    fun projectChangedOnOpen()
  }

  var ui: Ui? = null

  init {
    synchronized(instances) { instances[taskManager] = this }
    taskManager.addTaskListener(createTaskListener())
    resourceManager.addView(createResourceView())
    // Holidays and weekends decide which days are working days, and with them where days off fall.
    try {
      taskManager.calendar?.addListener { enqueue(taskManager.tasks.asList()) }
    } catch (e: Exception) {
      GPLogger.log(e)
    }
  }

  // ------------------------------------------------------------------ queries used by the UI

  /** True if the current project uses part-time resources: it has the format flag and the columns. */
  val isActive: Boolean
    get() = flagDef() != null && availabilityDef() != null && workDef() != null && stateDef() != null

  /** Availability of [resource] in percent, 100 if not set or not valid. */
  fun availability(resource: HumanResource): Double {
    val def = availabilityDef() ?: return 100.0
    val raw = resource.customProperties.firstOrNull { it.definition == def }?.value ?: return 100.0
    return PartTimeRule.validPercent(raw.toString().trim().toDoubleOrNull())
  }

  /**
   * Combined pace of [assignments] in percent of one full-time person: the sum of availability × load / 100.
   * 100 if there are none. Works with the pending assignments of the task dialog too.
   */
  fun rateFor(assignments: Collection<ResourceAssignment>): Double = rateForLoads(loadsOf(assignments))

  /** Like [rateFor], for people and their loads in percent (null: not valid, counted as 100). */
  fun rateForLoads(people: Collection<Pair<HumanResource, Double?>>): Double =
    PartTimeRule.rate(people.map { availability(it.first) to it.second })

  fun rateFor(task: Task): Double = rateFor(assignmentsOf(task))

  /**
   * Duration in working days of a task with [work] days of work which starts on [start], done by the people of
   * [assignments] (the task's own, or those being edited in the task dialog). It is counted day by day over the
   * project's working days: each day adds the pace of the people who are not off that day.
   */
  fun durationFor(start: Date, work: Double, assignments: Collection<ResourceAssignment>): Int =
    durationForLoads(start, work, loadsOf(assignments))

  /** Like [durationFor], for people and their loads in percent: the people being edited in the task dialog. */
  fun durationForLoads(start: Date, work: Double, loads: Collection<Pair<HumanResource, Double?>>): Int {
    val rate = rateForLoads(loads)
    val people = people(loads)
    if (people.all { it.daysOff.isEmpty() }) return PartTimeRule.durationFor(work, rate)
    val days = WorkingDays(start)
    return PartTimeRule.durationFor(work, rate) pace@{ day ->
      val date = days[day] ?: return@pace -1.0
      people.sumOf { if (it.isOff(date)) 0.0 else it.pace }
    }
  }

  fun durationFor(task: Task, work: Double): Int = durationFor(task.start.time, work, assignmentsOf(task))

  /**
   * Days of work which the people of [assignments] do in the first [duration] working days from [start], each day
   * counting the people who are not off: the inverse of [durationFor], for a duration taken as it is (a file
   * opened for the first time, or a duration changed in the official app). Without days off, duration × pace.
   */
  fun workForDays(start: Date, duration: Int, assignments: Collection<ResourceAssignment>): Double {
    val loads = loadsOf(assignments)
    val rate = rateForLoads(loads)
    val people = people(loads)
    if (people.all { it.daysOff.isEmpty() }) return PartTimeRule.workFor(duration, rate)
    val days = WorkingDays(start)
    var work = 0.0
    for (n in 0 until duration) {
      val date = days[n] ?: break
      work += people.sumOf { if (it.isOff(date)) 0.0 else it.pace }
    }
    // A task whose people are off all along: no days off counted, rather than no work at all.
    return if (work > 0) work / 100.0 else PartTimeRule.workFor(duration, rate)
  }

  private fun people(loads: Collection<Pair<HumanResource, Double?>>) = loads.map { (resource, load) ->
    Person(PartTimeRule.validPercent(availability(resource)) * PartTimeRule.validPercent(load) / 100.0,
      resource.daysOff.map { it.start.time to it.finish.time })
  }

  private fun loadsOf(assignments: Collection<ResourceAssignment>) = assignments.map { it.resource to loadOf(it) }

  /** A person's share of a task: their pace in percent, and their days off (start inclusive, end exclusive). */
  private class Person(val pace: Double, val daysOff: List<Pair<Date, Date>>) {
    fun isOff(day: Date) = daysOff.any { (start, end) -> !day.before(start) && day.before(end) }
  }

  /** The project's working days from the one of [start] on, the n-th as [get] (n), or null too far on. */
  private inner class WorkingDays(start: Date) {
    private val calendar = Calendar.getInstance().apply {
      time = start
      set(Calendar.HOUR_OF_DAY, 0)
      set(Calendar.MINUTE, 0)
      set(Calendar.SECOND, 0)
      set(Calendar.MILLISECOND, 0)
    }
    private val days = ArrayList<Date>()

    operator fun get(n: Int): Date? {
      while (days.size <= n) {
        var skipped = 0
        while (!isWorkingDay(calendar.time)) {
          // A calendar without working days: give up rather than loop forever.
          if (++skipped > 3700) return null
          calendar.add(Calendar.DATE, 1)
        }
        days.add(calendar.time)
        calendar.add(Calendar.DATE, 1)
      }
      return days[n]
    }

    private fun isWorkingDay(date: Date): Boolean {
      val calendar = taskManager.calendar ?: return true
      return (calendar.getDayMask(date) and GPCalendar.DayMask.WORKING) != 0
    }
  }

  /**
   * The assignments of [task]. Read from the resources' side: when a resource is assigned, the
   * "assignments changed" event fires before the task's own assignment list is updated.
   */
  private fun assignmentsOf(task: Task): List<ResourceAssignment> =
    resourceManager.resources.flatMap { r -> r.assignments.filter { it.task === task } }

  /** [assignmentsOf] for all tasks at once. */
  private fun assignmentsByTask(): Map<Task, List<ResourceAssignment>> {
    val result = HashMap<Task, MutableList<ResourceAssignment>>()
    resourceManager.resources.forEach { r ->
      r.assignments.forEach { a -> result.getOrPut(a.task) { mutableListOf() }.add(a) }
    }
    return result
  }

  /** True for the tasks whose duration this feature controls. */
  fun isControlled(task: Task): Boolean = isActive && !task.isMilestone && !task.isSupertask

  fun workDef(): CustomPropertyDefinition? = findDef(taskManager.customPropertyManager.definitions, WORK_COLUMN)
  fun stateDef(): CustomPropertyDefinition? = findDef(taskManager.customPropertyManager.definitions, STATE_COLUMN)
  fun availabilityDef(): CustomPropertyDefinition? = findDef(resourceManager.customPropertyManager.definitions, AVAILABILITY_COLUMN)
  fun flagDef(): CustomPropertyDefinition? = findDef(taskManager.customPropertyManager.definitions, FLAG_COLUMN)

  /** Work (days) stored for [task], or null if none yet. */
  fun work(task: Task): Double? {
    val def = workDef() ?: return null
    return toPositiveDouble(task.customValues.getValue(def))
  }

  fun state(task: Task): String? = stateDef()?.let { task.customValues.getValue(it)?.toString() }

  /** Turns the feature on for the current project, see [upgrade]. */
  fun activate() = upgrade()

  /**
   * Brings the project to the pooled format, the same way as convert_to_pooled.py, and sets the format flag:
   *  - the columns of the earlier version ("Full-time days", "Part-time state (auto)") are renamed in place;
   *  - missing columns are created, and every person without an Availability % gets 100;
   *  - the current durations are taken as they are: every task's work is set to duration × pace / 100,
   *    so nothing moves.
   * Doing it again changes nothing.
   */
  fun upgrade() {
    val taskDefs = taskManager.customPropertyManager
    val resourceDefs = resourceManager.customPropertyManager
    if (workDef() == null) findDef(taskDefs.definitions, LEGACY_WORK_COLUMN)?.let { it.name = WORK_COLUMN }
    if (stateDef() == null) findDef(taskDefs.definitions, LEGACY_STATE_COLUMN)?.let { it.name = STATE_COLUMN }
    val newTaskColumns = mutableListOf<CustomPropertyDefinition>()
    val newResourceColumns = mutableListOf<CustomPropertyDefinition>()
    val availability = availabilityDef()
      ?: resourceDefs.createDefinition(CustomPropertyClass.INTEGER, AVAILABILITY_COLUMN, "100").also { newResourceColumns.add(it) }
    if (workDef() == null) newTaskColumns.add(taskDefs.createDefinition(CustomPropertyClass.DOUBLE, WORK_COLUMN, null))
    if (stateDef() == null) taskDefs.createDefinition(CustomPropertyClass.TEXT, STATE_COLUMN, null)
    if (flagDef() == null) taskDefs.createDefinition(CustomPropertyClass.TEXT, FLAG_COLUMN, FLAG_VALUE)

    isApplying = true
    try {
      resourceManager.resources.forEach { r ->
        if (r.customProperties.none { it.definition == availability && it.value?.toString()?.isNotBlank() == true }) {
          r.setValue(availability, convert(availability, 100.0))
          changeCount++
        }
      }
      val assignments = assignmentsByTask()
      taskManager.tasks.forEach { task ->
        try {
          if (isControlled(task)) {
            val people = assignments[task] ?: emptyList()
            val rate = rateFor(people)
            val duration = task.duration.length
            // The durations are kept: the work is what the people do in them, their days off not counted.
            writeValues(task, workForDays(task.start.time, duration, people), PartTimeRule.formatState(duration, rate))
          } else if (work(task) != null || state(task) != null) {
            writeValues(task, null, null)  // summary tasks and milestones don't keep these values
          }
        } catch (e: Exception) {
          GPLogger.log(e)
        }
      }
    } finally {
      isApplying = false
    }
    queue.clear()
    if (newTaskColumns.isNotEmpty() || newResourceColumns.isNotEmpty()) {
      try {
        ui?.showColumns(newTaskColumns, newResourceColumns)
      } catch (e: Exception) {
        GPLogger.log(e)
      }
    }
  }

  /** Stores [work] and [state] on [task] (null removes them), if they differ from what is stored. */
  private fun writeValues(task: Task, work: Double?, state: String?) {
    if (PartTimeRule.sameNumber(work, work(task)) && PartTimeRule.sameState(state, state(task))) return
    val mutator = task.createMutator()
    mutator.setCustomProperties(valuesWith(task.customValues, work, state))
    mutator.commit()
    changeCount++
  }

  /**
   * Sets the availability of [resource] (at least 10, at most 100). The first time this happens in a project
   * the feature is turned on, see [activate]. The tasks of the resource are recalculated by the resulting event.
   */
  fun setAvailability(resource: HumanResource, percent: Int) {
    require(PartTimeRule.isValidPercent(percent.toDouble())) { "Availability must be at least 10 and at most 100, got $percent" }
    if (!isActive) activate()
    val def = availabilityDef() ?: return
    val value: Any = when (def.propertyClass) {
      CustomPropertyClass.INTEGER -> percent
      CustomPropertyClass.DOUBLE -> percent.toDouble()
      else -> percent.toString()
    }
    resource.setValue(def, value)
  }

  /** Recalculates every task now. Used when a project is opened. */
  fun recalculateAll() {
    if (!isActive) return
    queue.addAll(taskManager.tasks)
    flushNow()
  }

  /**
   * Recalculates the tasks whose events arrived while they were being edited. Call this at the end of an edit
   * that is wrapped in an undoable action, so the recalculation is undone together with it.
   */
  fun flushNow() {
    if (isApplying || isSuspended || queue.isEmpty()) return
    if (!isActive) {
      queue.clear()
      return
    }
    isApplying = true
    try {
      // A recalculated task may be moved or stretched, and so may the tasks that depend on it; their events
      // queue them again, and they are recalculated in the next pass, for their new dates. A task that keeps
      // changing (two tasks bound by a finish-finish link, with days off in between) is given up on after a few
      // passes.
      val passes = HashMap<Task, Int>()
      while (true) {
        val ready = queue.filter { !isBeingEdited(it) && (passes[it] ?: 0) < MAX_PASSES }
        if (ready.isEmpty()) break
        queue.removeAll(ready.toSet())
        val assignments = assignmentsByTask()
        ready.forEach { task ->
          passes[task] = (passes[task] ?: 0) + 1
          try {
            recalculate(task, assignments[task] ?: emptyList())
          } catch (e: Exception) {
            GPLogger.log(e)
          }
        }
      }
      queue.removeAll { (passes[it] ?: 0) >= MAX_PASSES }
    } finally {
      isApplying = false
    }
    if (queue.isNotEmpty() && !isLaterScheduled) {
      isLaterScheduled = true
      later {
        isLaterScheduled = false
        flushNow()
      }
    }
  }

  // ------------------------------------------------------------------ the recalculation of one task

  private fun recalculate(task: Task, assignments: List<ResourceAssignment>) {
    if (task.manager != taskManager || taskManager.getTask(task.taskID) !== task) return  // deleted
    if (!isControlled(task)) return

    val oldDuration = task.duration.length
    val oldWork = work(task)
    val oldState = state(task)
    val start = task.start.time
    val result = PartTimeRule.apply(
      duration = oldDuration,
      work = oldWork,
      state = oldState,
      rate = rateFor(assignments),
      acceptDuration = isReconcilingOpen,
      workForDuration = { duration, lastRate, rate ->
        // The work done in the duration, by the people of the task, as they were when it was changed.
        workForDays(start, duration, assignments) * lastRate / rate
      }
    ) { work -> durationFor(start, work, assignments) }
    val durationChanged = result.duration != oldDuration
    // Compared as numbers: a file written by parttime.py may spell the same value differently.
    val valuesChanged = !PartTimeRule.sameNumber(result.work, oldWork) || !PartTimeRule.sameState(result.state, oldState)
    if (!durationChanged && !valuesChanged) return

    val mutator = task.createMutator()
    if (durationChanged) {
      mutator.setDuration(taskManager.createLength(task.duration.timeUnit, result.duration.toFloat()))
    }
    if (valuesChanged) {
      mutator.setCustomProperties(valuesWith(task.customValues, result.work, result.state))
    }
    mutator.commit()
    changeCount++
  }

  /**
   * A copy of [values] with the work and the state replaced (null removes them).
   * The copy doesn't fire events; it is meant to be passed to [TaskMutator.setCustomProperties].
   */
  fun valuesWith(values: CustomPropertyHolder, work: Double?, state: String?): CustomColumnsValues {
    val result = CustomColumnsValues(taskManager.customPropertyManager) {}
    result.importFrom(values)
    workDef()?.let { result.setValue(it, convert(it, work)) }
    stateDef()?.let { result.setValue(it, convert(it, state)) }
    return result
  }

  /** Converts [value] to the type of the column, in case the user created the column with another type. */
  private fun convert(def: CustomPropertyDefinition, value: Any?): Any? = when {
    value == null -> null
    def.propertyClass == CustomPropertyClass.DOUBLE -> value.toString().toDoubleOrNull()
    def.propertyClass == CustomPropertyClass.INTEGER -> value.toString().toDoubleOrNull()?.let { ceil(it - 1e-9).toInt() }
    def.propertyClass == CustomPropertyClass.TEXT -> if (value is Double) PartTimeRule.formatNumber(value) else value.toString()
    else -> null
  }

  // ------------------------------------------------------------------ events

  private fun enqueue(tasks: Iterable<Task>) {
    if (taskManager is TaskManagerImpl && !taskManager.areEventsEnabled()) return  // loading or importing
    val list = tasks.toList()
    // Events from our own changes arrive synchronously on the model thread while isApplying is set: the tasks are
    // recalculated in the next pass of [flushNow]. Events from other threads (the JavaFX task table) are handed
    // over to the model thread, unless they come from an edit that recalculates on its own thread ([editNow]).
    val body = {
      if (!isSuspended && isActive && list.isNotEmpty()) {
        queue.addAll(list)
        flushNow()
      }
    }
    if (editThread === Thread.currentThread()) body() else modelThread(body)
  }

  /**
   * Runs [edit], which changes the project on the current thread (a dialog's OK on the JavaFX thread), with the
   * recalculation done on this thread right after it, so that it is a part of the same undoable edit.
   */
  fun <T> editNow(edit: () -> T): T {
    val outer = editThread
    editThread = Thread.currentThread()
    try {
      val result = edit()
      // Still on this thread: the tasks moved by the recalculation are recalculated in the same go.
      if (outer == null) flushNow()
      return result
    } finally {
      editThread = outer
    }
  }

  /**
   * Turns the feature on in a project that doesn't use it yet: a new project, or the empty one the application
   * starts with, once it gets its first task. Done a moment later, outside of the event that announced the task.
   */
  private fun activateSoon() {
    if (isActive || isActivationScheduled || isSuspended) return
    isActivationScheduled = true
    later {
      isActivationScheduled = false
      if (!isActive && !isSuspended && !isOpenPending) {
        activate()
        recalculateAll()
      }
    }
  }

  private fun enqueue(task: Task?) {
    if (task != null) enqueue(listOf(task))
  }

  private fun createTaskListener() = TaskListenerAdapter().also {
    it.taskScheduleChangedHandler = { e -> enqueue(e.task) }
    it.taskPropertiesChangedHandler = { e -> enqueue(e.task) }
    it.taskProgressChangedHandler = { e -> enqueue(e.task) }
    it.taskAddedHandler = { e ->
      if (!isActive && !(taskManager is TaskManagerImpl && !taskManager.areEventsEnabled())) activateSoon()
      enqueue(e.task)
    }
    it.taskMovedHandler = { e: TaskHierarchyEvent ->
      // A task that lost its last subtask is a plain task again.
      enqueue(listOfNotNull(e.task, e.oldContainer))
    }
    it.taskRemovedHandler = { e -> enqueue(e.oldContainer) }
    it.taskModelResetHandler = { modelThread { queue.clear() } }
    // Dependencies only move tasks, they never change durations.
    it.dependencyAddedHandler = {}
    it.dependencyRemovedHandler = {}
    it.dependencyChangedHandler = {}
  }

  private fun createResourceView() = object : ResourceView {
    override fun resourceStructureChanged() {}
    override fun resourceModelReset() = enqueue(taskManager.tasks.asList())
    override fun resourceAdded(event: ResourceEvent) {}

    // Assignments were removed with the resources, so the tasks can't be found from them any more.
    override fun resourcesRemoved(event: ResourceEvent) = enqueue(taskManager.tasks.asList())

    // Availability may have changed.
    override fun resourceChanged(e: ResourceEvent) = enqueue(e.resource.assignments.map { it.task })

    // Fired for each resource whose assignments or loads changed. A removed assignment is no longer listed on
    // the resource, so we recheck all tasks (cheap: the check is a few comparisons per task).
    override fun resourceAssignmentsChanged(e: ResourceEvent) = enqueue(taskManager.tasks.asList())
  }

  /** Listener for project open/close/undo; registered by the application. */
  fun createProjectEventListener(): ProjectEventListener = object : ProjectEventListener.Stub() {
    override fun projectClosed() {
      isSuspended = true
      isOpenPending = false
      queue.clear()
    }

    override fun projectCreated() {
      isOpenPending = false
      isSuspended = false
      // Every new project uses the work model: its columns are there from the start.
      modelThread {
        try {
          if (!isActive) activate()
        } catch (e: Exception) {
          GPLogger.log(e)
        }
      }
    }

    override fun projectOpened(barrierRegistry: BarrierEntrance, barrier: Barrier<IGanttProject>) {
      // Nothing is changed yet: the application rebuilds its project database after this event, and a task
      // changed before that fails to be stored there. The work is done by [completeOpen].
      isSuspended = true
      isOpenPending = true
    }

    override fun projectRestoring(completion: Barrier<Document>) {
      // Undo/redo restores a snapshot that was saved consistent; don't touch it while it loads.
      isSuspended = true
      completion.await {
        isSuspended = false
        queue.clear()
        // A snapshot taken right after an edit on another thread may miss recalculations done after it; they
        // are made again, so that the restored project follows the rule. A consistent snapshot doesn't change.
        modelThread { recalculateAll() }
      }
    }
  }

  /**
   * Upgrades and recalculates the project that was just opened. The application calls it when the opening is
   * complete (see [createProjectOpenActivityBuilder]), so that the task tables and the project database are ready.
   */
  fun completeOpen() {
    if (!isOpenPending) return
    isOpenPending = false
    isSuspended = false
    val changesBefore = changeCount
    // A file without the format flag (stock GanttProject, or the earlier Full-time days version) is upgraded:
    // its durations are kept and the work is derived from them.
    val isUpgrade = flagDef() == null
    if (isUpgrade) upgrade()
    // Brings a flagged file up to date if it was edited elsewhere (stock GanttProject, parttime.py).
    isReconcilingOpen = true
    try {
      recalculateAll()
    } finally {
      isReconcilingOpen = false
    }
    if (isUpgrade || changeCount != changesBefore) {
      try {
        ui?.projectChangedOnOpen()
      } catch (e: Exception) {
        GPLogger.log(e)
      }
    }
  }

  /** Lets the application run [completeOpen] when it has finished opening a project. */
  fun createProjectOpenActivityBuilder(): ProjectOpenStateMachineBuilder = { sm ->
    sm.stateCompleted.await { modelThread { completeOpen() } }
    // The opening failed: nothing is changed, the scheduler works again for the edits to come.
    sm.stateFailed.await {
      modelThread {
        if (isOpenPending) {
          isOpenPending = false
          isSuspended = false
        }
      }
    }
  }

  private fun isBeingEdited(task: Task) = task is TaskImpl && task.myMutator != null

  companion object {
    const val AVAILABILITY_COLUMN = "Availability %"
    const val WORK_COLUMN = "Work (days)"
    const val STATE_COLUMN = "Work state (auto)"
    /** Format flag: a hidden column; a file that has it was saved in the pooled format. */
    const val FLAG_COLUMN = "Work model (auto)"
    const val FLAG_VALUE = "pooled-1"
    /** Columns of the earlier "Full-time days" version, renamed by [upgrade]. */
    const val LEGACY_WORK_COLUMN = "Full-time days"
    const val LEGACY_STATE_COLUMN = "Part-time state (auto)"
    /** How often one task is recalculated in one go, at most, see [flushNow]. */
    private const val MAX_PASSES = 8

    private val instances = WeakHashMap<TaskManager, PartTimeScheduler>()

    /** The scheduler attached to [taskManager], if any. */
    @JvmStatic
    fun of(taskManager: TaskManager): PartTimeScheduler? = synchronized(instances) { instances[taskManager] }

    /** Load of [assignment] in percent, as typed (a float such as 33.3 is read as 33.3, not 33.299999). */
    @JvmStatic
    fun loadOf(assignment: ResourceAssignment): Double? = assignment.load.toString().toDoubleOrNull()

    /**
     * False if [value] typed into the column [def] of a resource is not an allowed availability.
     * Other columns, and an empty value (meaning 100), are always allowed.
     */
    @JvmStatic
    fun isAllowedResourceValue(def: CustomPropertyDefinition?, value: Any?): Boolean {
      if (def?.name != AVAILABILITY_COLUMN) return true
      val text = value?.toString()?.trim() ?: return true
      return text.isEmpty() || PartTimeRule.isValidPercent(text.toDoubleOrNull())
    }

    private fun findDef(defs: List<CustomPropertyDefinition>, name: String) = defs.firstOrNull { it.name == name }

    private fun toPositiveDouble(value: Any?): Double? =
      value?.toString()?.trim()?.toDoubleOrNull()?.takeIf { it > 0 && it.isFinite() }
  }
}

/**
 * The rule, kept free of GanttProject types so it is easy to test:
 *
 *   pace     = sum over the task's people of availability × load / 100   (100 if nobody is assigned)
 *   if the task has no work yet:                    work = duration × lastPace / 100
 *   else if a project was just opened and the duration differs from the state's one:
 *                                                   work = duration × lastPace / 100
 *       (the duration was changed in another program, e.g. stock GanttProject)
 *   duration = the number of working days from the task's start until the work is done, each day adding the
 *              pace of the people who are not off that day; without days off: max(1, ceil(work × 100 / pace))
 *
 * At any other time a duration that differs from the work's is put back: the work is the only input.
 * lastPace comes from the state ("<duration>@<pace>"); without a state it is the current pace, so a task seen
 * for the first time keeps its duration. Availability and load must be at least 10 and at most 100; any other
 * value counts as 100.
 */
object PartTimeRule {
  data class Result(val duration: Int, val work: Double, val state: String)

  private val STATE = Regex("""(\d+)@([\d.]+)""")

  /** Allowed availability and load: at least 10%, at most 100%. */
  @JvmStatic
  fun isValidPercent(value: Double?): Boolean = value != null && !value.isNaN() && value >= 10.0 && value <= 100.0

  @JvmStatic
  fun validPercent(value: Double?): Double = if (isValidPercent(value)) value!! else 100.0

  /** Pace in percent of one full-time person, from (availability, load) pairs. */
  @JvmStatic
  fun rate(people: List<Pair<Double?, Double?>>): Double =
    if (people.isEmpty()) 100.0 else people.sumOf { (availability, load) -> validPercent(availability) * validPercent(load) / 100.0 }

  private fun validRate(value: Double?): Double? = value?.takeIf { it > 0 && it.isFinite() }

  @JvmStatic
  fun durationFor(work: Double, rate: Double): Int =
    maxOf(1, ceil(work * 100.0 / (validRate(rate) ?: 100.0) - 1e-9).toInt())

  /** Longest duration counted day by day; a task whose people are off for longer falls back to [durationFor]. */
  const val MAX_DAYS = 20000

  /**
   * Duration in days of [work] when day n (0 = the task's first day) goes at [paceOnDay] (n) percent of one
   * full-timer; 0 on a day when everybody is off, negative when there are no more days. With the same pace
   * every day, this is exactly [durationFor] (work, pace).
   */
  fun durationFor(work: Double, rate: Double, paceOnDay: (Int) -> Double): Int {
    var remaining = work * 100.0
    for (day in 0 until MAX_DAYS) {
      val pace = paceOnDay(day)
      if (pace < 0) break
      if (pace > 0) {
        if (remaining / pace <= 1.0 + 1e-9) return day + 1
        remaining -= pace
      }
    }
    return durationFor(work, rate)
  }

  fun workFor(duration: Int, rate: Double): Double = duration * (validRate(rate) ?: 100.0) / 100.0

  fun formatState(duration: Int, rate: Double): String = "$duration@${formatNumber(rate)}"

  /** 100.0 -> "100", 12.5 -> "12.5" (matches the script's formatting). */
  @JvmStatic
  fun formatNumber(x: Double): String =
    if (x == Math.rint(x) && Math.abs(x) < 1e15) x.toLong().toString() else x.toString()

  /** (duration, pace) from a state, or null if there is none. */
  fun parseState(state: String?): Pair<Int, Double>? {
    val match = state?.trim()?.let { STATE.matchEntire(it) } ?: return null
    val duration = match.groupValues[1].toIntOrNull() ?: return null
    val rate = validRate(match.groupValues[2].toDoubleOrNull()) ?: return null
    return duration to rate
  }

  fun sameNumber(a: Double?, b: Double?): Boolean =
    if (a == null || b == null) a == b else abs(a - b) <= 1e-9 * maxOf(1.0, abs(a))

  fun sameState(a: String?, b: String?): Boolean {
    val pa = parseState(a)
    val pb = parseState(b)
    return if (pa == null || pb == null) a == b else pa.first == pb.first && sameNumber(pa.second, pb.second)
  }

  /**
   * Applies the rule to one task. [acceptDuration] is true only while a project that was just opened is brought
   * up to date; [workForDuration] and [durationForWork] count the days off of the task's people, by default there
   * are none.
   */
  @JvmOverloads
  fun apply(duration: Int, work: Double?, state: String?, rate: Double, acceptDuration: Boolean = false,
            workForDuration: (Int, Double, Double) -> Double = { d, lastPace, _ -> workFor(d, lastPace) },
            durationForWork: (Double) -> Int = { durationFor(it, rate) }): Result {
    val pace = validRate(rate) ?: 100.0
    val last = parseState(state)
    val lastPace = last?.second ?: pace

    var base = work?.takeIf { it > 0 && it.isFinite() }
    if (base == null || (acceptDuration && last != null && duration != last.first)) {
      // [workForDuration] (duration, pace when it was set, pace now): the work done in the duration; it counts the
      // days off of the task's people, by default there are none.
      base = workForDuration(duration, lastPace, pace)
    }
    val newDuration = durationForWork(base)
    return Result(newDuration, base, formatState(newDuration, pace))
  }
}

/** Localized texts of the part-time feature, with English fallbacks. */
object PartTimeText {
  @JvmStatic
  fun text(key: String, fallback: String, vararg args: Any?): String {
    val pattern = net.sourceforge.ganttproject.language.GanttLanguage.getInstance().getText(key) ?: fallback
    return if (args.isEmpty()) pattern else java.text.MessageFormat.format(pattern, *args)
  }

  /** "Must be at least 10% and at most 100%", for availability and load. */
  @JvmStatic
  fun invalidPercent(): String = text("partTime.percent.invalid", "Must be at least 10% and at most 100%")

  /**
   * Tells the user that a typed availability or load was not accepted. Shown after the current event, so it
   * doesn't interrupt a table that is finishing an edit.
   */
  @JvmStatic
  fun warnInvalidPercent(what: String, value: Any?) {
    val message = "$what: \"$value\" — ${invalidPercent()}"
    try {
      javafx.application.Platform.runLater {
        javafx.scene.control.Alert(javafx.scene.control.Alert.AlertType.WARNING, message).also {
          it.title = what
          it.headerText = null
        }.show()
      }
    } catch (e: IllegalStateException) {
      GPLogger.log(message)  // no user interface (e.g. command line export)
    }
  }
}

private fun runOnSwingThread(code: () -> Unit) {
  if (SwingUtilities.isEventDispatchThread()) code() else SwingUtilities.invokeLater(code)
}

/** Retries shortly, without spinning while a task stays in an edit (e.g. while its bar is being dragged). */
private fun runOnSwingThreadSoon(code: () -> Unit) {
  javax.swing.Timer(100) { code() }.apply {
    isRepeats = false
    start()
  }
}
