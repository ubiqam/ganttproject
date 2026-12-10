/*
Copyright 2025 Dmitry Barashev,  BarD Software s.r.o
Modified by Ubiqam in 2026 (GanttProject Ubiqam edition): part-time resources (Work field, calculated duration,
days off); the start is checked against the links on OK.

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

import biz.ganttproject.app.*
import biz.ganttproject.colorFromUiManager
import biz.ganttproject.core.chart.render.Style
import biz.ganttproject.core.chart.render.TaskTexture
import biz.ganttproject.core.option.*
import biz.ganttproject.core.time.GanttCalendar
import net.sourceforge.ganttproject.resource.HumanResource
import net.sourceforge.ganttproject.task.PartTimeText
import net.sourceforge.ganttproject.task.PartTimeScheduler
import net.sourceforge.ganttproject.task.PartTimeRule
import javafx.scene.control.Tooltip
import javafx.scene.control.Label
import biz.ganttproject.customproperty.CustomPropertyHolder
import biz.ganttproject.core.time.CalendarFactory
import biz.ganttproject.core.option.ValidationException
import biz.ganttproject.createButton
import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import de.jensd.fx.glyphs.fontawesome.FontAwesomeIcon
import de.jensd.fx.glyphs.fontawesome.FontAwesomeIconView
import javafx.collections.FXCollections
import javafx.collections.MapChangeListener
import javafx.event.EventHandler
import javafx.geometry.Insets
import javafx.geometry.Pos
import javafx.scene.control.Button
import javafx.scene.control.ContentDisplay
import javafx.scene.layout.*
import javafx.scene.shape.Rectangle
import kotlinx.coroutines.CoroutineScope
import net.sourceforge.ganttproject.GPLogger
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.javafx.JavaFx
import net.sourceforge.ganttproject.action.GPAction
import net.sourceforge.ganttproject.language.GanttLanguage
import net.sourceforge.ganttproject.task.Task
import net.sourceforge.ganttproject.task.Task.Priority
import net.sourceforge.ganttproject.task.TaskMutator
import net.sourceforge.ganttproject.task.TaskView
import net.sourceforge.ganttproject.util.BrowserControl
import org.w3c.util.DateParser
import javax.swing.SwingUtilities

/**
 * This class is responsible for rendering the user interface components to display
 * and update properties such as the task name, milestone status, scheduling options,
 * priority, progress, colors, notes, web links, and task-specific configurations.
 */
class MainPropertiesPanel(private val task: Task, private val taskView: TaskView) {
  val title: String = RootLocalizer.formatText("general")
  val fxComponent by lazy { getFxNode() }
  val validationErrors = FXCollections.observableArrayList<String>()
  var defaultColor: ColorOption? = null

