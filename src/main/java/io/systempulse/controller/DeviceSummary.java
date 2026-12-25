package io.systempulse.controller;

import io.systempulse.dto.Snapshot;
import io.systempulse.model.Fact;
import io.systempulse.model.Reading;
import io.systempulse.util.Text;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

final class DeviceSummary {
  static final List<String> GROUPS =
      List.of("cpu", "gpu", "ram", "disk", "board", "net", "battery", "system");
  private final List<Fact> input;
  private final List<Fact> rows = new ArrayList<>();
  private final String group;

  private DeviceSummary(Snapshot s, String group) {
    this.group = group;
    this.input = s.facts().stream().filter(f -> group.equals(f.group())).toList();
  }

  static boolean useful(String text) {
    if (text != null && !text.isBlank()) {
      String value = text.strip().toLowerCase(Locale.ROOT);
      return !Set.of(
                  "@na",
                  "@restricted",
                  "@nogpu",
                  "@nobattery",
                  "@nosmart",
                  "unknown",
                  "unknown unknown",
                  "n/a",
                  "unavailable",
                  "none",
                  "null",
                  "-",
                  "default string",
                  "system product name",
                  "system manufacturer system product name")
              .contains(value)
          && !value.contains("to be filled by o.e.m.");
    } else {
      return false;
    }
  }

  static boolean important(Reading r) {
    String id = r.id();
    return !id.startsWith("cpu.thread.")
        && !id.startsWith("cpu.core.")
        && !id.contains(".lhm.")
        && !id.equals("ram.heap")
        && (r.value() != null || id.equals("cpu.temp") || id.equals("cpu.load"));
  }

  private void add(String label, String value) {
    if (useful(value)) {
      this.rows.add(new Fact(this.group, label, value));
    }
  }

  private String get(String label) {
    return this.input.stream()
        .filter(f -> f.label().equals(label) && useful(f.value()))
        .map(Fact::value)
        .findFirst()
        .orElse("");
  }

  private List<String> values(String prefix) {
    return this.input.stream()
        .filter(f -> f.label().startsWith(prefix + "#") && useful(f.value()))
        .map(Fact::value)
        .toList();
  }

  private void simple(String... labels) {
    for (String label : labels) {
      this.add(label, this.get(label));
    }
  }

  private void graphics() {
    List<String> cards = new ArrayList<>();
    String name = "";

    for (Fact f : this.input) {
      if (f.label().equals("gpuModel") && useful(f.value())) {
        name = f.value();
        cards.add(name);
      } else if (f.label().equals("VRAM") && !name.isEmpty() && useful(f.value())) {
        cards.set(cards.size() - 1, name + "  ·  " + f.value());
      }
    }

    if (cards.isEmpty()) {
      for (Fact f : this.input) {
        if (f.label().startsWith("driver#") && useful(f.label().substring(7))) {
          cards.add(f.label().substring(7));
        }
      }
    }

    this.add("model", String.join("\n", cards));
    List<String> drivers = this.values("driver");
    this.add(
        "driver",
        drivers.isEmpty() ? this.get("driver") : String.join(" · ", new LinkedHashSet<>(drivers)));
  }

  private void network() {
    for (NetworkPage.Link adapter : NetworkPage.active(this.input)) {
      this.add("adapter", adapter.caption());
    }
  }

  private void memory() {
    this.add("capacity", this.get("ramTotal"));
    this.simple("available");
    LinkedHashMap<String, Long> modules =
        this.values("module").stream()
            .map(
                s ->
                    Arrays.stream(s.split(" · "))
                        .filter(DeviceSummary::useful)
                        .collect(Collectors.joining(" · ")))
            .filter(DeviceSummary::useful)
            .collect(
                Collectors.groupingBy(s -> (String) s, LinkedHashMap::new, Collectors.counting()));
    this.add(
        "modules",
        modules.entrySet().stream()
            .map(e -> (e.getValue() > 1L ? e.getValue() + " × " : "") + e.getKey())
            .collect(Collectors.joining("\n")));
  }

  private void storage() {
    List<String> drives = this.values("drive");
    List<String> sized = drives.stream().filter(v -> v.contains(" · ")).toList();
    List<String> entries = sized.isEmpty() ? drives : sized;
    this.add(
        "drive",
        entries.stream()
            .map(
                name ->
                    Arrays.stream(name.split(" · "))
                        .filter(DeviceSummary::useful)
                        .collect(Collectors.joining(" · ")))
            .filter(DeviceSummary::useful)
            .collect(Collectors.joining("\n")));
    this.add("osUsage", this.get("space"));
    List<String> health = this.values("health");
    if (health.contains("@smartWarning")) {
      this.add("health", "@smartWarning");
    } else if (health.contains("@healthy")
        && health.size() >= entries.size()
        && this.input.stream()
            .filter(f -> f.label().startsWith("health#"))
            .allMatch(f -> f.value().equals("@healthy"))) {
      this.add("health", "@healthy");
    }
  }

  static List<Fact> facts(Snapshot s, String key) {
    DeviceSummary d = new DeviceSummary(s, key);
    switch (key) {
      case "cpu":
        d.add("model", d.get("cpuModel"));
        if (!d.get("cores").isEmpty() && !d.get("threads").isEmpty()) {
          d.add("coresThreads", d.get("cores") + " / " + d.get("threads"));
        } else {
          d.simple("cores", "threads");
        }

        if (s.time() > 0L) {
          d.add("temperature", CpuTemperature.display(s));
        }
        break;
      case "gpu":
        d.graphics();
        break;
      case "ram":
        d.memory();
        break;
      case "disk":
        d.storage();
        break;
      case "net":
        d.network();
        break;
      case "board":
        d.simple("vendor", "model", "BIOS / UEFI");
        break;
      case "system":
        d.add("osShort", d.get("osShort").isEmpty() ? d.get("os") : d.get("osShort"));
        d.simple("machine");
        break;
      case "battery":
        d.simple("model", "status");

        for (String suffix : List.of(".level", ".wear")) {
          s.readings().values().stream()
              .filter(
                  r ->
                      r.id().startsWith("battery.") && r.id().endsWith(suffix) && r.value() != null)
              .findFirst()
              .ifPresent(r -> d.add(suffix.equals(".level") ? "charge" : "wear", r.display()));
        }
    }

    return List.copyOf(d.rows);
  }

  static Map<String, List<Fact>> cards(Snapshot s, String query) {
    String q = query.strip().toLowerCase(Locale.ROOT);
    LinkedHashMap<String, List<Fact>> result = new LinkedHashMap<>();

    for (String group : GROUPS) {
      List<Fact> facts = facts(s, group);
      if (!facts.isEmpty()
          && (q.isEmpty()
              || Text.t(group).toLowerCase(Locale.ROOT).contains(q)
              || facts.stream()
                  .anyMatch(
                      f ->
                          (Text.t(f.label()) + " " + f.display())
                              .toLowerCase(Locale.ROOT)
                              .contains(q)))) {
        result.put(group, facts);
      }
    }

    return result;
  }
}
