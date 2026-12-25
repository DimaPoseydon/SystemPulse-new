package io.systempulse.report;

import io.systempulse.dto.Snapshot;
import io.systempulse.model.Reading;
import io.systempulse.safety.Guard;
import java.util.DoubleSummaryStatistics;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

public final class Thermals {
  private Thermals() {}

  static boolean valid(Double n) {
    return n != null && Double.isFinite(n) && n > 0.0 && n < 150.0;
  }

  public static Map<String, Double> snapshot(Snapshot s) {
    Map<String, Double> result = new LinkedHashMap<>();

    for (Reading r : s.readings().values()) {
      if ("°C".equals(r.unit()) && valid(r.value()) && Guard.measured(s, r.id())) {
        String group = r.group();
        if (group.equals("board")) {
          String desc = (r.id() + " " + r.label()).toLowerCase(Locale.ROOT);
          if (desc.matches(".*(dimm|/ram/|/memory/|/memory-|\\bddr[345]\\b).*")) {
            group = "ram";
          }
        }

        switch (group) {
          case "cpu":
          case "gpu":
          case "disk":
          case "board":
          case "ram":
          case "battery":
            result.merge(group + ".temp", r.value(), Math::max);
            if (r.label().matches("diskTemp#[0-9]{1,4}")) {
              result.merge("disk.physical." + r.label().substring(9), r.value(), Math::max);
            }
        }
      }
    }

    return result;
  }

  public static void collect(Snapshot s, Map<String, DoubleSummaryStatistics> stats) {
    snapshot(s)
        .forEach(
            (id, n) -> {
              String key =
                  switch (id) {
                    case "cpu.temp", "gpu.temp", "disk.temp" -> id + ".hottest";
                    default -> id;
                  };
              stats.computeIfAbsent(key, k -> new DoubleSummaryStatistics()).accept(n);
            });
  }
}