  // A failure of one update of the dates is logged and doesn't stop the next ones (with a plain scope, the first
  // failure cancelled the scope, and the end date stopped following the start for the rest of the dialog).
  private val coroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.JavaFx +
    CoroutineExceptionHandler { _, ex -> GPLogger.logToLogger(ex) })
  private val nameOption = ObservableString("name", task.name)
  private val milestoneOption = ObservableBoolean("milestone", task.isMilestone)
  private val taskDatesController = TaskDatesController(task, milestoneOption, coroutineScope)
  private val projectTaskOption = ObservableBoolean("projectTask", task.isProjectTask)
  private val hasEarliestStart = ObservableBoolean("hasEarliestStart", task.thirdDateConstraint == 1)
  private val earliestStartOption = ObservableDate("earliestBegin",
    if (task.thirdDateConstraint == 1 ) task.third.toLocalDate() else null,
    validator = { evt ->
      val result = DateValidators.aroundProjectStart(task.manager.projectStart).invoke(DateParser.toJavaDate(evt.newValue))
      if (result.first) {
        Ok(evt.newValue)
      } else {
        Err(result.second ?: "The value $result looks suspicious here")
      }
    }
  )
  private val priorityOption = ObservableEnum<Priority>("priority", task.priority, Priority.entries.toTypedArray())
  private val progressOption = ObservableInt("progress", task.completionPercentage)
  private val showInTimelineOption = ObservableBoolean("showInTimeline", taskView.timelineTasks.contains(task))
  private val colorOption = ObservableColor("color", Style.Color.parse(ColorOption.Util.getColor(task.color)))
  private val notesOption = ObservableString("notes", task.notes)
  private val webLinkOption = ObservableString("webLink", task.webLink)
  private val textureOption = ObservableEnum("texture", TaskTexture.find(task.shape) ?: TaskTexture.TRANSPARENT,
    TaskTexture.entries.toTypedArray()
  )
  private val copyStartDateAction = GPAction.create("option.taskProperties.main.earliestBegin.copyBeginDate") {
    FXThread.runLater { earliestStartOption.set(taskDatesController.startDateOption.value) }
  }.also {
    it.putValue(GPAction.TEXT_DISPLAY, ContentDisplay.TEXT_ONLY)
    it.isEnabled = earliestStartOption.isWritable.value
  }
  private val applyDefaultColorAction = GPAction.create("defaultColor") {
    defaultColor?.value?.let {
      colorOption.set(Style.Color.parse(ColorOption.Util.getColor(it)))
    }
  }.also {
    it.putValue(GPAction.TEXT_DISPLAY, ContentDisplay.TEXT_ONLY)
  }
  private var onRequestFocus = {}

  // Part-time resources (Ubiqam edition): the duration is calculated from the work and the pace of the people
  // on the task, day by day from the start, a day off of a person counting as a day without their pace.
  // Null if the project doesn't use them or the task is a milestone or a summary task.
  private val partTime = PartTimeScheduler.of(task.manager)?.takeIf { it.isControlled(task) }
  // The people on the task and their loads, as edited on the Resources tab.
  private var loads: List<Pair<HumanResource, Double?>> = task.assignments.map { it.resource to PartTimeScheduler.loadOf(it) }
  private var pace = partTime?.rateForLoads(loads) ?: 100.0
  private val originalWork: Double? = partTime?.let { it.work(task) ?: (task.duration.length * pace / 100.0) }
  private val workOption = partTime?.let {
    ObservableString("work", originalWork?.let(PartTimeRule::formatNumber) ?: "", validator = { text ->
      parseWork(text) ?: throw ValidationException(
        PartTimeText.text("partTime.work.invalid", "Work must be a number greater than 0"))
      text
    })
  }
  // The dates of a summary task come from its subtasks.
  private val isSummary = task.manager.taskHierarchy.hasNestedTasks(task)
  private var leftSheet: PropertySheet? = null
  // Fields with a problem found on OK (rather than while typing): cleared when the field is changed or OK is pressed.
  private val checkedOnOk = mutableSetOf<ObservableProperty<*>>()
  private val workHint = Label().also {
    it.tooltip = Tooltip(PartTimeText.text("partTime.work.tooltipText",
      "Days of work for one full-time person. Duration = work ÷ pace, where pace is the sum of Availability % × load of the people on the task."))
  }

  private fun onHasEarliestStartChange(hasEarliestStart: Boolean) {
    earliestStartOption.setWritable(hasEarliestStart)
    copyStartDateAction.isEnabled = hasEarliestStart
  }

  init {
    hasEarliestStart.addWatcher { event -> onHasEarliestStartChange(event.newValue) }

    onHasEarliestStartChange(hasEarliestStart.value)

    if (isSummary) {
      lockCalculatedDates()
      taskDatesController.startDateOption.setWritable(false)
    }
    if (workOption != null) {
      // Only the start date and the work are edited; the duration and the end date are calculated.
      lockCalculatedDates()
      milestoneOption.addWatcher { event -> if (!event.newValue) lockCalculatedDates() }
      workOption.addWatcher { updateDuration() }
      // A task moved onto the days off of its people gets longer.
      taskDatesController.startDateOption.addWatcher { updateDuration() }
      updateWorkHint()
    }
    taskDatesController.startDateOption.addWatcher { clearCheckedOnOk(taskDatesController.startDateOption) }
  }

  private fun lockCalculatedDates() {
    taskDatesController.durationOption.setWritable(false)
    taskDatesController.displayEndDateOption.setWritable(false)
    taskDatesController.schedulingOptions.setWritable(false)
  }

  private fun clearCheckedOnOk(property: ObservableProperty<*>) {
    if (checkedOnOk.remove(property)) {
      leftSheet?.validationErrors?.remove(property)
    }
  }

  private fun parseWork(text: String?): Double? =
    text?.trim()?.toDoubleOrNull()?.takeIf { it > 0 && it.isFinite() }

  private fun updateWorkHint() {
    workHint.text = PartTimeText.text("partTime.work.hint", "pace: {0}% of one full-timer",
      PartTimeRule.formatNumber(Math.round(pace * 100) / 100.0))
  }

  private fun updateDuration() {
    if (milestoneOption.value) return
    val partTime = partTime ?: return
    val work = parseWork(workOption?.value) ?: return
    val start = taskDatesController.startDateOption.value?.let(DateParser::toJavaDate) ?: return
    val length = partTime.durationForLoads(start, work, loads)
    if (length != taskDatesController.durationOption.value) {
      taskDatesController.durationOption.set(length, this)
    }
  }

  /** People or loads were changed on the Resources tab: the pace changes, and with it the duration. */
  fun setLoads(loads: List<Pair<HumanResource, Double?>>) {
    val partTime = partTime ?: return
    this.loads = loads
    pace = partTime.rateForLoads(loads)
    updateWorkHint()
    updateDuration()
  }

  /**
   * Checks, when OK is pressed, the values of this tab which depend on the other tabs: a start typed by the user
   * which the links ([links], as edited on the Predecessors tab) or the earliest start don't allow is marked, with
   * a caption which says why, rather than being moved by the scheduler. True if nothing is wrong.
   */
  fun validate(links: List<PendingLink>): Boolean {
    checkedOnOk.toList().forEach(::clearCheckedOnOk)
    if (validationErrors.isNotEmpty()) return false
    val startOption = taskDatesController.startDateOption
    val start = startOption.value ?: return false
    if (isSummary || start == task.start.toLocalDate()) return true
    // With the scheduler switched off, links don't move tasks: any start stays as typed.
    if (!task.manager.algorithmCollection.scheduler.isEnabled) return true
    val typed = DateParser.toJavaDate(start)
    val earliest = if (hasEarliestStart.value) earliestStartOption.value?.let(DateParser::toJavaDate) else null
    val duration = if (milestoneOption.value) 0 else taskDatesController.durationOption.value
    val scheduled = scheduledStart(task, typed, duration, links, earliest)
    if (isSameStart(task, scheduled.start, typed)) return true
    val date = task.manager.calendar.findClosestWorkingTime(scheduled.start)
    val dateText = GanttLanguage.getInstance().shortDateConverter.toString(DateParser.toLocalDate(date)) ?: ""
    val isTooEarly = scheduled.start.after(typed)
    val message = when (val reason = scheduled.reason) {
      is StartReason.Link -> when {
        isTooEarly && reason.isInherited -> PartTimeText.text("start.after.summary",
          "Can''t start before {0}: its summary task comes after \"{1}\"", dateText, reason.predecessor.name)
        isTooEarly -> PartTimeText.text("start.after",
          "Can''t start before {0}: it comes after \"{1}\"", dateText, reason.predecessor.name)
        reason.isInherited -> PartTimeText.text("start.strong.summary",
          "Must start on {0}: its summary task is strongly linked to \"{1}\"", dateText, reason.predecessor.name)
        else -> PartTimeText.text("start.strong",
          "Must start on {0}: it is strongly linked to \"{1}\" (make the link rubber to start later)", dateText,
          reason.predecessor.name)
      }
      is StartReason.EarliestStart ->
        if (isTooEarly) PartTimeText.text("start.earliest", "Can''t start before {0}: its earliest start", dateText)
        else PartTimeText.text("start.earliest.pinned",
          "Must start on {0}: a task with an earliest start and no predecessors starts on its earliest start", dateText)
      null -> PartTimeText.text("start.moved", "The links of this task move it to {0}", dateText)
    }
    leftSheet?.validationErrors?.put(startOption, message)
    checkedOnOk.add(startOption)
    return false
  }

  /**
   * [values] with the part-time values of this task: the work typed on this tab, otherwise the work typed on the
   * Custom Columns tab, otherwise the current work. The values shown on the Custom Columns tab were copied when
   * the dialog opened and may be out of date.
   */
  fun withPartTimeValues(values: CustomPropertyHolder): CustomPropertyHolder {
    val partTime = partTime ?: return values
    val current = partTime.work(task)
    val typed = parseWork(workOption?.value)?.takeIf { !PartTimeRule.sameNumber(it, originalWork) }
    val onCustomTab = partTime.workDef()?.let { def ->
      values.customProperties.find { it.definition == def }?.value?.toString()?.let(::parseWork)
    }?.takeIf { !PartTimeRule.sameNumber(it, current) }
    return partTime.valuesWith(values, typed ?: onCustomTab ?: current, partTime.state(task))
  }

  private fun getFxNode() = StackPane().apply {
    background = Background(BackgroundFill("Panel.background".colorFromUiManager(), CornerRadii.EMPTY, Insets.EMPTY))
    val leftPane = PropertySheetBuilder(i18n).pane {
      stylesheet("/biz/ganttproject/task/TaskPropertiesDialog.css")
      title("section.main")
      text(nameOption)
      if (task.canBeProjectTask()) {
        checkbox(projectTaskOption)
      } else if (task.canBeMilestone()) {
        checkbox(milestoneOption)
      }

      skip()
      dropdown(taskDatesController.schedulingOptions)
      date(taskDatesController.startDateOption) {
        stringConverter = GanttLanguage.getInstance().shortDateConverter
      }
      date(taskDatesController.displayEndDateOption) {
        stringConverter = GanttLanguage.getInstance().shortDateConverter
      }
      numeric(taskDatesController.durationOption) {
        minValue = 1
      }
      workOption?.let {
        text(it) {
          labelText = PartTimeText.text("partTime.work.label", "Work (days)")
          columnCount = 8
          rightNode = workHint
        }
      }

      skip()
      custom(earliestStartOption, 
        HBox().apply {
          alignment = Pos.CENTER
          spacing = 5.0
          val dateEditor = this@pane.createDateOptionEditor(earliestStartOption, displayOptions = DateDisplayOptions(
            stringConverter = GanttLanguage.getInstance().shortDateConverter
          ))
          children.add(this@pane.createBooleanOptionEditor(hasEarliestStart))
          children.add(dateEditor)
          children.add(createButton(copyStartDateAction, onlyIcon = false).also {
            it.styleClass.addAll("btn-regular", "small", "secondary")
          })
          disableProperty().subscribe { oldValue, newValue ->
            if (!oldValue && newValue) {
              isDisable = false
            }
          }
        }
      )
      dropdown(priorityOption)
      numeric(progressOption) {
        minValue = 0
        maxValue = 100
      }

      skip()
      title("section.view")
      checkbox(showInTimelineOption)
      custom(colorOption, HBox().apply {
        alignment = Pos.CENTER_LEFT
        spacing = 5.0
        children.add(createColorOptionEditor(colorOption).also { HBox.setHgrow(it, javafx.scene.layout.Priority.ALWAYS) })
        children.add(createButton(applyDefaultColorAction, onlyIcon = false).also {
          it.styleClass.addAll("btn-regular", "small", "secondary")
        })
      })
      dropdown(textureOption) {
        cellFactory = { _, p ->
          Rectangle(200.0, 20.0).also {
            it.fill = p.first.paint.asJavaFxPattern()
          }
        }
      }
    }
    onRequestFocus = leftPane::requestFocus
    leftSheet = leftPane

    val grid = GridPane()

    val rightPane = PropertySheetBuilder(i18n).pane {
      stylesheet("/biz/ganttproject/task/TaskPropertiesDialog.css")
      title("section.documents")
      text(notesOption) {
        isMultiline = true
        labelPosition = LabelPosition.ABOVE
      }
      text(webLinkOption) {
        editorStyles.add("weblink")
        rightNode = Button(i18n.formatTextOrNull("btn.open"), FontAwesomeIconView(FontAwesomeIcon.EXTERNAL_LINK)).also {
          it.contentDisplay = ContentDisplay.LEFT
          it.onAction = EventHandler { e ->
            webLinkOption.value?.let {
              if (it.isNotBlank()) {
                SwingUtilities.invokeLater {
                  BrowserControl.displayURL(webLinkOption.value)
                }
              }
            }
          }
        }
      }
    }
    leftPane.validationErrors.addListener(MapChangeListener {
      validationErrors.clear()
      validationErrors.addAll(leftPane.validationErrors.values)
    })
    grid.add(leftPane.node, 0, 0)
    grid.add(rightPane.node, 1, 0)
    children.add(grid)
  }

  fun save(taskMutator: TaskMutator) {
    nameOption.ifChanged(taskMutator::setName)
    milestoneOption.ifChanged(taskMutator::setMilestone)
    projectTaskOption.ifChanged(taskMutator::setProjectTask)
    // Part-time task: the duration is recalculated after the commit, from the work and the final assignments.
    val isPartTime = workOption != null && !milestoneOption.value
    taskDatesController.startDateOption.ifChanged { value ->
      taskMutator.setStart(GanttCalendar.fromLocalDate(value))
      if (isPartTime) {
        taskMutator.setEnd(CalendarFactory.createGanttCalendar(
          task.manager.calendar.shiftDate(DateParser.toJavaDate(value), task.duration)))
      }
    }
    if (!isPartTime) {
      taskDatesController.endDateOption.ifChanged { value ->
        taskMutator.setEnd(GanttCalendar.fromLocalDate(value))
      }
      taskDatesController.durationOption.ifChanged { value ->
        taskMutator.setDuration(task.manager.createLength(value.toLong()))
      }
    }
    earliestStartOption.ifChanged { value ->
      if (hasEarliestStart.value) {
        taskMutator.setThird(GanttCalendar.fromLocalDate(value), 1)
      } else {
        taskMutator.setThird(null, 0)
      }
    }

    priorityOption.ifChanged(taskMutator::setPriority)
    progressOption.ifChanged(taskMutator::setCompletionPercentage)
    colorOption.ifChanged { color ->
      color?.let { taskMutator.setColor(it.get()) }
    }
    showInTimelineOption.ifChanged { value ->
      if (value) {
        taskView.timelineTasks.add(task)
      } else {
        taskView.timelineTasks.remove(task)
      }
    }
    notesOption.ifChanged(taskMutator::setNotes)
    webLinkOption.ifChanged(taskMutator::setWebLink)
    textureOption.ifChanged { value ->
      taskMutator.setShape(value.paint)
    }
  }

  fun requestFocus() = onRequestFocus()
}

