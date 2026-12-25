package io.systempulse.dto;

import io.systempulse.model.Fact;
import io.systempulse.model.Reading;
import io.systempulse.util.Text;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public record Snapshot(
    long time,
    Map<String, Reading> readings,
    List<Fact> facts,
    List<ProcessRow> processes,
    long nanos,
    Map<String, Long> sampledAt,
    Map<String, String> identities) {
  public Snapshot(
      long time, Map<String, Reading> readings, List<Fact> facts, List<ProcessRow> processes) {
    this(time, readings, facts, processes, System.nanoTime(), Map.of(), Map.of());
  }

  public Snapshot {
    readings = Collections.unmodifiableMap(new LinkedHashMap<>(readings));
    facts = List.copyOf(facts);
    processes = List.copyOf(processes);
    sampledAt = Map.copyOf(sampledAt);
    identities = Map.copyOf(identities);
  }

  public Double value(String id) {
    Reading m = this.readings.get(id);
    return m == null ? null : m.value();
  }

  public String fact(String key) {
    return this.facts.stream()
        .filter(f -> f.label().equals(key))
        .findFirst()
        .map(Fact::display)
        .orElse(Text.t("na"));
  }

  public static Snapshot empty() {
    return new Snapshot(0L, Map.of(), List.of(), List.of());
  }
}
