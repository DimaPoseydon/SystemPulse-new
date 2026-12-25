package io.systempulse.view;

import io.systempulse.monitoring.History;
import io.systempulse.util.Text;
import java.util.DoubleSummaryStatistics;
import java.util.List;
import java.util.function.IntConsumer;
import java.util.function.LongConsumer;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.scene.paint.CycleMethod;
import javafx.scene.paint.LinearGradient;
import javafx.scene.paint.Stop;
import javafx.scene.shape.StrokeLineJoin;
import javafx.scene.text.Font;
import javafx.scene.text.TextAlignment;

public final class Plot extends Region {
  private final Canvas canvas = new Canvas();
  private final boolean tiny;
  private List<Plot.Line> lines = List.of();
  private long left;
  private long right;
  private double mouse = -1.0;
  private double drag;
  private double limit;
  private String unit = "";
  private final Tooltip tip = new Tooltip();
  private long gap = 3000L;

  public void repaint() {
    this.draw();
  }

  public Plot(int height, boolean tiny) {
    this.getStyleClass().add("plot");
    this.tiny = tiny;
    this.getChildren().add(this.canvas);
    this.setMinWidth(0.0);
    this.setPrefHeight(height);
    this.setMinHeight(height);
    this.setMaxWidth(Double.MAX_VALUE);
    if (tiny) {
      this.setMouseTransparent(true);
    } else {
      this.setOnMouseMoved(
          e -> {
            this.mouse = e.getX();
            String s = this.draw();
            if (s.isEmpty()) {
              this.tip.hide();
            } else {
              this.tip.setText(s);
              this.tip.show(this, e.getScreenX() + 12.0, e.getScreenY() + 9.0);
            }
          });
      this.setOnMouseExited(
          e -> {
            this.mouse = -1.0;
            this.tip.hide();
            this.draw();
          });
    }
  }

  public void navigate(IntConsumer zoom, LongConsumer pan) {
    this.setOnScroll(
        e -> {
          if (e.getDeltaY() != 0.0) {
            zoom.accept(e.getDeltaY() > 0.0 ? -1 : 1);
            e.consume();
          }
        });
    this.setOnMousePressed(e -> this.drag = e.getX());
    this.setOnMouseReleased(
        e -> {
          double dx = this.drag - e.getX();
          if (Math.abs(dx) > 4.0) {
            pan.accept(
                (long) (dx * (this.right - this.left) / Math.max(1.0, this.getWidth() - 60.0)));
          }
        });
  }

  @Override
  protected void layoutChildren() {
    this.canvas.setWidth(this.getWidth());
    this.canvas.setHeight(this.getHeight());
    this.draw();
  }

  public void data(List<Plot.Line> lines, long from, long to, String unit, double limit) {
    this.lines = lines;
    this.left = from;
    this.right = to;
    this.unit = unit;
    this.limit = limit;
    this.draw();
  }

  public void cadence(long millis) {
    this.gap = Math.max(1500L, millis + millis / 2L);
  }

  private void segment(
      GraphicsContext g,
      Color c,
      double first,
      double last,
      double ly,
      double y0,
      double y1,
      int count) {
    g.setStroke(c);
    g.setLineWidth(this.tiny ? 1.8 : 2.2);
    g.setLineJoin(StrokeLineJoin.ROUND);
    g.stroke();
    g.lineTo(last, y1);
    g.lineTo(first, y1);
    g.closePath();
    g.setFill(
        new LinearGradient(
            0.0,
            y0,
            0.0,
            y1,
            false,
            CycleMethod.NO_CYCLE,
            new Stop(0.0, c.deriveColor(0.0, 1.0, 1.0, 0.2)),
            new Stop(1.0, c.deriveColor(0.0, 1.0, 1.0, 0.012))));
    g.fill();
    g.setFill(c);
    if (!this.tiny || count == 1) {
      g.fillOval(last - 2.7, ly - 2.7, 5.4, 5.4);
    }
  }

