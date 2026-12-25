package io.systempulse.stress;

import io.systempulse.dto.Snapshot;
import io.systempulse.exception.UnsafeTestException;
import io.systempulse.hardware.WinKernels;
import io.systempulse.model.Reading;
import io.systempulse.report.Thermals;
import io.systempulse.safety.Guard;
import io.systempulse.security.Windows;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.DoubleSummaryStatistics;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

public final class StressEngine implements AutoCloseable {
  private final ScheduledExecutorService watchdog =
      Executors.newSingleThreadScheduledExecutor(
          Thread.ofPlatform().daemon().name("safety-watchdog").factory());
  private final Consumer<TestResult> finished;
  private final StressEngine.Worker work;
  private volatile StressEngine.Run run;
  private volatile boolean closed;
  private StressEngine.Trace lastTrace;
  private TestResult completed;

  public synchronized TestResult completed() {
    return this.completed;
  }

  public synchronized StressEngine.Trace trace() {
    return this.run == null
        ? this.lastTrace
        : new StressEngine.Trace(
            this.run.plan, this.run.start, null, this.elapsed(), List.copyOf(this.run.live));
  }

  public StressEngine(Consumer<TestResult> finished) {
    this(finished, null);
  }

  StressEngine(Consumer<TestResult> finished, StressEngine.Worker work) {
    this.finished = finished;
    this.work = work;
    this.watchdog.scheduleWithFixedDelay(this::check, 100L, 100L, TimeUnit.MILLISECONDS);
  }

  public boolean running() {
    return this.run != null;
  }

  public int elapsed() {
    StressEngine.Run r = this.run;
    return r == null ? 0 : (int) ((System.nanoTime() - r.nanos) / 1000000000L);
  }

  public TestPlan active() {
    StressEngine.Run r = this.run;
    return r == null ? null : r.plan;
  }

  public void start(TestPlan plan, Snapshot s, boolean confirmed) {
    this.start(plan, s, confirmed, Set.of());
  }

  public void start(TestPlan plan, Snapshot s, boolean confirmed, Set<String> acknowledged) {
    this.start(plan, s, confirmed, acknowledged, () -> true);
  }

  public void start(
      TestPlan plan,
      Snapshot s,
      boolean confirmed,
      Set<String> acknowledged,
      BooleanSupplier permitted) {
    if (confirmed && !this.closed && !this.running()) {
      Guard.check(plan, s, true, System.currentTimeMillis(), acknowledged);
      if (plan.disk()) {
        String volume = s.identities().get("disk.mount." + plan.drive());
        if (volume == null) {
          throw new UnsafeTestException("volumeChanged");
        }

        Guard.diskRoot(plan, false, volume);
      }

      String target =
          plan.disk()
              ? s.identities().get("disk.mount." + plan.drive())
              : s.identities().get("gpu.temp");
      if (plan.gpu() && this.work == null && Windows.HOST && target == null) {
        WinKernels.Api api = WinKernels.API;
        if (api == null || (target = api.gpuTarget()) == null) {
          throw new UnsafeTestException("gpuUnavailable");
        }

        if (Guard.measured(s, "gpu.temp")) {
          throw new UnsafeTestException("ambiguousGpu");
        }
      }

      this.startPrepared(plan, s, target, acknowledged, permitted);
    } else {
      throw new IllegalStateException("blocked");
    }
  }

  private synchronized void startPrepared(
      TestPlan plan,
      Snapshot s,
      String target,
      Set<String> acknowledged,
      BooleanSupplier permitted) {
    if (permitted.getAsBoolean()) {
      if (this.closed || this.running()) {
        throw new IllegalStateException("blocked");
      }

      Guard.check(plan, s, true, System.currentTimeMillis(), acknowledged);
      StressEngine.Run r = new StressEngine.Run(plan, s, target);
      this.run = r;
      r.collect(s, true);

      try {
        for (int i = 0; i < (!plan.gpu() && !plan.disk() ? plan.threads() : 1); i++) {
          int worker = i;
          r.pool.execute(
              () -> {
                try {
                  BooleanSupplier active = () -> this.run == r && !r.finishing;
                  IntConsumer heartbeat =
                      count -> {
                        r.batches.add(count);
                        r.progress.set(worker, System.nanoTime());
                      };
                  if (this.work == null) {
                    Workloads.run(
                        plan, worker, r.nanos, active, heartbeat, r.coverage[worker], r.target);
                  } else {
                    this.work.load(plan, worker, r.nanos, active, heartbeat);
                  }
                } catch (Throwable caught) {
                  this.fail(r, caught);
                }
              });
        }
      } catch (Throwable caught) {
        this.fail(r, caught);
      }
    }
  }

