/*
Copyright 2003-2012 Dmitry Barashev, GanttProject Team
Modified by Ubiqam in 2026 (GanttProject Ubiqam edition): banner shown sharp on high-resolution screens.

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
package net.sourceforge.ganttproject.gui;

import javax.swing.*;
import java.awt.*;
import java.awt.image.MultiResolutionImage;
import java.util.List;

public class GanttImagePanel extends JLabel {
  private final Image myOriginalImage;
  private final Dimension myOriginalSize;

  public GanttImagePanel(Image image, int width, int height) {
    super("", createIcon(image, height), LEADING);

    myOriginalSize = new Dimension(getIcon().getIconWidth(), getIcon().getIconHeight());
    setPreferredSize(myOriginalSize);
    setMinimumSize(myOriginalSize);
    setMinimumSize(myOriginalSize);
    myOriginalImage = image;
  }

  private static Icon createIcon(Image image, int height) {
    if (image.getHeight(null) == height) {
      // Used as is, so an image with a high-resolution variant stays sharp on high-resolution screens.
      return new ImageIcon(image);
    }
    if (image instanceof MultiResolutionImage) {
      // Scaled from its largest variant.
      List<Image> variants = ((MultiResolutionImage) image).getResolutionVariants();
      image = variants.get(variants.size() - 1);
    }
    return new ImageIcon(image.getScaledInstance(-1, height, Image.SCALE_SMOOTH));
  }

  public void setScale(float scale) {
    Dimension scaled = new Dimension(
        (int)(myOriginalSize.width * scale),
        (int)(myOriginalSize.height * scale));
    setIcon(createIcon(myOriginalImage, scaled.height));
    setPreferredSize(scaled);
    setMinimumSize(scaled);
    setMinimumSize(scaled);
    Rectangle bounds = getBounds();
    bounds.setSize(scaled);
    setBounds(bounds);
  }
}