  private String draw() {
    double w = this.canvas.getWidth();
    double h = this.canvas.getHeight();
    if (!(w < 5.0) && !(h < 5.0) && this.right > this.left) {
      GraphicsContext g = this.canvas.getGraphicsContext2D();
      g.clearRect(0.0, 0.0, w, h);
      double x0 = this.tiny ? 2.0 : 53.0;
      double x1 = this.tiny ? w - 2.0 : w - 14.0;
      double y0 = this.tiny ? 4.0 : 12.0;
      double y1 = this.tiny ? h - 3.0 : h - 26.0;
      if (x1 <= x0) {
        return "";
      }

      Color muted = Color.web(Ui.palette.color("sub"));
      Color grid = Color.web(Ui.palette.color("border"));
      DoubleSummaryStatistics stats =
          this.lines.stream()
              .flatMap(lx -> lx.data.stream())
              .filter(px -> px.time() >= this.left && px.time() <= this.right)
              .mapToDouble(History.Point::value)
              .summaryStatistics();
      double max =
          this.unit.equals("%")
              ? 100.0
              : Math.max(this.limit, stats.getCount() == 0L ? 1.0 : stats.getMax() * 1.12);
      double min = 0.0;
      if (this.tiny && stats.getCount() > 0L) {
        double padding = Math.max(0.5, (stats.getMax() - stats.getMin()) * 0.15);
        min = Math.max(0.0, stats.getMin() - padding);
        max = stats.getMax() + padding;
      }

      if (max <= 0.0) {
        max = 1.0;
      }

      if (!this.tiny) {
        g.setFill(muted);
        g.setFont(Font.font(11.0));
        g.setTextAlign(TextAlignment.RIGHT);
        int steps = h >= 160.0 ? 4 : 2;

        for (int i = 0; i <= steps; i++) {
          double y = y0 + (y1 - y0) * i / steps;
          g.setStroke(grid);
          g.setLineWidth(1.0);
          g.setLineDashes(4.0, 4.0);
          g.strokeLine(x0, y, x1, y);
          g.setLineDashes();
          g.fillText(
              Text.num(max * (steps - i) / steps) + (this.unit.equals("%") ? "%" : ""),
              x0 - 10.0,
              y + 4.0,
              43.0);
        }

        int ticks = Math.max(2, Math.min(6, (int) ((x1 - x0) / 78.0)));

        for (int i = 0; i <= ticks; i++) {
          g.setTextAlign(
              i == 0
                  ? TextAlignment.LEFT
                  : (i == ticks ? TextAlignment.RIGHT : TextAlignment.CENTER));
          g.fillText(
              Text.time(
                  this.left + (this.right - this.left) * i / ticks,
                  this.right - this.left <= 300000L ? "HH:mm:ss" : "HH:mm"),
              x0 + (x1 - x0) * i / ticks,
              h - 4.0);
        }

        if (this.limit > 0.0) {
          double y = y1 - (y1 - y0) * this.limit / max;
          g.setStroke(Color.web(Ui.palette.color("bad")));
          g.setLineDashes(6.0, 4.0);
          g.strokeLine(x0, y, x1, y);
          g.setLineDashes();
        }

        if (stats.getCount() == 0L) {
          g.setTextAlign(TextAlignment.CENTER);
          g.fillText(Text.t("noPoints"), (x0 + x1) / 2.0, (y0 + y1) / 2.0);
        }
      }

      boolean hover = this.mouse >= x0 && this.mouse <= x1;
      StringBuilder text = new StringBuilder();
      if (hover) {
        g.setStroke(muted);
        g.setLineWidth(1.0);
        g.strokeLine(this.mouse, y0, this.mouse, y1);
      }

      for (Plot.Line l : this.lines) {
        Color c = Color.web(Ui.color(l.key));
        double best = Double.MAX_VALUE;
        double hx = 0.0;
        double hy = 0.0;
        History.Point nearest = null;
        double first = 0.0;
        double last = 0.0;
        double ly = 0.0;
        int count = 0;
        long previous = 0L;
        g.beginPath();

        for (History.Point p : l.data) {
          if (p.time() >= this.left && p.time() <= this.right) {
            double x = x0 + (x1 - x0) * (p.time() - this.left) / (this.right - this.left);
            double y = y1 - (y1 - y0) * (p.value() - min) / (max - min);
            if (count > 0 && (p.time() - previous > this.gap || p.time() < previous)) {
              this.segment(g, c, first, last, ly, y0, y1, count);
              g.beginPath();
              count = 0;
            }

            previous = p.time();
            if (count++ == 0) {
              first = x;
              g.moveTo(x, y);
            } else {
              g.lineTo(x, y);
            }

            last = x;
            ly = y;
            if (hover && Math.abs(this.mouse - x) < best) {
              best = Math.abs(this.mouse - x);
              hx = x;
              hy = y;
              nearest = p;
            }
          }
        }

        if (count != 0) {
          this.segment(g, c, first, last, ly, y0, y1, count);
          if (nearest != null && best * (this.right - this.left) / (x1 - x0) <= this.gap / 2.0) {
            g.fillOval(hx - 4.0, hy - 4.0, 8.0, 8.0);
            if (!text.isEmpty()) {
              text.append("\n");
            }

            text.append(Text.time(nearest.time(), "dd.MM HH:mm:ss"))
                .append("   ")
                .append(l.name)
                .append("  ")
                .append(Text.num(nearest.value()))
                .append(" ")
                .append(this.unit);
          }
        }
      }

      return text.toString();
    } else {
      return "";
    }
  }

  public record Line(String name, String key, List<History.Point> data) {}
}
