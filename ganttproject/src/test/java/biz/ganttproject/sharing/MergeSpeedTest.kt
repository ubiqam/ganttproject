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
package biz.ganttproject.sharing

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** A merge of a large project, from the bytes of the three files to the bytes of the merged file, takes under a second. */
class MergeSpeedTest {
  /** 200 phases of 9 linked tasks each, 20 people, every task assigned: 2000 tasks. */
  private fun bigProject(): String = buildString {
    append("""<?xml version="1.0" encoding="UTF-8"?>
<project name="Big" company="" webLink="" view-date="2026-01-05" view-index="0" version="3.4.3400" locale="en_US">
  <calendars><day-types><day-type id="0"/><day-type id="1"/>
    <default-week id="1" name="default" sun="1" mon="0" tue="0" wed="0" thu="0" fri="0" sat="1"/>
    <only-show-weekends value="false"/><overriden-day-types/><days/></day-types></calendars>
  <tasks empty-milestones="true">
    <taskproperties><taskproperty id="tpc0" name="Owner" type="custom" valuetype="text"/></taskproperties>
""")
    var number = 0
    repeat(200) { phase ->
      val phaseNumber = number++
      append("""    <task id="$phaseNumber" uid="p$phase" name="Phase $phase" meeting="false" start="2026-01-05" duration="45" complete="0" expand="true">""").append('\n')
      repeat(9) { step ->
        val n = number++
        append("""      <task id="$n" uid="t$n" name="Step $step of phase $phase" meeting="false" start="2026-01-05" duration="5" complete="0" expand="true">""")
        if (step < 8) append("""<depend id="${n + 1}" type="2" difference="0" hardness="Strong"/>""")
        append("""<customproperty taskproperty-id="tpc0" value="Owner $step"/></task>""").append('\n')
      }
      append("    </task>\n")
    }
    append("  </tasks>\n  <resources>\n")
    append("""    <custom-property-definition id="tpc0" name="$PERSON_ID_COLUMN" type="text" default-value=""/>""").append('\n')
    repeat(20) { append("""    <resource id="$it" name="Person $it" function="Default:1" contacts="" phone=""><custom-property definition-id="tpc0" value="r$it"/></resource>""").append('\n') }
    append("  </resources>\n  <allocations>\n")
    repeat(number) { if (it % 10 != 0) append("""    <allocation task-id="$it" resource-id="${it % 20}" function="Default:1" responsible="true" load="100.0"/>""").append('\n') }
    append("  </allocations>\n  <vacations/>\n  <previous/>\n  <roles roleset-name=\"Default\"/>\n</project>\n")
  }

  @Test
  fun `a project of 2000 tasks is merged in under a second`() {
    val base = doc(bigProject())
    assertEquals(2000, base.elements("task").size)
    val yours = edit(base) {
      (1 until 1000 step 10).forEach { taskByNumber(it).setAttribute("name", "Renamed $it") }
      repeat(20) { addTask(task("p$it"), 2000 + it, "y$it", "Yours $it") }
      (5 until 200 step 20).forEach { removeTask("t${it * 10 + 9}") }
    }
    val theirs = edit(base) {
      (1001 until 2000 step 10).forEach { taskByNumber(it).setAttribute("duration", "7") }
      repeat(20) { addTask(task("p${199 - it}"), 2000 + it, "h$it", "Theirs $it") }
      (0 until 10).forEach { moveTask("t${it * 10 + 1}", task("p${it + 100}")) }
    }
    val files = listOf(base, yours, theirs).map { writeProjectXml(it) }

    fun mergeFiles(): ByteArray {
      val (b, y, t) = files.map { readProjectXml(it) }
      val result = ProjectMerge(b, y, t).merge()
      assertEquals(emptyList<Conflict>(), result.conflicts)
      assertEquals(emptyList<String>(), result.problems)
      return writeProjectXml(result.document!!)
    }
    repeat(3) { mergeFiles() }  // the first runs load and compile the code
    val times = (1..5).map {
      val start = System.nanoTime()
      val merged = readProjectXml(mergeFiles())
      ((System.nanoTime() - start) / 1_000_000).also { assertEquals(2000 + 40 - 10, merged.elements("task").size) }
    }
    println("Merge of 2000 tasks, best and worst of 5: ${times.min()} ms, ${times.max()} ms")
    assertTrue(times.min() < 1000, "the merge took ${times.min()} ms")
  }
}
