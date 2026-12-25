package io.systempulse.notification;

import io.systempulse.config.Settings;
import io.systempulse.dto.Snapshot;
import io.systempulse.model.Reading;
import io.systempulse.repository.Repository;
import io.systempulse.util.Text;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

public final class Notifier {
  private final Map<String, Long> sent = new HashMap<>();
  private final Repository repo;
  private final Settings settings;
  private final BiConsumer<Repository.Event, Boolean> listener;
  private final Set<String> previouslyMeasured = new HashSet<>();

  public Notifier(Settings settings, Repository repo, Consumer<Repository.Event> listener) {
    this(settings, repo, (event, urgent) -> listener.accept(event));
  }

  private Notifier(
      Settings settings, Repository repo, BiConsumer<Repository.Event, Boolean> listener) {
    this.settings = settings;
    this.repo = repo;
    this.listener = listener;
  }

  public synchronized void emit(String key, String level, String message, boolean force) {
    long now = System.currentTimeMillis();
    long tick = System.nanoTime();
    this.sent.values().removeIf(t -> tick - t > 300000000000L);
    if (force || !this.sent.containsKey(key)) {
      this.sent.put(key, tick);
      Repository.Event event = new Repository.Event(now, level, message);
      boolean alert =
          this.settings.flag("notify", true)
              && this.settings.flag("notify." + key.split("\\.")[0], true);
      this.repo.event(event, alert);
      if (alert) {
        this.listener.accept(event, key.startsWith("heat."));
      }
    }
  }

  public static Notifier withInbox(Settings settings, Repository repo, Notifier.Inbox inbox) {
    return new Notifier(settings, repo, inbox::offer);
  }

  public void evaluate(Snapshot s) {
    for (Reading m : s.readings().values()) {
      if (m.value() != null) {
        double v = m.value();
        String category = null;
        int limit = m.unit().equals("°C") ? this.settings.limit(m.group()) : 0;
        if (limit > 0 && v >= limit) {
          category = "heat";
        } else if (m.id().equals("cpu.load") && v >= this.settings.number("highCpu", 95, 10, 100)) {
          category = "cpu";
        } else if (m.id().equals("ram.load") && v >= this.settings.number("highRam", 90, 10, 100)) {
          category = "ram";
        } else if (m.id().startsWith("disk.fill.")
            && 100.0 - v < this.settings.number("lowDisk", 10, 1, 50)) {
          category = "space";
        } else if (m.id().endsWith("Errors") && v > 0.0) {
          category = "smart";
        }

        if (category != null) {
          this.emit(
              category + "." + m.id(),
              category.equals("cpu") ? "WARN" : "ERROR",
              Text.t(category.equals("space") ? "lowVolumeSpace" : category)
                  + " · "
                  + m.name()
                  + " "
                  + m.display(),
              false);
        }
      }
    }

    if (s.facts().stream().anyMatch(x -> x.value().equals("@smartWarning"))) {
      this.emit("smart", "ERROR", Text.t("smartWarning"), false);
    }

    List<String> lost = new ArrayList<>();

    for (String key : List.of("cpu.temp", "gpu.temp", "disk.temp")) {
      if (s.value(key) == null) {
        if (this.previouslyMeasured.remove(key)) {
          lost.add(s.readings().containsKey(key) ? s.readings().get(key).name() : key);
        }
      } else {
        this.previouslyMeasured.add(key);
      }
    }

    if (!lost.isEmpty()) {
      this.emit("missing", "WARN", Text.t("na") + " · " + String.join(", ", lost), false);
    }
  }

  public static final class Inbox {
    private Repository.Event top;
    private int count;
    private int priority;

    public synchronized void offer(Repository.Event e, boolean heat) {
      int rank =
          heat
              ? 4
              : switch (e.level()) {
                case "ERROR" -> 3;
                case "WARN" -> 2;
                default -> 1;
              };
      if (this.top == null || rank > this.priority) {
        this.top = e;
        this.priority = rank;
      }

      this.count++;
    }

    public synchronized Repository.Event drain() {
      Notifier.Inbox.Batch batch = this.take();
      return batch == null ? null : batch.event();
    }

    public synchronized Notifier.Inbox.Batch take() {
      if (this.top == null) {
        return null;
      }

      Repository.Event result =
          this.count == 1
              ? this.top
              : new Repository.Event(
                  this.top.time(),
                  this.top.level(),
                  this.top.message() + "  ·  +" + (this.count - 1) + " (" + Text.t("events") + ")");
      Notifier.Inbox.Batch batch = new Notifier.Inbox.Batch(result, this.count, this.priority);
      this.top = null;
      this.count = this.priority = 0;
      return batch;
    }

    public record Batch(Repository.Event event, int count, int priority) {}
  }
}
