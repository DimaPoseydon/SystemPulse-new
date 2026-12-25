package io.systempulse.repository;

import com.google.gson.Gson;
import io.systempulse.database.Database;
import io.systempulse.dto.Snapshot;
import io.systempulse.model.Fact;
import io.systempulse.model.Reading;
import io.systempulse.monitoring.History;
import io.systempulse.stress.TestResult;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLTransactionRollbackException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.Collectors;

public final class Repository implements AutoCloseable {
  private static final Gson JSON = new Gson();
  private static final int NORMAL_LIMIT = 128;
  private final ThreadPoolExecutor queue =
      new ThreadPoolExecutor(
          1,
          1,
          0L,
          TimeUnit.SECONDS,
          new ArrayBlockingQueue(160),
          Thread.ofPlatform().daemon().name("sqlite").factory()) {
        @Override
        protected void terminated() {
          Repository.this.finishSession();
        }
      };
  private final Connection c;
  private final long session;
  private final Map<String, Long> ids = new HashMap<>();
  private final Map<String, Repository.Definition> sources = new HashMap<>();
  private Map<String, String> baseline;
  private final Consumer<Throwable> errors;
  private long registered;
  private long cleaned;
  private CompletableFuture<List<Repository.Event>> pendingEvents;
  private boolean pendingAlerts;

  public Repository(Path file, Consumer<Throwable> errors) throws Exception {
    this.errors = errors;
    this.c = Database.open(file);
    this.session =
        this.insert(
            "INSERT INTO monitoring_sessions(started) VALUES (?) RETURNING id",
            System.currentTimeMillis());
  }

  private <T> CompletableFuture<T> submit(Repository.Query<T> task) {
    return this.submit(false, task);
  }

  private synchronized <T> CompletableFuture<T> submit(boolean critical, Repository.Query<T> task) {
    this.pendingEvents = null;
    Repository.Job<T> job = new Repository.Job<>(task);

    try {
      if (!critical && this.queue.getQueue().size() >= 128) {
        throw new RejectedExecutionException("SQLite queue full");
      }

      this.queue.execute(job);
    } catch (RejectedExecutionException e) {
      job.reject(e);
    }

    return job.result;
  }

  private PreparedStatement prepare(String sql, Object... args) throws SQLException {
    PreparedStatement p = this.c.prepareStatement(sql);

    try {
      for (int i = 0; i < args.length; i++) {
        p.setObject(i + 1, args[i]);
      }

      return p;
    } catch (SQLException e) {
      p.close();
      throw e;
    }
  }

  private long insert(String sql, Object... args) throws SQLException {
    try (PreparedStatement p = this.prepare(sql, args);
        ResultSet r = p.executeQuery(); ) {
      return r.getLong(1);
    }
  }

  private void update(String sql, Object... args) throws SQLException {
    try (PreparedStatement p = this.prepare(sql, args)) {
      p.executeUpdate();
    }
  }

  public CompletableFuture<Map<String, String>> settings() {
    return this.submit(
        () -> {
          Map<String, String> result = new HashMap<>();

          try (PreparedStatement p = this.prepare("SELECT key,value FROM settings");
              ResultSet r = p.executeQuery(); ) {
            while (r.next()) {
              result.put(r.getString(1), r.getString(2));
            }

            if (this.baseline == null) {
              this.baseline = Map.copyOf(result);
            }
          }

          return result;
        });
  }

  public CompletableFuture<Void> save(Map<String, String> data) {
    Map<String, String> next = Map.copyOf(data);
    return this.submit(
        true,
        () -> {
          Map<String, String> previous = this.baseline == null ? Map.of() : this.baseline;
          if (next.equals(previous)) {
            return null;
          }

          Database.transaction(
              this.c,
              () -> {
                for (String key : previous.keySet()) {
                  if (!next.containsKey(key)) {
                    this.update(
                        "DELETE FROM settings WHERE key=? AND value=?", key, previous.get(key));
                  }
                }

                try (PreparedStatement create =
                        this.prepare(
                            "INSERT INTO settings(key,value) VALUES(?,?) ON CONFLICT(key) DO UPDATE"
                                + " SET value=excluded.value WHERE settings.value=excluded.value");
                    PreparedStatement change =
                        this.prepare(
                            "UPDATE settings SET value=? WHERE key=? AND (value=? OR value=?)"); ) {
                  for (Entry<String, String> entry : next.entrySet()) {
                    String key = entry.getKey();
                    String value = entry.getValue();
                    String before = previous.get(key);
                    if (!value.equals(before)) {
                      int affected;
                      if (before == null) {
                        create.setString(1, key);
                        create.setString(2, value);
                        affected = create.executeUpdate();
                      } else {
                        change.setString(1, value);
                        change.setString(2, key);
                        change.setString(3, before);
                        change.setString(4, value);
                        affected = change.executeUpdate();
                      }

                      if (affected != 1) {
                        throw new SQLTransactionRollbackException(
                            "Settings changed in another instance");
                      }
                    }
                  }
                }
              });
          this.baseline = next;
          return null;
        });
  }

