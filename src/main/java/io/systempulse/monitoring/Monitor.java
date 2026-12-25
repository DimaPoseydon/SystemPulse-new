package io.systempulse.monitoring;

import io.systempulse.config.Settings;
import io.systempulse.dto.Snapshot;
import io.systempulse.hardware.Frame;
import io.systempulse.hardware.HardwareSensorProvider;
import io.systempulse.hardware.provider.EmbeddedSensors;
import io.systempulse.hardware.provider.NvidiaProvider;
import io.systempulse.hardware.provider.OshiProvider;
import io.systempulse.hardware.provider.ProcessProvider;
import io.systempulse.hardware.provider.VitalSigns;
import io.systempulse.hardware.provider.WindowsProvider;
import io.systempulse.model.Fact;
import io.systempulse.model.Reading;
import io.systempulse.notification.Notifier;
import io.systempulse.repository.Repository;
import io.systempulse.safety.Guard;
import io.systempulse.security.Windows;
import io.systempulse.stress.TestPlan;
import java.util.ArrayList;
import java.util.List;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class Monitor implements AutoCloseable {
  private static final Logger LOG = LoggerFactory.getLogger(Monitor.class);
  private final ScheduledExecutorService executor =
      Executors.newSingleThreadScheduledExecutor(
          Thread.ofPlatform().daemon().name("safety-sampling").factory());
  private final VitalSigns vitals = new VitalSigns();
  private final List<Monitor.Slot> slots;
  private final Settings config;
  private final Repository db;
  private final Notifier notifier;
  private final Consumer<Snapshot> listener;
  private final BooleanSupplier running;
  public final History history = new History();
  private volatile Snapshot last = Snapshot.empty();
  private volatile boolean closed;
  private volatile boolean stressVisible;
  private volatile long next;
  private final Object publication = new Object();
  private long lastStart;
  private long save;
  private volatile boolean processesVisible;

  public static List<HardwareSensorProvider> providers() {
    List<HardwareSensorProvider> list = new ArrayList<>();
    list.add(
        new HardwareSensorProvider() {
          private OshiProvider delegate;

          @Override
          public void sample(Frame frame) {
            if (this.delegate == null) {
              this.delegate = new OshiProvider();
            }

            this.delegate.sample(frame);
          }
        });
    list.add(new ProcessProvider());
    if (Windows.HOST) {
      list.add(new WindowsProvider());
      list.add(new EmbeddedSensors());
    } else {
      list.add(new NvidiaProvider());
    }

    ServiceLoader.load(HardwareSensorProvider.class).forEach(list::add);
    return list;
  }

  public Monitor(
      List<HardwareSensorProvider> providers,
      Settings config,
      Repository db,
      Notifier notifier,
      Consumer<Snapshot> listener,
      BooleanSupplier running) {
    this.config = config;
    this.db = db;
    this.notifier = notifier;
    this.listener = listener;
    this.running = running;
    this.slots = providers.stream().map(Slot::new).toList();
  }

  public void processView(boolean visible) {
    this.processesVisible = visible;
    if (visible) {
      this.refresh();
    }
  }

  private boolean rapid() {
    return this.stressVisible || this.processesVisible || this.running.getAsBoolean();
  }

  private int periodMs() {
    return this.rapid() ? 500 : this.config.pollMillis();
  }

  static void merge(Frame target, Frame source, long nowNanos) {
    if (source != null) {
      if (nowNanos - source.nanos > TimeUnit.MILLISECONDS.toNanos(4000L)) {
        for (Fact fact : source.facts) {
          if (staticFact(fact)) {
            target.facts.add(fact);
          }
        }
      } else {
        target.facts.addAll(source.facts);
        target.identities.putAll(source.identities);
        if (!source.processes.isEmpty()) {
          target.processes = source.processes;
        }

        Long timestamp = source.nanos;
        source.values.forEach(
            (key, reading) -> {
              if (reading.value() != null) {
                target.values.put(key, reading);
                target.sampledAt.put(key, timestamp);
              } else {
                target.values.putIfAbsent(key, reading);
              }
            });
      }
    }
  }

  private static boolean staticFact(Fact f) {
    String k = f.label().split("#", 2)[0];

    return switch (k) {
      case "os",
          "osShort",
          "machine",
          "cpuModel",
          "cores",
          "sockets",
          "maxFreq",
          "model",
          "cache",
          "vendor",
          "arch",
          "gpuModel",
          "driver",
          "VRAM",
          "module",
          "modules",
          "BIOS / UEFI",
          "drive",
          "release",
          "audio",
          "USB",
          "design" ->
          true;
      case "threads" -> f.group().equals("cpu");
      default -> false;
    };
  }

  public void start() {
    for (Monitor.Slot slot : this.slots) {
      slot.worker.scheduleWithFixedDelay(slot::update, 0L, 50L, TimeUnit.MILLISECONDS);
    }

    this.executor.scheduleWithFixedDelay(this::poll, 100L, 50L, TimeUnit.MILLISECONDS);
  }

  public Snapshot latest() {
    return this.last;
  }

  public Snapshot forStart() {
    return this.forStart(null, Set.of());
  }

  public Snapshot forStart(TestPlan plan, Set<String> acknowledged) {
    return this.forStart(plan, acknowledged, () -> true);
  }

  public void cancelWait() {
    synchronized (this.publication) {
      this.publication.notifyAll();
    }
  }

  public Snapshot forStart(TestPlan plan, Set<String> acknowledged, BooleanSupplier pending) {
    long requested = System.nanoTime();
    long deadline = requested + TimeUnit.MILLISECONDS.toNanos(4000L);
    List<String> required =
        plan == null ? new ArrayList<>() : new ArrayList<>(Guard.requiredSensors(plan));
    if (plan == null) {
      for (Reading m : this.last.readings().values()) {
        if (m.unit().equals("°C") && m.value() != null) {
          required.add(m.id());
        }
      }
    }

    required.removeAll(acknowledged);
    synchronized (this.publication) {
      Snapshot before = this.last;
      this.refresh();

      while (!this.closed
          && pending.getAsBoolean()
          && (this.last == before
              || this.last.nanos() < requested
              || required.stream()
                  .anyMatch(
                      k -> this.last.sampledAt().getOrDefault(k, Long.MIN_VALUE) < requested))) {
        long left = deadline - System.nanoTime();
        if (left <= 0L) {
          return Snapshot.empty();
        }

        try {
          TimeUnit.NANOSECONDS.timedWait(this.publication, left);
        } catch (InterruptedException ignored) {
          Thread.currentThread().interrupt();
          return Snapshot.empty();
        }
      }

      return !this.closed && pending.getAsBoolean() ? this.last : Snapshot.empty();
    }
  }

  public void stressView(boolean visible) {
    this.stressVisible = visible;
    if (visible) {
      this.refresh();
    }
  }

  public void refresh() {
    for (Monitor.Slot slot : this.slots) {
      slot.due = 0L;
    }

    this.next = 0L;
  }

  private void poll() {
    long now = System.nanoTime();
    if (!this.closed) {
      long period = TimeUnit.MILLISECONDS.toNanos(this.periodMs());
      if (now < this.next && now - this.lastStart < period) {
        boolean late =
            !this.rapid()
                && now - this.lastStart >= 500000000L
                && this.slots.stream()
                    .anyMatch(
                        slot ->
                            slot.data != null
                                && slot.published != slot.data
                                && (slot.published == null || this.config.interval() >= 4));
        if (!late) {
          return;
        }
      }

      this.lastStart = now;
      this.next = now + period;

      try {
        Frame frame = new Frame();

        for (Monitor.Slot slot : this.slots) {
          slot.published = slot.data;
          merge(frame, slot.published, System.nanoTime());
        }

        this.vitals.sample(frame);

        for (String id : List.of("ram.free", "ram.used", "ram.load", "cpu.load")) {
          Reading reading = frame.values.get(id);
          if (reading != null
              && (reading.source().startsWith("Windows · ")
                  || reading.source().equals("JVM · OS"))) {
            frame.sampledAt.remove(id);
          }
        }

        if (this.closed) {
          return;
        }

        Snapshot s = frame.snapshot();
        this.listener.accept(s);
        this.history.accept(s);
        synchronized (this.publication) {
          this.last = s;
          this.publication.notifyAll();
        }

        this.notifier.evaluate(s);
        if (this.save == 0L || now >= this.save) {
          this.db.record(s, this.config.days());
          this.save = now + this.config.number("record", 10, 1, 300) * 1000000000L;
        }
      } catch (LinkageError | Exception caught) {
        if (!this.closed) {
          this.failure("Monitor", caught);
        }
      }
    }
  }

  private void failure(String label, Throwable ex) {
    LOG.warn("Provider {}", label, ex);
    this.notifier.emit(
        "error." + label, "ERROR", label + " · " + ex.getClass().getSimpleName(), false);
  }

  public boolean stopped() {
    return this.executor.isTerminated()
        && this.slots.stream().allMatch(s -> s.worker.isTerminated());
  }

  @Override
  public void close() {
    this.closed = true;
    synchronized (this.publication) {
      this.publication.notifyAll();
    }

    this.executor.shutdownNow();

    for (Monitor.Slot slot : this.slots) {
      slot.worker.shutdownNow();

      try {
        slot.provider.close();
      } catch (Exception caught) {
        LOG.warn("Provider close", caught);
      }
    }

    try {
      long until = System.nanoTime() + 4000000000L;
      this.executor.awaitTermination(4L, TimeUnit.SECONDS);

      for (Monitor.Slot slot : this.slots) {
        slot.worker.awaitTermination(Math.max(0L, until - System.nanoTime()), TimeUnit.NANOSECONDS);
      }
    } catch (InterruptedException ignored) {
      Thread.currentThread().interrupt();
    }
  }

  private final class Slot {
    final HardwareSensorProvider provider;
    final ScheduledExecutorService worker;
    volatile Frame data;
    Frame published;
    volatile long due;
    long started;

    Slot(HardwareSensorProvider provider) {
      this.provider = provider;
      String name = provider.getClass().getSimpleName();
      this.worker =
          Executors.newSingleThreadScheduledExecutor(
              Thread.ofPlatform()
                  .daemon()
                  .name("sensor-" + (name.isEmpty() ? "OSHI" : name))
                  .factory());
    }

    void update() {
      long now = System.nanoTime();
      int floor =
          !(this.provider instanceof WindowsProvider)
                  && !(this.provider instanceof ProcessProvider)
                  && !(this.provider instanceof NvidiaProvider)
              ? 500
              : 1000;
      long period = TimeUnit.MILLISECONDS.toNanos(Math.max(floor, Monitor.this.periodMs()));
      if (!Monitor.this.closed && (now >= this.due || now - this.started >= period)) {
        this.started = now;
        this.due = now + period;
        Frame frame = new Frame();

        try {
          frame.processView = Monitor.this.processesVisible;
          this.provider.sample(frame);
          if (!Monitor.this.closed) {
            this.data = frame;
          }
        } catch (InterruptedException caught) {
          Thread.currentThread().interrupt();
        } catch (LinkageError | Exception caught) {
          if (!Monitor.this.closed) {
            Monitor.this.failure(this.provider.getClass().getSimpleName(), caught);
          }
        }
      }
    }
  }
}
