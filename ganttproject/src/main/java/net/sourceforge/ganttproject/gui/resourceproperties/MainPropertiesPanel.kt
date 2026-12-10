/*
Copyright 2025 Dmitry Barashev,  BarD Software s.r.o
Modified by Ubiqam in 2026 (GanttProject Ubiqam edition): part-time resources (Availability % field); values
checked on OK.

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
package net.sourceforge.ganttproject.gui.resourceproperties

import biz.ganttproject.app.PropertySheetBuilder
import biz.ganttproject.app.RootLocalizer
import biz.ganttproject.app.i18n
import biz.ganttproject.colorFromUiManager
import biz.ganttproject.core.option.ObservableChoice
import biz.ganttproject.core.option.ObservableDouble
import biz.ganttproject.core.option.ObservableInt
import biz.ganttproject.core.option.ObservableMoney
import biz.ganttproject.core.option.ObservableString
import javafx.collections.FXCollections
import javafx.collections.MapChangeListener
import javafx.geometry.Insets
import javafx.scene.layout.Background
import javafx.scene.layout.BackgroundFill
import javafx.scene.layout.CornerRadii
import javafx.scene.layout.StackPane
import javafx.util.StringConverter
import net.sourceforge.ganttproject.resource.HumanResource
import net.sourceforge.ganttproject.roles.Role
import net.sourceforge.ganttproject.roles.RoleManager
import net.sourceforge.ganttproject.task.PartTimeRule
import net.sourceforge.ganttproject.task.PartTimeScheduler
import net.sourceforge.ganttproject.task.PartTimeText
import kotlin.math.roundToInt

/**
 * @param partTime part-time resources of the project (Ubiqam edition), null if not available
 */
class MainPropertiesPanel(private val resource: HumanResource, private val partTime: PartTimeScheduler?) {
  val title: String = RootLocalizer.formatText("general")
  val fxComponent by lazy { getFxNode() }
  val validationErrors = FXCollections.observableArrayList<String>()

  private val nameOption = ObservableString("name", resource.name)
  private val phoneOption = ObservableString("phone", resource.phone)
  private val emailOption = ObservableString("email", resource.mail)
  private val roleOption = ObservableChoice<Role>("role", resource.role,
    RoleManager.Access.getInstance().getEnabledRoles().toList(), roleStringConverter)
  private val rateOption = ObservableMoney("standardRate", resource.standardPayRate)
  private val totalCostOption = ObservableMoney("totalCost", resource.totalCost).also {
    it.setWritable(false)
  }
  private val totalLoadOption = ObservableDouble("totalLoad", resource.totalLoad).also {
    it.setWritable(false)
  }
  // Part-time resources: the share of a full-time person this resource is available, 10% to 100%.
  private val availabilityOption = partTime?.let {
    ObservableInt("availability", it.availability(resource).roundToInt().coerceIn(MIN_PERCENT, MAX_PERCENT))
  }
  private var onRequestFocus = {}

  private fun getFxNode() = StackPane().apply {
    background = Background(BackgroundFill("Panel.background".colorFromUiManager(), CornerRadii.EMPTY, Insets.EMPTY))
    val pane = PropertySheetBuilder(i18n).pane {
      stylesheet("/biz/ganttproject/task/TaskPropertiesDialog.css")
      title("section.main")
      text(nameOption)
      text(phoneOption)
      text(emailOption)
      dropdown(roleOption)
      availabilityOption?.let {
        numeric(it) {
          minValue = MIN_PERCENT
          maxValue = MAX_PERCENT
          labelText = PartTimeText.text("partTime.availability.label", "Availability %")
        }
      }

      skip()
      title("section.rate")
      money(rateOption)
      money(totalCostOption)
      numeric(totalLoadOption)
    }
    onRequestFocus = pane::requestFocus
    // What is wrong with a value is shown under the field, and next to the buttons of the dialog.
    pane.validationErrors.addListener(MapChangeListener {
      validationErrors.setAll(pane.validationErrors.values)
    })
    children.add(pane.node)
  }

  /** True if all the values of this tab are valid (checked when OK is pressed). */
  fun validate(): Boolean = validationErrors.isEmpty()

  /** The column of the availability, shown on this tab rather than on the Custom Columns tab. */
  fun availabilityColumn() = if (availabilityOption != null) partTime?.availabilityDef() else null

  fun requestFocus() = onRequestFocus()

  fun save() {
    nameOption.ifChanged(resource::setName)
    phoneOption.ifChanged(resource::setPhone)
    emailOption.ifChanged(resource::setMail)
    roleOption.ifChanged(resource::setRole)
    rateOption.ifChanged(resource::setStandardPayRate)
  }

  /**
   * Applies a changed availability. Called after the other tabs are saved, so that it isn't overwritten by
   * the Custom Columns tab. The first time in a project this also turns the part-time feature on.
   */
  fun saveAvailability() {
    val partTime = partTime ?: return
    availabilityOption?.ifChanged { value ->
      if (PartTimeRule.isValidPercent(value.toDouble())) {
        partTime.setAvailability(resource, value)
        partTime.flushNow()
      }
    }
  }

}

private const val MIN_PERCENT = 10
private const val MAX_PERCENT = 100

private val roleStringConverter = object : StringConverter<Role>() {
  override fun toString(role: Role): String  = role.name
  override fun fromString(string: String): Role? = RoleManager.Access.getInstance().getRole(string)
}

private val i18n = i18n {
  // We will search for the translation corresponding to a structured key in the current language only.
  default(withFallback = false)
  prefix("option.personProperties.main") {
    // If there is no translation, we'll search for the translation corresponding to the previously used unstructured key,
    // again in the current language only.
    default(withFallback = false)
    transform { key ->
      val key1 = when {
        key.endsWith(".label") -> key.removeSuffix(".label")
        else -> key
      }
      val map = mapOf(
        "phone" to "colPhone",
        "email" to "colMail",
        "role" to "colRole",
        "standardRate" to "colStandardRate",
        "totalCost" to "colTotalCost",
        "totalLoad" to "colTotalLoad",
        "section.rate" to "optionGroup.resourceRate.label"
      )
      map[key1] ?: key1
    }
    fallback {
      // Finally, we'll use the English translation of a structured key.
      default()
      prefix("option.personProperties.main")
    }
  }
}