  private void register(Snapshot s) throws SQLException {
    Map<String, List<Fact>> groups = s.facts().stream().collect(Collectors.groupingBy(Fact::group));

    for (Reading m : s.readings().values()) {
      groups.putIfAbsent(m.group(), List.of());
    }

    for (Entry<String, List<Fact>> e : groups.entrySet()) {
      this.update(
          "INSERT INTO hardware_components VALUES(?,?,?) ON CONFLICT(id) DO UPDATE SET"
              + " detail=excluded.detail,updated=excluded.updated",
          e.getKey(),
          JSON.toJson(e.getValue()),
          s.time());
    }

    this.registered = s.time();
  }

  public CompletableFuture<Void> record(Snapshot s, int days) {
    return this.submit(
        () -> {
          try {
            Database.transaction(
                this.c,
                () -> {
                  if (this.registered == 0L
                      || s.time() - this.registered > 120000L
                      || s.readings().values().stream()
                          .anyMatch(mx -> !this.ids.containsKey(mx.id()))) {
                    this.register(s);
                  }

                  try (PreparedStatement p =
                      this.prepare("INSERT OR REPLACE INTO sensor_readings VALUES(?,?,?,?)")) {
                    for (Reading m : s.readings().values()) {
                      Repository.Definition def =
                          new Repository.Definition(m.label(), m.unit(), m.source());
                      if (!def.equals(this.sources.get(m.id()))) {
                        long id =
                            this.insert(
                                "INSERT INTO sensors(code,component,label,unit,source)"
                                    + " VALUES(?,?,?,?,?) ON CONFLICT(code) DO UPDATE SET"
                                    + " source=excluded.source,label=excluded.label,unit=excluded.unit"
                                    + " RETURNING id",
                                m.id(),
                                m.group(),
                                m.label(),
                                m.unit(),
                                m.source());
                        this.ids.put(m.id(), id);
                        this.sources.put(m.id(), def);
                      }

                      if (m.value() != null) {
                        p.setLong(1, this.ids.get(m.id()));
                        p.setLong(2, s.time());
                        p.setDouble(3, m.value());
                        p.setLong(4, this.session);
                        p.addBatch();
                      }
                    }

                    p.executeBatch();
                  }
                });
          } catch (Exception e) {
            this.ids.clear();
            this.sources.clear();
            this.registered = 0L;
            throw e;
          }

          if (this.cleaned == 0L || s.time() - this.cleaned >= 3600000L) {
            this.purge(s.time() - days * 86400000L);
            this.cleaned = s.time();
          }

          return null;
        });
  }

  private void purge(long before) throws SQLException {
    Database.transaction(
        this.c,
        () -> {
          this.update("DELETE FROM sensor_readings WHERE recorded<?", before);
          this.update(
              "DELETE FROM monitoring_sessions WHERE id<>? AND started<? AND NOT EXISTS (SELECT 1"
                  + " FROM sensor_readings WHERE session=monitoring_sessions.id)",
              this.session,
              before);
          this.update("DELETE FROM event_logs WHERE created<?", before);
          this.update("DELETE FROM alerts WHERE created<?", before);
          this.update("DELETE FROM stress_tests WHERE finished<?", before);
        });
  }

  public CompletableFuture<Void> cleanup(int days) {
    return this.submit(
        () -> {
          this.purge(System.currentTimeMillis() - Math.max(1, days) * 86400000L);
          return null;
        });
  }

  public CompletableFuture<List<Reading>> catalog() {
    return this.submit(
        () -> {
          List<Reading> items = new ArrayList<>();

          try (PreparedStatement p =
                  this.prepare("SELECT code,label,unit,source FROM sensors ORDER BY id");
              ResultSet r = p.executeQuery(); ) {
            while (r.next()) {
              items.add(
                  new Reading(
                      r.getString(1), r.getString(2), r.getString(3), null, r.getString(4), null));
            }
          }

          return items;
        });
  }

  public CompletableFuture<List<History.Point>> trace(String code, long start, long end) {
    return this.submit(
        () -> {
          long bucket = Math.max(1L, (end - start) / 1500L);
          List<History.Point> points = new ArrayList<>();

          try (PreparedStatement p =
                  this.prepare(
                      "SELECT max(recorded),avg(value) FROM sensor_readings WHERE sensor=(SELECT id"
                          + " FROM sensors WHERE code=?) AND recorded BETWEEN ? AND ? GROUP BY"
                          + " recorded/? ORDER BY 1",
                      code,
                      start,
                      end,
                      bucket);
              ResultSet r = p.executeQuery(); ) {
            while (r.next()) {
              points.add(new History.Point(r.getLong(1), r.getDouble(2)));
            }
          }

          return points;
        });
  }

