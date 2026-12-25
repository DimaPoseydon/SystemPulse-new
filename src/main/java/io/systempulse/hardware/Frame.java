package io.systempulse.hardware;

import io.systempulse.dto.ProcessRow;
import io.systempulse.dto.Snapshot;
import io.systempulse.model.Fact;
import io.systempulse.model.Reading;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public final class Frame {
  public final long time = System.currentTimeMillis();
  public final long nanos = System.nanoTime();
  public final Map<String, Reading> values = new LinkedHashMap<>();
  public final List<Fact> facts = new ArrayList<>();
  public List<ProcessRow> processes = List.of();
  public boolean processView;
  public final Map<String, Long> sampledAt = new HashMap<>();
  public final Map<String, String> identities = new HashMap<>();
  private final Map<String, Integer> ranks = new HashMap<>();
  public String source = "OSHI";

  public void prefer(String id, String name, String unit, double value, int rank) {
    if (rank >= 0
        && Double.isFinite(value)
        && !(value < 0.0)
        && (!"%".equals(unit) || !(value > 100.0))) {
      int previous = this.ranks.getOrDefault(id, -1);
      Reading old = this.values.get(id);
      if (rank > previous
          || rank == previous && (old == null || old.value() == null || old.value() < value)) {
        this.ranks.put(id, rank);
        this.add(id, name, unit, value);
      }
    }
  }

  public void fact(String group, String label, Object value) {
    String s = Objects.toString(value, "").trim();
    this.facts.add(
        new Fact(
            group,
            label,
            !s.isBlank() && !s.equalsIgnoreCase("unknown") && !s.equalsIgnoreCase("N/A")
                ? s
                : "@na"));
  }

  public void add(String id, String name, String unit, double x) {
    if (!Double.isFinite(x) || !(x >= 0.0) || unit.equals("%") && !(x <= 100.0)) {
      this.missing(id, name, unit, "unsupported");
    } else {
      this.values.put(id, new Reading(id, name, unit, x, this.source, null));
    }
  }

  public void positive(String id, String name, String unit, double v) {
    if (v > 0.0) {
      this.add(id, name, unit, v);
    } else {
      this.missing(id, name, unit, "unsupported");
    }
  }

  public void temp(String id, String name, double v) {
    if (v > 0.0 && v < 150.0) {
      this.add(id, name, "°C", v);
    } else {
      this.missing(id, name, "°C", "noTemp");
    }
  }

  public void missing(String id, String name, String unit, String why) {
    this.values.putIfAbsent(id, new Reading(id, name, unit, null, this.source, why));
  }

  public Snapshot snapshot() {
    this.source = "OSHI";
    this.missing("cpu.load", "cpuLoad", "%", "baseline");
    this.missing("ram.load", "ramLoad", "%", "unsupported");
    this.missing("disk.load", "diskLoad", "%", "noDisk");
    this.missing("net.in", "download", "MiB/s", "baseline");
    this.missing("net.out", "upload", "MiB/s", "baseline");
    this.source = "SystemPulse";
    this.missing("cpu.temp", "cpuTemp", "°C", "noTemp");
    this.missing("cpu.power", "cpuPower", "W", "noTemp");
    this.missing("board.fan", "fan", "RPM", "noFan");
    this.missing("board.volt", "voltage", "V", "noFan");
    this.missing("disk.temp", "diskTemp", "°C", "noSmart");
    this.source = "Windows Storage";
    if (this.values.keySet().stream().noneMatch(k -> k.endsWith(".hours"))) {
      this.missing("disk.hours", "hours", "h", "noSmart");
    }

    if (this.values.keySet().stream().noneMatch(k -> k.endsWith(".cycles"))) {
      this.missing("disk.cycles", "powerCycles", "", "noSmart");
    }

    this.source = "SystemPulse";

    for (String[] m :
        new String[][] {
          {"load", "gpuLoad", "%"},
          {"temp", "gpuTemp", "°C"},
          {"vram", "gpuMem", "MiB"},
          {"freq", "gpuClock", "MHz"},
          {"memoryClock", "vramClock", "MHz"},
          {"fan", "gpuFan", "RPM"},
          {"power", "gpuPower", "W"}
        }) {
      this.missing("gpu." + m[0], m[1], m[2], "noGpu");
    }

    return new Snapshot(
        this.time,
        this.values,
        this.facts,
        this.processes,
        this.nanos,
        this.sampledAt,
        this.identities);
  }
}