  private synchronized void fail(StressEngine.Run r, Throwable ex) {
    if (this.run == r) {
      r.errors.add(
          ex.getClass().getSimpleName()
              + " "
              + Objects.toString(ex.getMessage(), "")
              + (ex.getCause() == null ? "" : " · " + ex.getCause()));
      this.stop(ex instanceof UnsafeTestException ? ex.getMessage() : "failed");
    }
  }

  public synchronized void sample(Snapshot s) {
    StressEngine.Run r = this.run;
    if (r != null && s.nanos() > r.lastSample) {
      try {
        Guard.check(r.plan, s, false, System.currentTimeMillis(), r.missing);
        r.track(s);
        r.lastSeen = System.nanoTime();
        r.collect(s, false);
      } catch (Throwable caught) {
        r.collect(s, true);
        this.fail(r, caught);
      }
    }
  }

  private synchronized void check() {
    StressEngine.Run r = this.run;
    if (r != null && !r.finishing) {
      long now = System.nanoTime();
      if (now - r.lastSeen > TimeUnit.MILLISECONDS.toNanos(4000L)) {
        this.stop("timeout");
      } else {
        for (int i = 0; i < r.progress.length(); i++) {
          long t = r.progress.get(i);
          if (now - (t == 0L ? r.nanos : t) > 4000000000L) {
            this.stop("workerTimeout");
            return;
          }
        }

        if (now - r.nanos >= r.plan.seconds() * 1000000000L) {
          for (int ix = 0; ix < r.progress.length(); ix++) {
            if (r.progress.get(ix) == 0L) {
              this.stop("workerTimeout");
              return;
            }
          }

          r.finishing = true;
          r.pool.shutdown();
          Thread.startVirtualThread(
              () -> {
                boolean drained = false;

                try {
                  drained = r.pool.awaitTermination(1500L, TimeUnit.MILLISECONDS);
                } catch (InterruptedException ignored) {
                  Thread.currentThread().interrupt();
                }

                synchronized (this) {
                  if (this.run == r) {
                    this.stop(drained ? "passed" : "workerTimeout");
                  }
                }
              });
        }
      }
    }
  }

  public synchronized void stop(String reason) {
    StressEngine.Run r = this.run;
    if (r != null) {
      TestResult.Coverage coverage = r.coverage();
      if (reason.equals("passed") && coverage != null && !coverage.complete()) {
        reason = "incompleteCoverage";
      }

      this.lastTrace =
          new StressEngine.Trace(r.plan, r.start, reason, this.elapsed(), List.copyOf(r.live));
      this.run = null;
      r.pool.shutdownNow();
      if (r.plan.gpu()) {
        GpuTask.halt();
      }

      if (r.recent != null && r.lastLogged != r.recent.time()) {
        r.samples.add(r.recent);
      }

      Map<String, TestResult.Summary> temperatures = new LinkedHashMap<>();
      r.temps.forEach(
          (key, stat) ->
              temperatures.put(
                  key, new TestResult.Summary(stat.getMin(), stat.getAverage(), stat.getMax())));
      TestResult result =
          new TestResult(
              r.plan,
              r.start,
              Math.max(r.recent.time(), r.start + (System.nanoTime() - r.nanos) / 1000000L),
              reason,
              List.copyOf(r.errors),
              r.initial.facts(),
              List.copyOf(r.samples),
              temperatures,
              coverage,
              r.peaks);
      this.completed = result;
      this.finished.accept(result);
    }
  }

  @Override
  public synchronized void close() {
    this.closed = true;
    this.stop("closing");
    this.watchdog.shutdownNow();
  }

  private static final class Run {
    final TestPlan plan;
    final Snapshot initial;
    final long start = System.currentTimeMillis();
    final long nanos = System.nanoTime();
    long lastSeen = this.nanos;
    long lastLogged;
    long lastSample;
    volatile boolean finishing;
    final Workloads.Progress[] coverage;
    final Map<String, TestResult.Peak> peaks = new LinkedHashMap<>();
    final String target;
    TestResult.Sample recent;
    final ExecutorService pool;
    final AtomicLongArray progress;
    final LongAdder batches = new LongAdder();
    long previousCount;
    long previousTime = this.nanos;
    final List<TestResult.Sample> samples = new ArrayList<>();
    final Deque<TestResult.Sample> live = new ArrayDeque<>();
    final Set<String> missing;
    final List<String> errors = new ArrayList<>();
    final Map<String, DoubleSummaryStatistics> temps = new LinkedHashMap<>();
    final Map<String, String> sources = new HashMap<>();

