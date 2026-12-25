package io.systempulse.stress;

import io.systempulse.model.Fact;
import java.util.List;
import java.util.Map;

public record TestResult(
    TestPlan plan,
    long start,
    long finish,
    String reason,
    List<String> errors,
    List<Fact> computer,
    List<TestResult.Sample> samples,
    Map<String, TestResult.Summary> temperatures,
    TestResult.Coverage coverage,
    Map<String, TestResult.Peak> peaks) {
  public TestResult {
    peaks = peaks == null ? Map.of() : Map.copyOf(peaks);
  }

  public TestResult(
      TestPlan plan,
      long start,
      long finish,
      String reason,
      List<String> errors,
      List<Fact> computer,
      List<TestResult.Sample> samples,
      Map<String, TestResult.Summary> temperatures) {
    this(plan, start, finish, reason, errors, computer, samples, temperatures, null, Map.of());
  }

  public long durationSeconds() {
    return Math.max(0L, this.finish - this.start) / 1000L;
  }

  public record Coverage(long written, long verified, long required) {
    public boolean complete() {
      return this.required > 0L && this.written >= this.required && this.verified >= this.required;
    }
  }

  public record Peak(String id, String label, long time, double value, int limit) {}

  public record Sample(long time, Map<String, Double> values) {}

  public record Summary(double min, double average, double max) {}
}
