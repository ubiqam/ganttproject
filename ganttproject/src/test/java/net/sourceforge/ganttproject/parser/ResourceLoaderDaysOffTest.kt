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
package net.sourceforge.ganttproject.parser

import biz.ganttproject.core.io.parseXmlProject
import biz.ganttproject.customproperty.CustomColumnsManager
import net.sourceforge.ganttproject.resource.HumanResourceManager
import net.sourceforge.ganttproject.roles.RoleManagerImpl
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Days off as written in a project file (GanttProject Ubiqam edition). */
class ResourceLoaderDaysOffTest {
  private fun load(vacations: String): List<Pair<String, String>> {
    val xml = """<?xml version="1.0" encoding="UTF-8"?>
      <project name="" version="3.4.3400">
        <resources><resource id="0" name="Alice" function="Default:1"/></resources>
        <vacations>$vacations</vacations>
      </project>""".trimIndent()
    val roleManager = RoleManagerImpl()
    val resourceManager = HumanResourceManager(roleManager.defaultRole, CustomColumnsManager(), roleManager)
    ResourceLoader(resourceManager, roleManager, CustomColumnsManager()).loadResources(parseXmlProject(xml))
    return resourceManager.getById(0)!!.daysOff.map { it.start.toXMLString() to it.finish.toXMLString() }
  }

  @Test
  fun `the end is the day after the last day off`() {
    assertEquals(listOf("2027-01-05" to "2027-01-08"),
      load("""<vacation start="2027-01-05" end="2027-01-08" resourceid="0"/>"""))
  }

  @Test
  fun `an older entry with the same start and end date is one day off`() {
    assertEquals(listOf("2026-11-02" to "2026-11-03"),
      load("""<vacation start="2026-11-02" end="2026-11-02" resourceid="0"/>"""))
  }
}
