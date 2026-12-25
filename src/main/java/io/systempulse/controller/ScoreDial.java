package io.systempulse.controller;

import java.util.Objects;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.paint.Color;
import javafx.scene.paint.CycleMethod;
import javafx.scene.paint.LinearGradient;
import javafx.scene.paint.Stop;
import javafx.scene.shape.ArcType;
import javafx.scene.shape.StrokeLineCap;

final class ScoreDial extends Instrument {
  private Health value;
  private final boolean segments;

  ScoreDial(boolean segments) {
    super(segments ? 195.0 : 222.0, segments ? 145.0 : 163.0);
    this.segments = segments;
    this.setId("scoreDial");
  }

  void show(Health h) {
    if (this.value == null
        || !Objects.equals(this.value.score(), h.score())
        || !this.value.tone().equals(h.tone())) {
      this.value = h;
      this.requestLayout();
      this.setAccessibleText((h.score() == null ? "—" : h.score()) + " / 100");
    }
  }

  @Override
  void paint(GraphicsContext g, double w, double h) {
    if (this.value != null) {
      double d = Math.min(Math.min(w, h), this.segments ? 295.0 : 294.0) - 6.0;
      double x = w / 2.0;
      double y = h / 2.0;
      Color ink = this.color(this.value.tone());
      Color track = this.color(this.segments ? "#252F3B" : "#E8EEF6");
      g.setLineCap(StrokeLineCap.BUTT);
      g.setLineWidth(d * 0.087);
      double radius = d * 0.445;
      double pct = this.value.score() == null ? 0.0 : this.value.score().intValue() / 100.0;
      if (this.segments) {
        for (int i = 0; i < 24; i++) {
          g.setStroke(i < Math.round(pct * 24.0) ? ink : track);
          g.strokeArc(
              x - radius, y - radius, radius * 2.0, radius * 2.0, 89 - i * 15, -13.0, ArcType.OPEN);
        }
      } else {
        g.setStroke(track);
        g.strokeOval(x - radius, y - radius, radius * 2.0, radius * 2.0);
        g.setStroke(
            new LinearGradient(
                0.0,
                0.0,
                1.0,
                1.0,
                true,
                CycleMethod.NO_CYCLE,
                new Stop(0.0, ink.brighter()),
                new Stop(1.0, ink)));
        g.strokeArc(
            x - radius, y - radius, radius * 2.0, radius * 2.0, 90.0, -360.0 * pct, ArcType.OPEN);
      }

      this.text(
          g,
          this.value.score() == null ? "—" : this.value.score().toString(),
          d * 0.33,
          this.color("ink"),
          x,
          y - d * 0.045,
          d * 0.735);
      this.text(g, "/100", d * 0.108, this.color("sub"), x, y + d * 0.205, d * 0.72);
    }
  }
}
