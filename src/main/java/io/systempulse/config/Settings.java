package io.systempulse.config;

import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public final class Settings {
  private final Map<String, String> values = new ConcurrentHashMap<>();

  public Settings(Map<String, String> initial) {
    this.values.putAll(initial);
  }

  public String get(String key, String fallback) {
    return this.values.getOrDefault(key, fallback);
  }

  public boolean flag(String key, boolean fallback) {
    return Boolean.parseBoolean(this.get(key, fallback + ""));
  }

  public int number(String key, int fallback, int min, int max) {
    try {
      return Math.clamp(Integer.parseInt(this.get(key, "")), min, max);
    } catch (NumberFormatException ignored) {
      return fallback;
    }
  }

  public int interval() {
    return (this.pollMillis() + 999) / 1000;
  }

  public int pollMillis() {
    int old = this.number("interval", 2, 1, 60);
    return this.number("pollMs", old <= 3 ? 500 : old * 1000, 500, 60000);
  }

  public int days() {
    return this.number("days", 7, 1, 365);
  }

  public int limit(String group) {
    return switch (group) {
      case "gpu" -> this.number("limit.gpu", 80, 40, 85);
      case "disk" -> this.number("limit.disk", 55, 35, 65);
      case "cpu" -> this.number("limit.cpu", 85, 40, 90);
      default -> 0;
    };
  }

  public Set<String> selected(String key, String fallback) {
    Set<String> ids = new LinkedHashSet<>(List.of(this.get(key, fallback).split(",")));
    ids.remove("");
    return ids;
  }

  public void put(String key, Object v) {
    this.values.put(key, String.valueOf(v));
  }

  public void rollback(Map<String, String> previous, Map<String, String> submitted) {
    Set<String> keys = new HashSet<>(previous.keySet());
    keys.addAll(submitted.keySet());

    for (String key : keys) {
      this.values.compute(
          key,
          (k, current) -> Objects.equals(current, submitted.get(k)) ? previous.get(k) : current);
    }
  }

  public void reset() {
    this.values.clear();
  }

  public Map<String, String> copy() {
    return Map.copyOf(this.values);
  }
}