private fun Task.canBeMilestone() = this.nestedTasks.isEmpty()

private fun Task.canBeProjectTask(): Boolean {
  run {
    var parent = this.supertask
    while (parent != null) {
      if (parent.isProjectTask) {
        return false
      }
      parent = parent.supertask
    }
  }

  val nestedTasks = this.nestedTasks
  if (nestedTasks.isEmpty()) {
    return false
  }

  for (nestedTask in nestedTasks) {
    if (nestedTask.isProjectTaskOrContainsProjectTask()) {
      return false
    }
  }
  return true
}

private fun Task.isProjectTaskOrContainsProjectTask(): Boolean {
  if (this.isProjectTask) {
    return true
  }
  return this.nestedTasks.any { it.isProjectTaskOrContainsProjectTask() }
}


val keyTransform = { key: String ->
  val key1 = when {
    key.endsWith(".label") -> key.removeSuffix(".label")
    key.startsWith("priority.value.") -> "priority.${key.removePrefix("priority.value.")}"
    else -> key
  }
  val map = mapOf(
    "startDate" to "dateOfBegining",
    "endDate" to "dateOfEnd",
    "progress" to "advancement",
    "milestone" to "meetingPoint",
    "notes" to "notesTask",
    "color" to "colors",
    "texture" to "shape",
    "btn.open" to "storage.action.open",
  )
  map[key1] ?: key1
}

// In the new Properties dialog all labels are structured as 'option.taskProperties.main.<FIELD>.label",
// e.g. "option.taskProperties.main.progress.label". If we have translations for such keys, we're lucky,
// however, there are already translated strings for the previously used keys, e.g. for "advancement" that corresponds
// to "option.taskProperties.main.progress.label". We want to reuse them until we get the updated translations.
private val i18n = i18n {
  // We will search for the translation corresponding to a structured key in the current language only.
  default(withFallback = false)
  prefix("option.taskProperties.main") {
    // If there is no translation, we'll search for the translation corresponding to the previously used unstructured key,
    // again in the current language only.
    default(withFallback = false)
    transform(keyTransform)
    fallback {
      // Finally, we'll use the English translation of a structured key.
      default()
      prefix("option.taskProperties.main")
      fallback {
        default()
        transform(keyTransform)
      }
    }
  }
}
