package io.systempulse.service;

import io.systempulse.config.Settings;
import io.systempulse.dto.Snapshot;
import io.systempulse.exception.UnsafeTestException;
import io.systempulse.monitoring.Monitor;
import io.systempulse.notification.Notifier;
import io.systempulse.repository.Repository;
import io.systempulse.stress.StressEngine;
import io.systempulse.stress.TestPlan;
import io.systempulse.stress.TestResult;
import io.systempulse.util.Text;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class PulseService implements AutoCloseable {
  private static final Logger LOG = LoggerFactory.getLogger(PulseService.class);
  public final Path home;
  public final Settings settings;
  public final Repository db;
  public final Monitor monitor;
  public final Notifier notifier;
  public final StressEngine stress;
  public final ExecutorService io =
      Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().name("export").factory());
  public final Notifier.Inbox notice = new Notifier.Inbox();
  private final AtomicReference<PulseService.Request> pending = new AtomicReference<>();
  private final AtomicBoolean closed = new AtomicBoolean();

  public PulseService(Path home) throws Exception {
    this.home = home;
    this.db = new Repository(home.resolve("pulse.db"), this::error);
    this.settings = new Settings(this.db.settings().get());
    Text.language(this.settings.get("language", "ru"));
    this.notifier = Notifier.withInbox(this.settings, this.db, this.notice);
    this.stress = new StressEngine(this::result);
    this.monitor =
        new Monitor(
            Monitor.providers(),
            this.settings,
            this.db,
            this.notifier,
            this.stress::sample,
            this::busy);
    this.db.event(
        new Repository.Event(
            System.currentTimeMillis(), "INFO", "SystemPulse · " + Text.t("online")),
        false);
  }

  private void result(TestResult r) {
    this.db.result(r);
    String level =
        r.reason().equals("passed") ? "INFO" : (r.reason().equals("manual") ? "WARN" : "ERROR");
    LOG.info("Stress {}: {} {}", r.plan().kind(), r.reason(), r.errors());
    this.notifier.emit(
        "stress", level, Text.t(r.plan().kind().name()) + " · " + Text.t(r.reason()), true);
  }

  public void error(Throwable e) {
    LOG.error("SystemPulse", e);
    if (this.settings == null || this.settings.flag("notify", true)) {
      if (this.settings == null || this.settings.flag("notify.error", true)) {
        this.notice.offer(
            new Repository.Event(
                System.currentTimeMillis(),
                "ERROR",
                Text.t("error") + " · " + e.getClass().getSimpleName()),
            false);
      }
    }
  }

  public TestPlan requestedPlan() {
    PulseService.Request req = this.pending.get();
    return req == null ? this.stress.active() : req.plan();
  }

  public boolean busy() {
    return this.pending.get() != null || this.stress.running();
  }

  public CompletableFuture<Void> begin(TestPlan plan, Snapshot chosen, Set<String> acknowledged) {
    PulseService.Request req = new PulseService.Request(plan);
    if (!this.closed.get() && !this.stress.running() && this.pending.compareAndSet(null, req)) {
      Set<String> missing = Set.copyOf(acknowledged);

      try {
        return CompletableFuture.runAsync(
                () -> {
                  if (this.pending.get() == req) {
                    Snapshot fresh =
                        this.monitor.forStart(plan, missing, () -> this.pending.get() == req);
                    if (this.pending.get() == req) {
                      if (fresh.time() == 0L) {
                        throw new UnsafeTestException("timeout");
                      }

                      if (plan.disk() || plan.gpu()) {
                        String key = plan.disk() ? "disk.mount." + plan.drive() : "gpu.temp";
                        String id = chosen.identities().get(key);
                        if (id == null && plan.disk()
                            || id != null && !id.equals(fresh.identities().get(key))) {
                          throw new UnsafeTestException(plan.disk() ? "volumeChanged" : "lost");
                        }
                      }

                      this.stress.start(
                          plan,
                          fresh,
                          true,
                          missing,
                          () -> this.pending.get() == req && !this.closed.get());
                    }
                  }
                },
                this.io)
            .handle(
                (v, error) -> {
                  if (this.pending.compareAndSet(req, null) && error != null) {
                    throw error instanceof CompletionException x
                        ? x
                        : new CompletionException(error);
                  } else {
                    return null;
                  }
                });
      } catch (RejectedExecutionException e) {
        this.pending.compareAndSet(req, null);
        return CompletableFuture.failedFuture(e);
      }
    } else {
      return CompletableFuture.failedFuture(new IllegalStateException("blocked"));
    }
  }

  public void stop() {
    this.pending.set(null);
    this.monitor.cancelWait();
    this.stress.stop("manual");
  }

  public CompletableFuture<Void> save() {
    return this.db.save(this.settings.copy());
  }

  @Override
  public void close() {
    if (this.closed.compareAndSet(false, true)) {
      this.pending.set(null);
      this.stress.close();
      this.monitor.close();
      this.io.shutdown();

      try {
        if (!this.io.awaitTermination(8L, TimeUnit.SECONDS)) {
          this.io.shutdownNow();
        }
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        this.io.shutdownNow();
      }

      this.save();
      this.db.close();
    }
  }

  private record Request(TestPlan plan) {}
}
