package io.systempulse.report;

import static io.systempulse.util.Text.*;

import io.systempulse.dto.Snapshot;
import io.systempulse.model.Fact;
import io.systempulse.model.Reading;
import io.systempulse.stress.TestResult;
import java.util.*;

/** Additional data for full exports only. A snapshot does not include processes or internal IDs. */
record FullReport(
    List<Row> rows, TestResult test, List<Fact> facts, Map<String, Reading> readings) {
  record Row(String group, String name, String value) {}

  private static void addFacts(List<Row> rows, List<Fact> facts) {
    for (var fact : facts) rows.add(new Row(t(fact.group()), t(fact.label()), fact.display()));
  }

  static FullReport system(Snapshot snapshot) {
    var rows = new ArrayList<Row>();
    addFacts(rows, snapshot.facts());
    for (var r : snapshot.readings().values())
      rows.add(
          new Row(t("sensors") + " · " + t(r.group()), r.name(), r.display() + " · " + r.hint()));
    return new FullReport(List.copyOf(rows), null, snapshot.facts(), snapshot.readings());
  }

  static FullReport test(TestResult run) {
    var rows = new ArrayList<Row>();
    var p = run.plan();
    String result = t("result");
    rows.add(new Row(result, t("kind"), t(p.kind().name())));
    rows.add(new Row(result, t("startTime"), date(run.start())));
    rows.add(new Row(result, t("endTime"), date(run.finish())));
    rows.add(new Row(result, t("actualDuration"), duration(run.durationSeconds())));
    rows.add(new Row(result, t("reason"), t(run.reason())));
    rows.add(
        new Row(
            result,
            t("errors"),
            run.errors().isEmpty() ? t("noErrors") : String.join(" · ", run.errors())));
    rows.add(new Row(result, t("sampleCount"), Integer.toString(run.samples().size())));
    if (run.coverage() != null) {
      var c = run.coverage();
      rows.add(
          new Row(
              result,
              t("coverageBytes"),
              size(c.written()) + " / " + size(c.verified()) + " / " + size(c.required())));
    }
    String settings = t("settings");
    rows.add(new Row(settings, t("seconds"), "" + p.seconds()));
    rows.add(new Row(settings, t("intensity"), "" + p.intensity()));
    rows.add(new Row(settings, t("threads"), "" + p.threads()));
    if (p.memory()) rows.add(new Row(settings, t("memoryMiB"), "" + p.memoryMiB()));
    rows.add(new Row(settings, t("cpuLimit"), "" + p.cpuLimit()));
    rows.add(new Row(settings, t("gpuLimit"), "" + p.gpuLimit()));
    rows.add(new Row(settings, t("diskLimit"), "" + p.diskLimit()));
    rows.add(new Row(settings, t("logSeconds"), "" + p.logSeconds()));
    rows.add(new Row(settings, t("minFreeMiB"), "" + p.minFreeMiB()));
    if (p.disk()) {
      rows.add(new Row(settings, t("drive"), p.drive()));
      rows.add(new Row(settings, t("minDiskMiB"), "" + p.minDiskMiB()));
    }
    new TreeMap<>(run.temperatures())
        .forEach(
            (id, stats) ->
                rows.add(
                    new Row(
                        t("tempStats"),
                        ReportMetric.of(id).name(),
                        num(stats.min())
                            + " / "
                            + num(stats.average())
                            + " / "
                            + num(stats.max())
                            + " °C")));
    new TreeMap<>(run.peaks())
        .forEach(
            (group, peak) ->
                rows.add(
                    new Row(
                        t("peakLimit"),
                        t(group) + " · " + t(peak.label()),
                        num(peak.value()) + " / " + peak.limit() + " °C · " + date(peak.time()))));
    addFacts(rows, run.computer());
    return new FullReport(List.copyOf(rows), run, null, null);
  }

  record Point(long time, double value) {}

  record Chart(String id, List<Point> points, double max) {
    String caption() {
      return ReportMetric.of(id).title()
          + "   ·   0 – "
          + num(max)
          + "   ·   "
          + time(points.getFirst().time(), "HH:mm:ss")
          + " – "
          + time(points.getLast().time(), "HH:mm:ss");
    }

    double x(Point point) {
      long start = points.getFirst().time();
      return (point.time() - start) / (double) Math.max(1L, points.getLast().time() - start);
    }

    double y(Point point) {
      return Math.clamp(point.value() / max, 0.0, 1.0);
    }
  }

  List<Chart> charts() {
    if (test == null) return List.of();
    Map<String, List<Point>> traces = new TreeMap<>();
    for (var sample : test.samples()) {
      sample
          .values()
          .forEach(
              (key, value) -> {
                if (value != null && Double.isFinite(value))
                  traces
                      .computeIfAbsent(key, k -> new ArrayList<>())
                      .add(new Point(sample.time(), value));
              });
    }
    List<Chart> charts = new ArrayList<>();
    traces.forEach(
        (id, points) -> {
          points.sort(Comparator.comparingLong(Point::time));
          double peak = points.stream().mapToDouble(Point::value).max().orElse(0);
          charts.add(new Chart(id, points, peak > 0 ? peak : 1));
        });
    return charts;
  }
}