    Run(TestPlan p, Snapshot s, String target) {
      this.initial = s;
      this.plan = p;
      this.target = target;
      this.coverage = new Workloads.Progress[p.threads()];
      Arrays.setAll(this.coverage, i -> new Workloads.Progress());
      this.progress = new AtomicLongArray(p.threads());
      this.pool =
          Executors.newFixedThreadPool(
              !p.gpu() && !p.disk() ? p.threads() : 1,
              Thread.ofPlatform().daemon().priority(4).name("load-", 0L).factory());
      this.missing = Guard.missing(p, s);
      this.track(s);
    }

    TestResult.Coverage coverage() {
      if (!this.plan.memory() && !this.plan.disk()) {
        return null;
      }

      long written = 0L;
      long verified = 0L;

      for (Workloads.Progress part : this.coverage) {
        written += part.written;
        verified += part.verified;
      }

      return new TestResult.Coverage(
          written, verified, (this.plan.disk() ? 64L : this.plan.memoryMiB()) * 1048576L);
    }

    void track(Snapshot s) {
      if (this.plan.gpu()
          && this.target != null
          && Guard.measured(s, "gpu.temp")
          && !this.target.equals(s.identities().get("gpu.temp"))) {
        throw new UnsafeTestException("lost");
      }

      if (this.plan.disk()
          && !Objects.equals(this.target, s.identities().get("disk.mount." + this.plan.drive()))) {
        throw new UnsafeTestException("volumeChanged");
      }

      for (String id : Guard.requiredSensors(this.plan)) {
        if (Guard.measured(s, id)) {
          this.missing.remove(id);
          String source = s.readings().get(id).source() + "|" + s.identities().getOrDefault(id, "");
          if (id.equals("gpu.temp")) {
            source = source + "|" + s.identities().getOrDefault("gpu.sensor", "");
          }

          String previous = this.sources.putIfAbsent(id, source);
          if (previous != null && !previous.equals(source)) {
            throw new UnsafeTestException("lost");
          }
        }
      }
    }

    void collect(Snapshot s, boolean force) {
      Thermals.collect(s, this.temps);
      Map<String, Double> values = new LinkedHashMap<>();
      this.lastSample = s.nanos();
      long time =
          this.recent == null
              ? this.start
              : Math.max(
                  this.recent.time() + 1L,
                  this.start + Math.max(0L, s.nanos() - this.nanos) / 1000000L);

      for (Reading m : s.readings().values()) {
        if ("°C".equals(m.unit()) && Guard.measured(s, m.id())) {
          String group = m.group();
          if (Guard.controlled(this.plan, group)) {
            int limit =
                switch (group) {
                  case "gpu" -> this.plan.gpuLimit();
                  case "disk" -> this.plan.diskLimit();
                  default -> this.plan.cpuLimit();
                };
            TestResult.Peak peak = this.peaks.get(group);
            if (peak == null
                || peak.value() < m.value()
                || peak.value() == m.value()
                    && peak.id().equals(group + ".temp")
                    && !m.id().equals(peak.id())) {
              this.peaks.put(group, new TestResult.Peak(m.id(), m.label(), time, m.value(), limit));
            }
          }
        }
      }

      for (String key :
          List.of(
              "cpu.load",
              "cpu.temp",
              "cpu.freq",
              "cpu.power",
              "ram.load",
              "gpu.load",
              "gpu.temp",
              "gpu.power",
              "gpu.freq",
              "disk.temp",
              "disk.busy",
              "disk.read",
              "disk.write",
              this.plan.disk() ? "disk.mount." + this.plan.drive() : "")) {
        if (!key.isEmpty()) {
          Double value = s.value(key);
          if (value != null && Guard.measured(s, key)) {
            values.put(key, value);
            if (key.endsWith(".temp") || key.startsWith("disk.mount.")) {
              this.temps.computeIfAbsent(key, k -> new DoubleSummaryStatistics()).accept(value);
            }
          }
        }
      }

      long now = System.nanoTime();
      long count = this.batches.sum();
      if (this.recent != null && now > this.previousTime && count > 0L) {
        values.put(
            "test.batchesPerSecond",
            (count - this.previousCount) * 1.0E9 / (now - this.previousTime));
      }

      this.previousTime = now;
      this.previousCount = count;
      this.recent = new TestResult.Sample(time, Map.copyOf(values));
      this.live.addLast(this.recent);

      while (this.live.size() > 300 || time - this.live.getFirst().time() > 120000L) {
        this.live.removeFirst();
      }

      if (force || time - this.lastLogged >= this.plan.logSeconds() * 1000L) {
        this.samples.add(this.recent);
        this.lastLogged = time;
      }
    }
  }

  public record Trace(
      TestPlan plan, long start, String reason, int elapsed, List<TestResult.Sample> samples) {}

  @FunctionalInterface
  interface Worker {
    void load(
        TestPlan plan, int worker, long startNanos, BooleanSupplier active, IntConsumer heartbeat)
        throws Exception;
  }
}
