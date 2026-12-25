package io.systempulse.controller;

import io.systempulse.dto.Snapshot;
import io.systempulse.monitoring.History;
import io.systempulse.stress.StressEngine;
import io.systempulse.stress.TestResult;
import io.systempulse.util.Text;
import io.systempulse.view.Plot;
import io.systempulse.view.Ui;
import java.util.ArrayList;
import java.util.DoubleSummaryStatistics;
import java.util.List;
import java.util.Objects;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.scene.shape.Circle;
import javafx.util.StringConverter;

final class TestCharts {
  private static final TestCharts.Metric CPU = new TestCharts.Metric("cpu.load", "CPU");
  private static final TestCharts.Metric RAM = new TestCharts.Metric("ram.load", "RAM");
  private static final TestCharts.Metric GPU = new TestCharts.Metric("gpu.load", "GPU");
  private static final TestCharts.Metric DISK = new TestCharts.Metric("disk.busy", "allDrives");
  private final MainController c;
  private final Plot load = new Plot(135, false);
  private final Plot detail = new Plot(135, false);
  private final HBox loadLegend = Ui.row(14.0);
  private final HBox detailLegend = Ui.row(14.0);
  private final Label mode = Ui.label("", "tiny muted");
  private final ComboBox<String> picker = new ComboBox<>();
  private final Label unit = Ui.label("", "tiny muted");
  private long lastTime = -1L;
  private long lastRun = -1L;
  private String lastChoice = "";
  private String lastKind = "";
  private boolean auto = true;
  private boolean previous;
  private long previousId;
  private final Button switchView =
      Ui.button("", null, "small", () -> this.previous = !this.previous);
  private String lastDrive;

  TestCharts(MainController c) {
    this.c = c;
    this.picker.getItems().setAll("temperatures", "clocks", "diskIO", "watts", "batchRate");
    this.picker.setConverter(
        new StringConverter<String>() {
          public String toString(String key) {
            return Text.t(key);
          }

          public String fromString(String value) {
            return TestCharts.this.picker.getValue();
          }
        });
    this.picker.setPrefWidth(182.0);
    this.picker.setOnAction(e -> this.auto = false);
    this.load.setId("loadChart");
    this.detail.setId("detailChart");
  }

  HBox view() {
    HBox header =
        Ui.row(8.0, Ui.label(Text.t("workload"), "h2"), Ui.gap(), this.mode, this.switchView);
    this.switchView.setId("switchChart");
    header.setMinHeight(34.0);
    VBox a = Ui.style(Ui.panel(header, this.loadLegend, this.load), "chartPanel");
    VBox b =
        Ui.style(
            Ui.panel(Ui.row(8.0, this.picker, Ui.gap(), this.unit), this.detailLegend, this.detail),
            "chartPanel");
    return Ui.row(16.0, Ui.equal(a), Ui.equal(b));
  }

  void update(Snapshot s, StressEngine.Trace trace, String kind, String drive) {
    boolean completed = trace != null && trace.reason() != null;
    if (!completed || this.previousId != trace.start()) {
      this.previous = false;
      this.previousId = completed ? trace.start() : 0L;
    }

    this.switchView.setVisible(completed);
    this.switchView.setManaged(completed);
    this.switchView.setText(Text.t(this.previous ? "viewLive" : "viewLast"));
    this.mode.setText(
        Text.t(
            this.previous
                ? "lastResult"
                : (trace != null && !completed ? "testWindow" : "preview")));
    this.render(s, completed && !this.previous ? null : trace, kind, drive);
  }