  public CompletableFuture<Void> event(Repository.Event e, boolean alert) {
    return this.submit(
        () -> {
          this.update(
              "INSERT INTO event_logs(created,level,message) VALUES(?,?,?)",
              e.time,
              e.level,
              e.message);
          if (alert) {
            this.update(
                "INSERT INTO alerts(created,level,message) VALUES(?,?,?)",
                e.time,
                e.level,
                e.message);
          }

          return null;
        });
  }

  public synchronized CompletableFuture<List<Repository.Event>> events(boolean alerts) {
    if (this.pendingEvents != null
        && this.pendingAlerts == alerts
        && !this.pendingEvents.isDone()
        && !this.queue.isShutdown()) {
      return this.pendingEvents.copy();
    }

    this.pendingAlerts = alerts;
    this.pendingEvents =
        this.submit(
            () -> {
              List<Repository.Event> list = new ArrayList<>();

              try (PreparedStatement p =
                      this.prepare(
                          alerts
                              ? "SELECT created,level,message FROM alerts ORDER BY id DESC LIMIT"
                                    + " 300"
                              : "SELECT created,level,message FROM event_logs ORDER BY id DESC"
                                    + " LIMIT 300");
                  ResultSet r = p.executeQuery(); ) {
                while (r.next()) {
                  list.add(new Repository.Event(r.getLong(1), r.getString(2), r.getString(3)));
                }
              }

              return List.copyOf(list);
            });
    return this.pendingEvents.copy();
  }

  public CompletableFuture<Void> result(TestResult result) {
    return this.submit(
        true,
        () -> {
          Database.transaction(
              this.c,
              () -> {
                long id =
                    this.insert(
                        "INSERT INTO stress_tests(kind,started,finished,reason) VALUES(?,?,?,?)"
                            + " RETURNING id",
                        result.plan().kind().name(),
                        result.start(),
                        result.finish(),
                        result.reason());
                this.update("INSERT INTO stress_test_results VALUES(?,?)", id, JSON.toJson(result));
              });
          return null;
        });
  }

  public CompletableFuture<List<Repository.TestEntry>> tests() {
    return this.submit(
        () -> {
          List<Repository.TestEntry> entries = new ArrayList<>();

          try (PreparedStatement p =
                  this.prepare(
                      "SELECT id,started,kind,reason FROM stress_tests ORDER BY id DESC LIMIT 250");
              ResultSet r = p.executeQuery(); ) {
            while (r.next()) {
              entries.add(
                  new Repository.TestEntry(
                      r.getLong(1), r.getLong(2), r.getString(3), r.getString(4)));
            }
          }

          return entries;
        });
  }

  public CompletableFuture<TestResult> result(long id) {
    return this.submit(
        () -> {
          try (PreparedStatement p =
                  this.prepare("SELECT report FROM stress_test_results WHERE test=?", id);
              ResultSet r = p.executeQuery(); ) {
            if (!r.next()) {
              throw new SQLException("Expired report");
            } else {
              return JSON.fromJson(r.getString(1), TestResult.class);
            }
          }
        });
  }

  public CompletableFuture<Void> backup(Path path) {
    return this.submit(
        () -> {
          if (Files.exists(path)) {
            throw new FileAlreadyExistsException(path.toString());
          }

          this.update("VACUUM INTO ?", path.toAbsolutePath().toString());
          return null;
        });
  }

  private void finishSession() {
    try (this.c) {
      this.update(
          "UPDATE monitoring_sessions SET finished=? WHERE id=?",
          System.currentTimeMillis(),
          this.session);
    } catch (SQLException e) {
      this.errors.accept(e);
    }
  }

  private void abort() {
    for (Runnable task : this.queue.shutdownNow()) {
      if (task instanceof Repository.Job<?> job) {
        job.reject(new CancellationException("SQLite shutdown"));
      }
    }
  }

  @Override
  public void close() {
    this.queue.shutdown();

    try {
      if (!this.queue.awaitTermination(15L, TimeUnit.SECONDS)) {
        this.abort();
      }
    } catch (InterruptedException e) {
      this.abort();
      Thread.currentThread().interrupt();
    }
  }

  private record Definition(String label, String unit, String source) {}

  public record Event(long time, String level, String message) {}

  private final class Job<T> implements Runnable {
    final CompletableFuture<T> result = new CompletableFuture<>();
    final Repository.Query<T> task;

    Job(Repository.Query<T> task) {
      this.task = task;
    }

    @Override
    public void run() {
      try {
        this.result.complete(this.task.run());
      } catch (Exception e) {
        this.reject(e);
      }
    }

    void reject(Exception e) {
      this.result.completeExceptionally(e);
      Repository.this.errors.accept(e);
    }
  }

  private interface Query<T> {
    T run() throws Exception;
  }

  public record TestEntry(long id, long time, String kind, String reason) {}
}
