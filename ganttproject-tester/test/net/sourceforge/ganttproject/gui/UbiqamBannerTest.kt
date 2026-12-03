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
package net.sourceforge.ganttproject.gui

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.image.MultiResolutionImage
import javax.swing.ImageIcon

class UbiqamBannerTest {
  private val banner = UIFacade.DEFAULT_LOGO.image

  @Test
  fun `the banner has the height of the original logo and a double-size variant`() {
    assertEquals(47, UIFacade.DEFAULT_LOGO.iconHeight)
    assertEquals(307, UIFacade.DEFAULT_LOGO.iconWidth)
    assertTrue(banner is MultiResolutionImage)
    val variants = (banner as MultiResolutionImage).resolutionVariants
    assertEquals(listOf(47, 94), variants.map { it.getHeight(null) })
  }

  @Test
  fun `at the normal size the banner is shown as is, so it stays sharp`() {
    val panel = GanttImagePanel(banner, 300, 47)
    assertSame(banner, (panel.icon as ImageIcon).image)
    assertEquals(47, panel.preferredSize.height)
  }

  @Test
  fun `a larger size is scaled`() {
    val panel = GanttImagePanel(banner, 300, 60)
    assertEquals(60, panel.icon.iconHeight)
    panel.setScale(2f)
    assertEquals(120, panel.icon.iconHeight)
  }
}
