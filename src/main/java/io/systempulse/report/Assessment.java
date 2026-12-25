package io.systempulse.report;

import io.systempulse.safety.Guard;
import io.systempulse.stress.TestPlan;
import io.systempulse.stress.TestResult;
import io.systempulse.util.Text;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public record Assessment(
    Assessment.Level level, String headline, String explanation, String evidence) {
  public static Assessment of(TestResult result) {
    TestPlan plan = result.plan();
    String reason = result.reason();
    ArrayList<String> missing = new ArrayList<>();
    ArrayList<String> peaks = new ArrayList<>();
    boolean hot = false;
    boolean warm = false;

    for (String id : Guard.requiredSensors(plan)) {
      String device =
          id.startsWith("cpu.") ? "CPU" : (id.startsWith("gpu.") ? "GPU" : Text.t("drive"));
      int limit =
          id.startsWith("cpu.")
              ? plan.cpuLimit()
              : (id.startsWith("gpu.") ? plan.gpuLimit() : plan.diskLimit());
      TestResult.Summary summary = result.temperatures().get(id);
      if (summary == null
          || !valid(summary.max())
          || !valid(summary.min())
          || result.samples().isEmpty()
          || result.samples().stream().anyMatch(s -> !valid(s.values().get(id)))) {
        missing.add(device);
      }

      if (summary != null && valid(summary.max())) {
        peaks.add(device + "  " + Text.num(summary.max()) + " / " + limit + " °C");
        hot |= summary.max() >= limit;
        warm |= summary.max() >= limit - 5;
      }
    }

    for (TestResult.Peak peak : result.peaks().values()) {
      TestResult.Summary summary = result.temperatures().get(peak.id());
      if (summary == null || !Guard.requiredSensors(plan).contains(peak.id())) {
        peaks.add(
            Text.t(peak.label())
                + "  "
                + Text.num(peak.value())
                + " / "
                + peak.limit()
                + " °C  "
                + Text.time(peak.time(), "HH:mm:ss"));
      }

      hot |= peak.value() >= peak.limit();
      warm |= peak.value() >= peak.limit() - 5;
    }

    List<String> facts = new ArrayList<>();
    TestResult.Coverage coverage = result.coverage();
    if (coverage == null && (plan.memory() || plan.disk()) && reason.equals("passed")) {
      reason = "legacyCoverage";
    }

    if (coverage != null) {
      facts.add(
          Text.t("bytesWritten")
              + " "
              + Text.size(coverage.written())
              + " · "
              + Text.t("bytesVerified")
              + " "
              + Text.size(coverage.verified())
              + " / "
              + Text.size(coverage.required()));
      if (!coverage.complete() && reason.equals("passed")) {
        reason = "incompleteCoverage";
      }
    }

    if (!peaks.isEmpty()) {
      facts.add(Text.t("peakLimit") + "   " + String.join("   ·   ", peaks));
    }

    if (!missing.isEmpty()) {
      facts.add(Text.t("limitedTemp") + "  " + String.join(", ", missing));
    }

    String evidence = String.join("    ·    ", facts);
    boolean mismatch =
        result.errors().stream().anyMatch(x -> x.toLowerCase(Locale.ROOT).contains("mismatch"));
    if (reason.equals("heat") || reason.equals("tooHot") || hot) {
      return new Assessment(
          Assessment.Level.FAILED, Text.t("verdictHot"), Text.t("checkCooling"), evidence);
    }

    if (reason.equals("smartWarning")) {
      return new Assessment(
          Assessment.Level.FAILED, Text.t("verdictDisk"), Text.t("checkDisk"), evidence);
    }

    if (mismatch) {
      return new Assessment(
          Assessment.Level.FAILED, Text.t("verdictError"), Text.t("checkMath"), evidence);
    }

    if (!reason.equals("passed")) {
      String advice =
          switch (reason) {
            case "manual", "closing" -> "retryFull";
            case "timeout", "lost", "noCpu", "noGpuTemp", "noDiskTemp" -> "retrySensors";
            case "workerTimeout" -> "retryWorker";
            case "noMemory", "lowSpace" -> "retryResources";
            case "legacyCoverage", "incompleteCoverage" -> "longerTest";
            case "volumeChanged" -> "retrySensors";
            case "gpuReadFailed", "gpuUnavailable" -> "retryGpu";
            default -> "checkLogs";
          };
      return new Assessment(
          Assessment.Level.INCOMPLETE,
          Text.t("verdictIncomplete"),
          Text.t(reason) + " · " + Text.t(advice),
          evidence);
    } else if (!result.errors().isEmpty()) {
      return new Assessment(
          Assessment.Level.FAILED, Text.t("verdictError"), Text.t("checkLogs"), evidence);
    } else if (result.samples().size() < 2
        || result.samples().getLast().time() <= result.samples().getFirst().time()) {
      return new Assessment(
          Assessment.Level.INCOMPLETE,
          Text.t("verdictIncomplete"),
          Text.t("notEnoughReadings"),
          evidence);
    } else if (warm) {
      return new Assessment(
          Assessment.Level.CAUTION, Text.t("verdictWarm"), Text.t("nearLimit"), evidence);
    } else {
      return !missing.isEmpty()
          ? new Assessment(
              Assessment.Level.CAUTION, Text.t("verdictLimited"), Text.t("limitedAdvice"), evidence)
          : new Assessment(Assessment.Level.OK, Text.t("verdictOK"), Text.t("okAdvice"), evidence);
    }
  }

  private static boolean valid(Double value) {
    return value != null && Double.isFinite(value) && value > 0.0 && value < 150.0;
  }

  public enum Level {
    OK,
    CAUTION,
    FAILED,
    INCOMPLETE;
  }
}
