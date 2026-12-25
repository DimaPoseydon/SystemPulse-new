package io.systempulse.controller;

import io.systempulse.config.Settings;
import io.systempulse.dto.Snapshot;
import io.systempulse.util.Text;
import java.util.ArrayList;
import java.util.List;

record Health(
    Integer score,
    String state,
    String focus,
    String tone,
    String included,
    String missing,
    boolean stale) {
  private static final List<String> INPUTS =
      List.of("cpu.temp", "gpu.temp", "disk.temp", "ram.load", "disk.load");

  static boolean old(Snapshot s, Settings cfg, long now) {
    return s.time() > 0L && now - s.nanos() > Math.max(4000L, 3L * cfg.pollMillis()) * 1000000L;
  }

  static Double value(Snapshot s, String id, Settings cfg, long now) {
    if (s.time() != 0L && !old(s, cfg, now)) {
      Long at = s.sampledAt().get(id);
      if (at != null && now - at > Math.max(4000L, 3L * cfg.pollMillis()) * 1000000L) {
        return null;
      }

      Double v = id.equals("cpu.temp") ? CpuTemperature.measured(s) : s.value(id);
      if (v != null && Double.isFinite(v) && !(v < 0.0)) {
        if (!id.endsWith(".temp") || !(v <= 0.0) && !(v >= 150.0)) {
          return id.endsWith(".load") && v > 100.0 ? null : v;
        } else {
          return null;
        }
      } else {
        return null;
      }
    } else {
      return null;
    }
  }

  static Health read(Snapshot s, Settings cfg, long now) {
    List<String> used = new ArrayList<>();
    List<String> absent = new ArrayList<>();
    boolean cpu = false;
    double reserve = Double.POSITIVE_INFINITY;
    double loss = 0.0;
    String focus = "cpu.temp";

    for (String id : INPUTS) {
      Double v = value(s, id, cfg, now);

      String label =
          Text.t(
              switch (id) {
                case "cpu.temp" -> "ratingCPU";
                case "gpu.temp" -> "ratingGPU";
                case "disk.temp" -> "ratingDisk";
                case "ram.load" -> "ramChart";
                default -> "diskChart";
              });
      if (v == null) {
        absent.add(label);
      } else {
        if (id.equals("cpu.temp")) {
          cpu = true;
        }

        if (id.endsWith(".temp")) {
          int limit = cfg.limit(id.split("\\.")[0]);
          double margin = limit - v;
          used.add(label + "   " + Text.num(v) + " / " + limit + " °C");
          if (margin < reserve) {
            reserve = margin;
            if (margin <= 10.0) {
              focus = id;
            }
          }
        } else {
          loss += Math.max(0.0, v - 90.0) * 2.0;
          used.add(label + "   " + Text.num(v) + " %");
        }
      }
    }

    boolean stale = old(s, cfg, now);
    double heat = reserve <= 0.0 ? 50.0 - 2.0 * reserve : Math.max(0.0, (20.0 - reserve) * 1.5);
    Integer score = cpu ? Math.clamp(Math.round(100.0 - heat - loss), 0, 100) : null;
    String state =
        stale
            ? "rateStale"
            : (reserve <= 0.0
                ? "rateHot"
                : (reserve <= 10.0
                    ? "rateWarm"
                    : (loss > 0.0
                        ? "rateUsed"
                        : (!cpu
                            ? "rateWait"
                            : (absent.isEmpty() && score >= 95 ? "ratedGreat" : "rated")))));
    String tone =
        reserve <= 0.0
            ? "bad"
            : (!(reserve <= 10.0) && !(loss > 0.0) ? (!cpu ? "sub" : "good") : "warn");
    return new Health(
        score, state, focus, tone, String.join("\n", used), String.join(", ", absent), stale);
  }

  String headline() {
    String description = Text.t(this.state);
    String suffix;
    if (!this.state.equals("rateHot") && !this.state.equals("rateWarm")) {
      suffix = "";
    } else {
      suffix =
          " · "
              + switch (this.focus) {
                case "gpu.temp" -> "GPU";
                case "disk.temp" -> Text.t("drive");
                default -> "CPU";
              };
    }

    return description + suffix;
  }

  String note() {
    if (this.stale) {
      return Text.t("rateStale");
    } else if (this.state.equals("rateHot") || this.state.equals("rateWarm")) {
      return Text.t("ratingSensors");
    } else if (this.state.equals("rateUsed")) {
      return Text.t("ramChart") + " / " + Text.t("diskChart");
    } else {
      return this.score == null
          ? Text.t("rateNeed")
          : Text.t(this.missing.isBlank() ? "rateOk" : "ratePartial");
    }
  }

  String description() {
    return Text.t("rateNote")
        + "\n\n"
        + Text.t("rateFormula")
        + (this.included.isEmpty() ? "" : "\n\n" + Text.t("rateTaken") + "\n" + this.included)
        + (this.missing.isEmpty() ? "" : "\n\n" + Text.t("rateMissing") + "\n" + this.missing);
  }
}
