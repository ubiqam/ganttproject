/*
 * Copyright 2024 BarD Software s.r.o., Dmitry Barashev.
 * Modified by Ubiqam in 2026 (GanttProject Ubiqam edition): events without an end date.
 *
 * This file is part of GanttProject, an opensource project management tool.
 *
 * GanttProject is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 * GanttProject is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with GanttProject.  If not, see <http://www.gnu.org/licenses/>.
 */
package biz.ganttproject.impex.ical

import biz.ganttproject.core.calendar.CalendarEvent
import biz.ganttproject.core.time.CalendarFactory
import biz.ganttproject.core.time.CalendarFactory.LocaleApi
import biz.ganttproject.core.time.CalendarFactory.setLocaleApi
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.w3c.util.DateParser
import java.text.DateFormat
import java.util.Locale

class IcsFileImporterTest {
  @BeforeEach
  fun setUp() {
    object : CalendarFactory() {
      init {
        setLocaleApi(object : LocaleApi {
          override fun getLocale(): Locale {
            return Locale.US
          }

          override fun getShortDateFormat(): DateFormat {
            return DateFormat.getDateInstance(DateFormat.SHORT, Locale.US)
          }
        })
      }
    }
  }
  @Test
  fun `basic smoke test`() {
    val events = IcsImport.readEvents(IcsFileImporterTest::class.java.getResourceAsStream("/test.ics")!!)
    assertFalse(events.isEmpty())
    assertEquals(DateParser.parse("2023-12-07"), events[0].date)
    assertEquals("Chanukah: 1 Candle", events[0].title)
    assertEquals(CalendarEvent.Type.HOLIDAY ,events[0].type)
  }

  @Test
  fun `an event without an end date takes one day`() {
    val ics = """
      BEGIN:VCALENDAR
      VERSION:2.0
      PRODID:-//test//EN
      BEGIN:VEVENT
      UID:1
      DTSTAMP:20250101T000000Z
      DTSTART;VALUE=DATE:20251002
      SUMMARY:Yom Kippur
      END:VEVENT
      BEGIN:VEVENT
      UID:2
      DTSTAMP:20250101T000000Z
      DTSTART;VALUE=DATE:20250923
      DURATION:P2D
      SUMMARY:Rosh Hashana
      END:VEVENT
      BEGIN:VEVENT
      UID:3
      DTSTAMP:20250101T000000Z
      DTSTART:20251007T090000
      SUMMARY:Sukkot
      END:VEVENT
      END:VCALENDAR
    """.trimIndent().replace("\n", "\r\n")
    val events = IcsImport.readEvents(ics.byteInputStream()).sortedBy { it.date }
    assertEquals(listOf("2025-09-23", "2025-09-24", "2025-10-02", "2025-10-07").map { DateParser.parse(it) },
      events.map { it.date })
    assertEquals(listOf("Rosh Hashana", "Rosh Hashana", "Yom Kippur", "Sukkot"), events.map { it.title })
  }
}
