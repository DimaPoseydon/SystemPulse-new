package io.systempulse.report;

import io.systempulse.dto.Snapshot;
import io.systempulse.model.Fact;
import io.systempulse.safety.Guard;
import io.systempulse.stress.TestPlan;
import io.systempulse.stress.TestResult;
import io.systempulse.util.Text;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;

public record BriefReport(
    String headline,
    String advice,
    String tone,
    String title,
    String date,
    List<BriefReport.Temperature> temperatures,
    List<BriefReport.Item> details,
    boolean test) {
  private static void max(Map<String, Double> values, String key, Double v) {
    if (Thermals.valid(v)) {
      values.merge(key, v, Math::max);
    }
  }

  private static List<BriefReport.Temperature> table(TestResult r, Map<String, Double> temps) {
    TestPlan p = r == null ? null : r.plan();
    Map<String, String> labels = new LinkedHashMap<>();
    labels.put("cpu.temp", Text.t("reportCpuTemp"));
    labels.put("gpu.temp", Text.t("reportGpuTemp"));
    List<String> disks =
        temps.keySet().stream()
            .filter(k -> k.matches("disk\\.physical\\.[0-9]+"))
            .sorted(Comparator.comparingInt(k -> Integer.parseInt(k.substring(14))))
            .toList();
    String target = p != null && p.disk() ? "disk.mount." + p.drive() : null;
    if (target != null) {
      labels.put(target, ReportMetric.of(target).name());
    }

    double diskMax = temps.getOrDefault("disk.temp", 0.0);
    double known = target == null ? 0.0 : temps.getOrDefault(target, 0.0);
    if (disks.size() > 1) {
      for (String key : disks) {
        labels.put(key, Text.t("drive") + " " + key.substring(14));
        known = Math.max(known, temps.get(key));
      }
    }

    if (known == 0.0 && (target == null || diskMax > 0.0) || diskMax > known) {
      labels.put(
          "disk.temp", Text.t(target == null && disks.size() < 2 ? "diskTemp" : "briefHottest"));
    }

    for (String id : List.of("ram", "board", "battery")) {
      if (temps.containsKey(id + ".temp") || id.equals("ram") && p != null && p.memory()) {

        labels.put(
            id + ".temp",
            Text.t(
                switch (id) {
                  case "ram" -> "briefMemory";
                  case "board" -> "briefBoard";
                  default -> "briefBattery";
                }));
      }
    }

    List<BriefReport.Temperature> rows = new ArrayList<>();
    List<String> required = p == null ? List.of() : Guard.requiredSensors(p);
    labels.forEach(
        (id, name) -> {
          String group = id.substring(0, id.indexOf('.'));
          Integer limit =
              p == null
                  ? null
                  : switch (group) {
                    case "cpu" -> p.cpuLimit();
                    case "gpu" -> p.gpuLimit();
                    case "disk" -> p.diskLimit();
                    default -> null;
                  };
          Double v = temps.get(id);
          boolean primary = required.contains(id);
          boolean gaps =
              primary
                  && (!r.temperatures().containsKey(id)
                      || r.samples().isEmpty()
                      || r.samples().stream()
                          .anyMatch(sample -> !Thermals.valid(sample.values().get(id))));
          String state = "briefOnly";
          String tone = "neutral";
          if (v == null) {
            state = "briefNone";
            if (primary) {
              tone = "warn";
            }
          } else if (limit != null && v >= limit.intValue()) {
            state = "briefAlarm";
            tone = "bad";
          } else if (limit != null && v >= limit - 5) {
            state = "briefWarm";
            tone = "warn";
          } else if (gaps) {
            state = "briefPartial";
            tone = "warn";
          } else if (limit != null && Guard.controlled(p, group)) {
            state = "briefNormal";
            tone = "positive";
          }

          rows.add(new BriefReport.Temperature(id, name, v, limit, Text.t(state), tone));
        });
    rows.sort(
        Comparator.comparingInt(
            x -> {
              return switch (x.tone()) {
                case "bad" -> 0;
                case "warn" -> 1;
                default -> 2;
              };
            }));
    return List.copyOf(rows);
  }

  private static BriefReport.Verdict verdict(TestResult r, List<BriefReport.Temperature> rows) {
    Assessment a = Assessment.of(r);
    String why = r.reason();
    Optional<BriefReport.Temperature> hit =
        rows.stream().filter(x -> x.reached() && Guard.controlled(r.plan(), x.group())).findFirst();
    if (why.equals("tooHot")) {
      return new BriefReport.Verdict("briefInitial", "briefInitialHint", "warn");
    }

    if (why.equals("heat") || hit.isPresent()) {
      return new BriefReport.Verdict("briefHot", "briefCool", "bad");
    }

    if (why.equals("smartWarning")) {
      return new BriefReport.Verdict("briefFail", "briefDisk", "bad");
    }

    if (a.level() == Assessment.Level.FAILED) {
      return new BriefReport.Verdict(
          "briefFail",
          r.errors().stream().anyMatch(s -> s.toLowerCase(Locale.ROOT).contains("mismatch"))
              ? "briefMismatch"
              : "briefStop",
          "bad");
    }

    if (a.level() == Assessment.Level.INCOMPLETE) {
      String message =
          switch (why) {
            case "manual" -> "briefManual";
            case "timeout", "lost" -> "briefSensor";
            case "workerTimeout" -> "briefWorker";
            case "closing",
                "gpuUnavailable",
                "gpuReadFailed",
                "volumeChanged",
                "noMemory",
                "lowSpace",
                "noCpu",
                "noGpuTemp",
                "noDiskTemp" ->
                why;
            case "incompleteCoverage" -> "briefCoverage";
            case "passed" ->
                (r.plan().memory() || r.plan().disk()) && r.coverage() == null
                    ? "legacyCoverage"
                    : (r.coverage() != null && !r.coverage().complete()
                        ? "briefCoverage"
                        : "notEnoughReadings");
            default -> "briefStop";
          };
      return new BriefReport.Verdict("briefInterrupted", message, "neutral");
    } else if (rows.stream().anyMatch(BriefReport.Temperature::reached)) {
      return new BriefReport.Verdict("briefNear", "briefOther", "warn");
    } else if (rows.stream().anyMatch(x -> x.close() && Guard.controlled(r.plan(), x.group()))) {
      return new BriefReport.Verdict("briefNear", "briefClose", "warn");
    } else if (a.level() != Assessment.Level.OK) {
      return new BriefReport.Verdict("briefData", "briefMissing", "warn");
    } else {
      return rows.stream().anyMatch(BriefReport.Temperature::close)
          ? new BriefReport.Verdict("briefNear", "briefClose", "warn")
          : new BriefReport.Verdict("briefPass", "briefGood", "positive");
    }
  }

  private static void specs(List<BriefReport.Item> list, List<Fact> facts) {
    for (String key : List.of("cpuModel", "gpuModel", "ramTotal", "drive#")) {
      String values =
          facts.stream()
              .filter(f -> key.endsWith("#") ? f.label().startsWith(key) : f.label().equals(key))
              .map(Fact::value)
              .filter(Objects::nonNull)
              .map(x -> x.replaceAll("[\\p{Cntrl}\\s]+", " ").strip())
              .filter(
                  x ->
                      !x.isBlank()
                          && !x.startsWith("@")
                          && !x.matches("(?i)unknown|n/a|none|-|null"))
              .distinct()
              .limit(2L)
              .collect(Collectors.joining(" · "));
      if (!values.isEmpty()) {
        var item =
            new BriefReport.Item(
                Text.t(
                    switch (key) {
                      case "cpuModel" -> "cpu";
                      case "gpuModel" -> "gpu";
                      case "ramTotal" -> "ram";
                      default -> "disk";
                    }),
                values);
        list.add(item);
      }
    }
  }

  private static void load(List<BriefReport.Item> items, Map<String, Double> values, boolean test) {
    ArrayList<String> parts = new ArrayList<>();

    for (String id : List.of("cpu.load", "gpu.load", "ram.load", "disk.busy")) {
      Double n = values.get(id);
      if (n != null && Double.isFinite(n) && n >= 0.0 && n <= 100.0) {
        parts.add(
            (id.startsWith("disk")
                    ? Text.t("briefDiskLoad")
                    : id.substring(0, 3).toUpperCase(Locale.ROOT))
                + " "
                + Text.num(n)
                + "%");
      }
    }

    if (!parts.isEmpty()) {
      items.add(
          new BriefReport.Item(
              Text.t(test ? "briefLoad" : "briefLoadNow"), String.join("   ·   ", parts)));
    }
  }

  public static BriefReport test(TestResult r) {
    TestPlan p = r.plan();
    Map<String, Double> temps = new HashMap<>();
    Map<String, Double> loads = new HashMap<>();
    r.temperatures()
        .forEach((key, stat) -> max(temps, key.replace(".temp.hottest", ".temp"), stat.max()));
    r.peaks().forEach((group, peak) -> max(temps, group + ".temp", peak.value()));

    for (TestResult.Sample sample : r.samples()) {
      sample
          .values()
          .forEach(
              (k, n) -> {
                if (!k.endsWith(".load") && !k.equals("disk.busy")) {
                  if (k.endsWith(".temp") || k.startsWith("disk.mount.")) {
                    max(temps, k, n);
                  }
                } else if (n != null && n >= 0.0 && n <= 100.0) {
                  loads.merge(k, n, Math::max);
                }
              });
    }

    List<BriefReport.Temperature> rows = table(r, temps);
    BriefReport.Verdict result = verdict(r, rows);
    ArrayList<BriefReport.Item> items = new ArrayList<>();
    load(items, loads, true);
    items.add(
        new BriefReport.Item(
            Text.t("briefDuration"),
            Text.duration(r.durationSeconds())
                + "   ·   "
                + Text.t("briefPower")
                + " "
                + p.intensity()
                + "%"));
    if (r.coverage() != null) {
      TestResult.Coverage c = r.coverage();
      items.add(
          new BriefReport.Item(
              Text.t("briefChecked"),
              Text.size(c.verified()) + (c.complete() ? "" : " / " + Text.size(c.required()))));
    }

    specs(items, r.computer());
    String headline = Text.t(result.title);
    String advice = Text.t(result.message);
    if (result.title.equals("briefHot")) {
      Optional<BriefReport.Temperature> hot =
          rows.stream().filter(x -> x.reached() && Guard.controlled(p, x.group())).findFirst();
      if (hot.isPresent()) {
        BriefReport.Temperature culprit = hot.get();

        headline =
            Text.t(
                switch (culprit.group()) {
                  case "cpu" -> "briefHotCpu";
                  case "gpu" -> "briefHotGpu";
                  default -> "briefHotDrive";
                });
        advice =
            Text.t("briefPeakNote")
                .replace("{peak}", culprit.value())
                .replace("{limit}", culprit.limit());
      }
    }

    return new BriefReport(
        headline,
        advice,
        result.tone,
        Text.t("briefHeadline") + " · " + Text.t(p.kind().name()),
        Text.date(r.start()),
        rows,
        List.copyOf(items),
        true);
  }

  public static BriefReport system(Snapshot s) {
    return system(s, Text.t("briefSummary"));
  }

  static BriefReport system(Snapshot s, String title) {
    ArrayList<BriefReport.Item> items = new ArrayList<>();
    Map<String, Double> loads = new HashMap<>();
    s.readings().forEach((k, m) -> loads.put(k, m.value()));
    load(items, loads, false);
    specs(items, s.facts());
    boolean disk = s.facts().stream().anyMatch(f -> "@smartWarning".equals(f.value()));
    return new BriefReport(
        Text.t(disk ? "smartWarning" : "exportSystem"),
        Text.t(disk ? "briefDisk" : "briefSnapshot"),
        disk ? "bad" : "neutral",
        title,
        Text.date(s.time()),
        table(null, Thermals.snapshot(s)),
        List.copyOf(items),
        false);
  }

  public record Item(String name, String value) {}

  public record Temperature(
      String id, String name, Double peakC, Integer limitC, String status, String tone) {
    public String group() {
      return this.id.substring(0, this.id.indexOf('.'));
    }

    private String number() {
      if (this.limitC != null) {
        for (int mark : new int[] {this.limitC, this.limitC - 5}) {
          if (this.peakC != mark && Math.abs(this.peakC - mark) < 0.05) {
            return BigDecimal.valueOf(this.peakC)
                .setScale(3, RoundingMode.DOWN)
                .stripTrailingZeros()
                .toPlainString();
          }
        }
      }

      return Text.num(this.peakC);
    }

    public String value() {
      return this.peakC == null ? "—" : this.number() + " °C";
    }

    public String limit() {
      return this.limitC == null ? "—" : this.limitC + " °C";
    }

    boolean reached() {
      return this.limitC != null && this.peakC != null && this.peakC >= this.limitC.intValue();
    }

    boolean close() {
      return this.limitC != null && this.peakC != null && this.peakC >= this.limitC - 5;
    }

    public String comparison() {
      return this.peakC == null
          ? this.status
          : (this.limitC == null ? this.value() : this.number() + " / " + this.limit());
    }
  }

  private record Verdict(String title, String message, String tone) {}
}
