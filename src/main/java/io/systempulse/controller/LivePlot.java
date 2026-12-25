package io.systempulse.controller;

import io.systempulse.dto.Snapshot;
import io.systempulse.monitoring.History;
import io.systempulse.util.Text;
import io.systempulse.view.Ui;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javafx.application.Platform;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.scene.paint.CycleMethod;
import javafx.scene.paint.LinearGradient;
import javafx.scene.paint.Stop;
import javafx.scene.text.Font;
import javafx.scene.text.TextAlignment;

final class LivePlot extends Region {
  private final MainController c;
  private final Canvas canvas = new Canvas();
  private final LivePlot.Mode mode;
  private final Tooltip tip = new Tooltip();
  private String[] ids;
  private String[] colors;
  private final Map<String, List<History.Point>> recorded = new HashMap<>();
  private final Set<String> fetching = new HashSet<>();
  private List<List<History.Point>> lines = List.of();
  private Snapshot latest;
  private double mouse = -1.0;
  private long from;
  private long to;
  private long lastRead;
  private long span = 60000L;
  private long epoch;
  private boolean paused;
  private boolean failed;
  private double ceiling = 100.0;

  LivePlot(MainController c, LivePlot.Mode mode, int min, String key, String color) {
    this.c = c;
    this.mode = mode;
    this.ids = new String[] {key};
    this.colors = new String[] {color};
    this.setMinSize(0.0, min);
    this.setPrefHeight(min);
    this.setMaxSize(Double.MAX_VALUE, Double.MAX_VALUE);
    this.getChildren().add(this.canvas);
    this.getStyleClass().add("livePlot");
    if (mode == LivePlot.Mode.AXES || mode == LivePlot.Mode.GRID) {
      this.setOnMouseMoved(
          e -> {
            this.mouse = e.getX();
            this.draw();
            if (!this.tip.getText().isBlank()) {
              this.tip.show(this, e.getScreenX() + 12.0, e.getScreenY() + 9.0);
            } else {
              this.tip.hide();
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

  LivePlot compare(String key, String color) {
    this.ids = new String[] {this.ids[0], key};
    this.colors = new String[] {this.colors[0], color};
    return this;
  }

  void source(String key, String color) {
    this.colors[0] = color;
    if (!this.ids[0].equals(key)) {
      this.ids[0] = key;
      this.reset();
    }
  }

  void period(long ms) {
    this.span = ms;
    this.reset();
    if (this.latest != null) {
      this.update(this.latest);
    }
  }

  void freeze(boolean stop) {
    this.paused = stop;
    if (!stop && this.latest != null) {
      this.update(this.c.app.monitor.latest());
    }
  }

  private void reset() {
    this.epoch++;
    this.recorded.clear();
    this.fetching.clear();
    this.lastRead = 0L;
    this.failed = false;
  }

  @Override
  protected void layoutChildren() {
    this.canvas.setWidth(this.getWidth());
    this.canvas.setHeight(this.getHeight());
    this.draw();
  }

  void update(Snapshot s) {
    if (!this.paused || this.latest == null) {
      this.latest = s;
      this.to = s.time();
      this.from = this.to - this.span;
      if (this.span > 60000L
          && this.to > 0L
          && this.fetching.isEmpty()
          && (this.lastRead == 0L || this.to - this.lastRead >= 30000L)) {
        this.lastRead = this.to;
        long seq = this.epoch;

        for (String id : this.ids) {
          this.fetching.add(id);
          this.c
              .app
              .db
              .trace(id, this.from, this.to)
              .whenComplete(
                  (data, err) ->
                      Platform.runLater(
                          () -> {
                            if (this.epoch == seq) {
                              this.fetching.remove(id);
                              if (this.getScene() != null) {
                                if (err == null) {
                                  this.recorded.put(id, data);
                                } else {
                                  this.failed = true;
                                }

                                if (this.fetching.isEmpty() && !this.paused) {
                                  this.merge();
                                }
                              }
                            }
                          }));
        }
      }

      this.merge();
    }
  }

  private void merge() {
    List<List<History.Point>> next = new ArrayList<>();
    boolean temp = this.ids[0].endsWith(".temp");
    boolean rate = this.ids[0].startsWith("net.");
    double high = 0.0;

    for (String id : this.ids) {
      List<History.Point> live = this.c.app.monitor.history.points(id);
      List<History.Point> data = new ArrayList<>();
      long cutoff = live.isEmpty() ? Long.MAX_VALUE : live.getFirst().time();

      for (History.Point p : this.recorded.getOrDefault(id, List.of())) {
        if (p.time() >= this.from && p.time() < cutoff && p.time() <= this.to) {
          data.add(p);
        }
      }

      for (History.Point p : live) {
        if (p.time() >= this.from && p.time() <= this.to) {
          data.add(p);
        }
      }

      next.add(data);

      for (History.Point p : data) {
        high = Math.max(high, p.value());
      }
    }

    this.lines = next;
    this.ceiling =
        rate
            ? Math.max(0.001, high * 1.15)
            : (temp ? Math.max(100.0, Math.ceil(high / 10.0) * 10.0) : 100.0);
    this.draw();
  }

  private Color color(String key) {
    return Color.web(key.startsWith("#") ? key : Ui.palette.color(key));
  }

  private void draw() {
    GraphicsContext g = this.canvas.getGraphicsContext2D();
    double w = this.getWidth();
    double h = this.getHeight();
    if (!(w < 5.0) && !(h < 5.0)) {
      g.clearRect(0.0, 0.0, w, h);
      boolean crt = this.mode == LivePlot.Mode.CRT;
      boolean axis = this.mode == LivePlot.Mode.AXES;
      boolean network = this.ids[0].startsWith("net.");
      double l = axis ? (network ? 94 : 49) : 2.0;
      double r = w - (axis ? 14 : 2);
      double t = axis ? 13.0 : 4.0;
      double b = h - (axis ? 28 : 3);
      double width = r - l;
      double height = b - t;
      if (!(width <= 0.0) && !(height <= 0.0)) {
        String unit =
            this.ids[0].endsWith(".temp") ? " °C" : (network ? " " + Text.t("netMb") : " %");
        double base = 0.0;
        if (this.mode == LivePlot.Mode.MINI && !this.ids[0].startsWith("net.")) {
          double low = Double.POSITIVE_INFINITY;
          double high = 0.0;

          for (List<History.Point> data : this.lines) {
            for (History.Point point : data) {
              low = Math.min(low, point.value());
              high = Math.max(high, point.value());
            }
          }

          if (Double.isFinite(low)) {
            base = Math.max(0.0, low - 6.0);
            this.ceiling = Math.max(base + 12.0, high + 5.0);
          }
        }

        g.setFont(Font.font("System", 11.0));
        g.setLineWidth(1.0);
        Color sub = this.color("sub");
        Color grid = this.color("border");
        if (this.mode != LivePlot.Mode.MINI) {
          int steps = crt ? 7 : 4;

          for (int i = 0; i <= steps; i++) {
            double y = Math.round(b - height * i / steps) + 0.5;
            g.setStroke(crt ? Color.web("#133BF0") : grid);
            if (!crt) {
              g.setLineDashes(4.0, 4.0);
            }

            g.strokeLine(l, y, r, y);
            g.setLineDashes();
            if (axis) {
              g.setFill(sub);
              g.setTextAlign(TextAlignment.RIGHT);
              g.fillText(
                  Text.num(this.ceiling * i / steps * (network ? 8.388608 : 1.0)) + unit,
                  l - 9.0,
                  y + 3.0,
                  l - 11.0);
            }
          }

          int count =
              crt ? Math.max(10, (int) (width / 23.0)) : Math.clamp((int) (width / 98.0), 3, 6);

          for (int i = 0; i <= count; i++) {
            double x = Math.round(l + width * i / count) + 0.5;
            if (axis && this.to > 0L) {
              g.setFill(sub);
              g.setTextAlign(
                  i == 0
                      ? TextAlignment.LEFT
                      : (i == count ? TextAlignment.RIGHT : TextAlignment.CENTER));
              g.fillText(
                  Text.time(
                      this.from + this.span * i / count,
                      this.span < 3600000L ? "HH:mm:ss" : "HH:mm"),
                  x,
                  h - 6.0);
            } else {
              g.strokeLine(x, t, x, b);
            }
          }
        }

        String info = "";
        if (this.mouse >= l && this.mouse <= r) {
          info = Text.time((long) (this.from + (this.mouse - l) * this.span / width), "HH:mm:ss");
          g.setStroke(sub);
          g.setLineWidth(1.0);
          g.strokeLine(this.mouse, t, this.mouse, b);
        }

        boolean any = false;
        long gap =
            this.span > 60000L
                ? Math.max(this.c.cfg.number("record", 10, 1, 300) * 3000L, this.span / 450L)
                : Math.max(2200L, this.c.cfg.pollMillis() * 3L);

        for (int k = 0; k < this.lines.size(); k++) {
          List<History.Point> points = this.lines.get(k);
          if (!points.isEmpty()) {
            any = true;
            Color stroke = this.color(this.colors[k]);
            LinearGradient paint =
                new LinearGradient(
                    0.0,
                    t,
                    0.0,
                    b,
                    false,
                    CycleMethod.NO_CYCLE,
                    new Stop(0.0, stroke.deriveColor(0.0, 1.0, 1.0, 0.48)),
                    new Stop(1.0, stroke.deriveColor(0.0, 1.0, 1.0, 0.045)));
            double nearest = Double.MAX_VALUE;
            double nearVal = 0.0;
            double nearY = 0.0;
            double nearX = 0.0;
            int start = 0;

            for (int j = 1; j <= points.size(); j++) {
              if (j >= points.size() || points.get(j).time() - points.get(j - 1).time() > gap) {
                int n = j - start;
                double[] xx = new double[n + 2];
                double[] yy = new double[n + 2];

                for (int i = 0; i < n; i++) {
                  History.Point p = points.get(start + i);
                  xx[i] = l + (p.time() - this.from) * width / this.span;
                  yy[i] =
                      b - Math.clamp((p.value() - base) / (this.ceiling - base), 0.0, 1.0) * height;
                  double distance = Math.abs(xx[i] - this.mouse);
                  if (distance < nearest) {
                    nearest = distance;
                    nearVal = p.value();
                    nearY = yy[i];
                    nearX = xx[i];
                  }
                }

                if (!crt && n > 1) {
                  xx[n] = xx[n - 1];
                  xx[n + 1] = xx[0];
                  yy[n] = yy[n + 1] = b;
                  g.setFill(paint);
                  g.fillPolygon(xx, yy, n + 2);
                }

                g.setLineWidth(crt ? 3.0 : (this.mode == LivePlot.Mode.MINI ? 1.9 : 2.25));
                g.setStroke(stroke);
                g.strokePolyline(xx, yy, n);
                g.setFill(stroke);
                if (n == 1 || axis && j == points.size()) {
                  g.fillOval(xx[n - 1] - 2.5, yy[n - 1] - 2.5, 5.0, 5.0);
                }

                start = j;
              }
            }

            if (!info.isEmpty() && nearest <= Math.max(8.0, width * gap / this.span)) {
              g.fillOval(nearX - 3.0, nearY - 3.0, 6.0, 6.0);
              info =
                  info
                      + "\n"
                      + (network
                          ? Text.t(k == 0 ? "download" : "upload") + "  "
                          : (this.ids.length > 1 ? (k == 0 ? "CPU  " : "GPU  ") : ""))
                      + Text.num(nearVal * (network ? 8.388608 : 1.0))
                      + unit;
            }
          }
        }

        this.tip.setText(info.contains("\n") ? info : "");
        if (!any && this.mode != LivePlot.Mode.MINI || this.failed) {
          g.setFill(crt ? Color.YELLOW : sub);
          g.setTextAlign(TextAlignment.CENTER);
          g.fillText(
              Text.t(this.failed ? "noRecord" : (this.to == 0L ? "trendWait" : "na")),
              (l + r) / 2.0,
              this.failed ? t + 10.0 : (t + b) / 2.0,
              width - 5.0);
        }
      }
    }
  }

  enum Mode {
    MINI,
    AXES,
    CRT,
    GRID;
  }
}