  private void render(Snapshot s, StressEngine.Trace trace, String kind, String drive) {
    if (trace != null) {
      drive = trace.plan().drive();
    }

    List<TestResult.Sample> series = trace == null ? null : trace.samples();
    if (trace != null) {
      kind = trace.plan().kind().name();
    }

    long end = series == null ? s.time() : series.getLast().time();
    long run = trace == null ? 0L : trace.start();
    if (!this.lastKind.equals(kind) || run != this.lastRun) {
      this.auto = true;
    }

    if (this.auto) {
      String key =
          !kind.equals("DISK") || trace != null && this.value(s, trace, "disk.read") == null
              ? (this.value(s, trace, kind.equals("GPU") ? "gpu.temp" : "cpu.temp") != null
                  ? "temperatures"
                  : (trace == null ? "clocks" : "batchRate"))
              : "diskIO";
      if (!key.equals(this.picker.getValue())) {
        this.picker.setValue(key);
      }

      this.auto = true;
    }

    String choice = this.picker.getValue();
    if (!Objects.equals(this.lastDrive, drive)
        || end != this.lastTime
        || run != this.lastRun
        || !this.lastChoice.equals(choice)
        || !this.lastKind.equals(kind)) {
      this.lastDrive = drive;
      this.lastTime = end;
      this.lastRun = run;
      this.lastChoice = choice;
      this.lastKind = kind;
      long from =
          trace == null
              ? end - 60000L
              : Math.max(end - 120000L, Math.min(end - 5000L, series.getFirst().time()));
      List<TestCharts.Metric> metrics =
          kind.equals("DISK") ? List.of(DISK, CPU, RAM) : List.of(CPU, RAM, GPU);
      this.draw(this.load, this.loadLegend, metrics, "%", from, end, s, trace);

      String u =
          switch (choice) {
            case "temperatures" -> "°C";
            case "diskIO" -> "MiB/s";
            case "watts" -> "W";
            case "batchRate" -> Text.t("batchesPerSec");
            default -> "MHz";
          };
      Double maximum = this.value(s, trace, "disk.temp");
      this.unit.setText(
          choice.equals("diskIO")
              ? Text.t("allDrives") + " · " + u
              : (choice.equals("temperatures") && kind.equals("DISK") && maximum != null
                  ? Text.t("max") + " · " + Text.t("allDrives") + " " + Text.num(maximum) + " " + u
                  : u));

      List<TestCharts.Metric> secondary =
          switch (choice) {
            case "temperatures" ->
                List.of(
                    new TestCharts.Metric("cpu.temp", "CPU"),
                    new TestCharts.Metric("gpu.temp", "GPU"),
                    kind.equals("DISK")
                        ? new TestCharts.Metric(
                            "disk.mount." + drive, "drive#" + Objects.toString(drive, "—"), "disk")
                        : new TestCharts.Metric("disk.temp", "drive"));
            case "diskIO" ->
                List.of(
                    new TestCharts.Metric("disk.read", "read"),
                    new TestCharts.Metric("disk.write", "write", "cpu"));
            case "batchRate" ->
                List.of(
                    new TestCharts.Metric(
                        "test.batchesPerSecond",
                        kind,
                        kind.equals("GPU")
                            ? "gpu"
                            : (kind.equals("DISK")
                                ? "disk"
                                : (kind.equals("RAM") ? "ram" : "cpu"))));
            case "watts" ->
                List.of(
                    new TestCharts.Metric("cpu.power", "CPU"),
                    new TestCharts.Metric("gpu.power", "GPU"));
            default ->
                List.of(
                    new TestCharts.Metric("cpu.freq", "CPU"),
                    new TestCharts.Metric("gpu.freq", "GPU"));
          };
      this.draw(this.detail, this.detailLegend, secondary, u, from, end, s, trace);
    }
  }

  private Double value(Snapshot snapshot, StressEngine.Trace trace, String key) {
    return trace == null ? snapshot.value(key) : trace.samples().getLast().values().get(key);
  }

  private void draw(
      Plot plot,
      HBox legend,
      List<TestCharts.Metric> metrics,
      String unit,
      long from,
      long end,
      Snapshot snapshot,
      StressEngine.Trace trace) {
    List<Plot.Line> lines = new ArrayList<>();
    legend.getChildren().clear();
    legend.setMinHeight(19.0);

    for (TestCharts.Metric m : metrics) {
      List<History.Point> pts =
          trace == null
              ? this.c.app.monitor.history.points(m.id())
              : trace.samples().stream()
                  .filter(sample -> sample.values().containsKey(m.id()))
                  .map(sample -> new History.Point(sample.time(), sample.values().get(m.id())))
                  .toList();
      Double v = this.value(snapshot, trace, m.id());
      if (v != null || !pts.isEmpty() || plot != this.detail) {
        String name = Text.t(m.label());
        String ink = m.ink();
        Circle dot = Ui.dot(ink);
        Label metric =
            Ui.label(
                name + "  " + (v == null ? "—" : Text.num(v) + (unit.equals("%") ? "%" : "")),
                "small h3");
        HBox entry = Ui.row(6.0, dot, metric);
        DoubleSummaryStatistics stats =
            pts.stream()
                .filter(p -> p.time() >= from && p.time() <= end)
                .mapToDouble(History.Point::value)
                .summaryStatistics();
        if (stats.getCount() > 0L) {
          Ui.tip(
              entry,
              Text.t("avg")
                  + " "
                  + Text.num(stats.getAverage())
                  + " "
                  + unit
                  + "    "
                  + Text.t("max")
                  + " "
                  + Text.num(stats.getMax())
                  + " "
                  + unit);
        }

        legend.getChildren().add(entry);
        lines.add(new Plot.Line(name, ink, pts));
      }
    }

    if (legend.getChildren().isEmpty()) {
      legend.getChildren().add(Ui.label(Text.t("reasonMissing"), "muted small"));
    }

    plot.cadence(500L);
    plot.data(lines, from, end, unit, 0.0);
  }

  private record Metric(String id, String label, String ink) {
    Metric(String id, String label) {
      this(id, label, id);
    }
  }
}
