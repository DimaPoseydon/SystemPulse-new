package io.systempulse.hardware.provider;

import io.systempulse.hardware.Frame;
import io.systempulse.hardware.HardwareSensorProvider;
import io.systempulse.hardware.WinKernels;
import io.systempulse.model.Reading;
import io.systempulse.security.Windows;
import java.io.BufferedReader;
import java.io.IOException;
import java.lang.ProcessBuilder.Redirect;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.LoggerFactory;

public final class EmbeddedSensors implements HardwareSensorProvider {
  private final ScheduledExecutorService timeouts =
      Executors.newSingleThreadScheduledExecutor(
          Thread.ofPlatform().daemon().name("sensor-io-timeout").factory());
  private Process child;
  private BufferedReader input;
  private volatile boolean closed;
  private long retryAt;
  private int failures;
  private int missed;
  private boolean seenCpu;
  private final ProcessBuilder helper;
  private final ExecutorService adapter =
      Executors.newSingleThreadExecutor(
          Thread.ofPlatform().daemon().name("gpu-identity").factory());
  private Future<String> lookup;

  public EmbeddedSensors() {
    this(null);
  }

  EmbeddedSensors(ProcessBuilder helper) {
    this.helper = helper;
  }

  private synchronized Process open() throws Exception {
    if (!this.closed && (this.retryAt == 0L || System.nanoTime() >= this.retryAt)) {
      if (this.child != null && this.child.isAlive()) {
        return this.child;
      }

      ProcessBuilder builder = this.helper;
      if (builder == null) {
        Path location =
            Path.of(
                EmbeddedSensors.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        Path dir = location.getParent().resolve("sensors");
        Path program = dir.resolve("SystemPulse.Sensors.exe");
        if (!Files.isRegularFile(program)
            || !Files.isRegularFile(dir.resolve("LibreHardwareMonitorLib.dll"))) {
          this.retryAt = System.nanoTime() + TimeUnit.SECONDS.toNanos(30L);
          return null;
        }

        builder = new ProcessBuilder(program.toString()).directory(dir.toFile());
      }

      this.child = builder.redirectError(Redirect.DISCARD).start();
      this.input = this.child.inputReader(StandardCharsets.UTF_8);
      this.retryAt = 0L;
      return this.child;
    } else {
      return null;
    }
  }

  private synchronized void recover() {
    if (this.child != null) {
      terminate(this.child);
      this.child = null;
      this.input = null;
    }

    this.missed = 0;
    int delay = Math.min(30000, 500 << Math.min(this.failures, 6));
    this.failures = Math.min(6, this.failures + 1);
    this.retryAt = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(delay);
  }

  private static void terminate(Process p) {
    try {
      p.getOutputStream().close();
      if (p.waitFor(350L, TimeUnit.MILLISECONDS)) {
        return;
      }
    } catch (IOException ignored) {
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
    }

    p.destroyForcibly();
  }

  @Override
  public void sample(Frame frame) {
    frame.source = "SystemPulse";

    boolean requested;
    try {
      Process process = this.open();
      if (process == null) {
        frame.missing("cpu.temp", "cpuTemp", "°C", "cpuHelper");
        return;
      }

      requested = this.startLookup();
      ScheduledFuture<?> deadline =
          this.timeouts.schedule(
              process::destroyForcibly, this.seenCpu ? 3500L : 8000L, TimeUnit.MILLISECONDS);

      try {
        process.getOutputStream().write("read\n".getBytes(StandardCharsets.US_ASCII));
        process.getOutputStream().flush();
        read(frame, this.input);
      } finally {
        deadline.cancel(false);
      }
    } catch (Exception ex) {
      frame.missing("cpu.temp", "cpuTemp", "°C", "cpuHelper");
      if (!this.closed) {
        LoggerFactory.getLogger(EmbeddedSensors.class).warn("Sensor helper unavailable", ex);
        this.recover();
      }

      return;
    }

    Reading cpu = frame.values.get("cpu.temp");
    if (cpu != null && cpu.value() != null) {
      this.seenCpu = true;
      this.missed = this.failures = 0;
    } else {
      frame.missing("cpu.temp", "cpuTemp", "°C", Windows.cpuAccessHint());
      if (this.seenCpu && ++this.missed >= 3 && !this.closed) {
        LoggerFactory.getLogger(EmbeddedSensors.class)
            .warn("CPU temperature lost, reopening sensor helper");
        this.recover();
      } else if (!this.seenCpu) {
        this.failures = 0;
      }
    }

    selectGpu(frame, requested ? this.finishLookup() : null);
  }

  private boolean startLookup() {
    if (Windows.HOST && !this.closed && (this.lookup == null || this.lookup.isDone())) {
      this.lookup =
          this.adapter.submit(
              () -> {
                WinKernels.Api api = WinKernels.API;
                return api == null ? null : api.gpuTarget();
              });
      return true;
    } else {
      return false;
    }
  }

  private String finishLookup() {
    if (this.lookup == null) {
      return null;
    }

    try {
      return this.lookup.get(350L, TimeUnit.MILLISECONDS);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
    } catch (ExecutionException | TimeoutException ignored) {
    }

    return null;
  }

  static void selectGpu(Frame frame, String target) {
    List<String> raw =
        frame.values.keySet().stream().filter(k -> k.startsWith("gpu.lhm./gpu-")).toList();
    frame.values.keySet().removeIf(k -> k.startsWith("gpu.") && !k.startsWith("gpu.lhm."));
    frame.identities.remove("gpu.ambiguous");
    frame.identities.remove("gpu.sensor");
    if (target != null) {
      frame.identities.put("gpu.temp", target);
    }

    String vendorId = target == null ? "" : target.substring(target.lastIndexOf(':') + 1);
    String vendor =
        switch (vendorId) {
          case "10de" -> "nvidia";
          case "1002" -> "amd";
          case "8086" -> "intel";
          default -> "";
        };
    String prefix = "gpu.lhm./gpu-" + vendor;
    HashSet<String> devices = new HashSet<>();
    if (!vendor.isEmpty()) {
      for (String id : raw) {
        if (id.startsWith(prefix + "/") || id.startsWith(prefix + "-")) {
          int end = id.indexOf('/', id.indexOf('/', prefix.length()) + 1);
          if (end > 0) {
            devices.add(id.substring(0, end + 1));
          }
        }
      }
    }

    if (devices.size() != 1) {
      frame.missing("gpu.temp", "gpuTemp", "°C", "ambiguousGpu");
    } else {
      String device = devices.iterator().next();
      Frame selected = new Frame();
      selected.source =
          frame.source + " · " + device.substring("gpu.lhm.".length(), device.length() - 1);

      for (String idx : raw) {
        if (idx.startsWith(device)) {
          Reading m = frame.values.get(idx);
          if (m.value() != null) {

            String kind =
                switch (m.unit()) {
                  case "°C" -> "Temperature";
                  case "%" -> "Load";
                  case "MiB" -> "SmallData";
                  case "MHz" -> "Clock";
                  case "W" -> "Power";
                  case "RPM" -> "Fan";
                  default -> "";
                };
            WindowsProvider.decode(
                selected,
                "/gpu-" + vendor + "/0/" + idx.substring(device.length()),
                m.label(),
                kind,
                m.value());
          }
        }
      }

      selected.values.forEach(
          (key, value) -> {
            if (!key.startsWith("gpu.lhm.")) {
              frame.values.put(key, value);
            }
          });
      frame.identities.put("gpu.sensor", device);
    }
  }

  static void read(Frame target, BufferedReader reader) throws IOException {
    Frame batch = new Frame();
    batch.source = "SystemPulse";

    for (int i = 0; i < 4096; i++) {
      String line = reader.readLine();
      if (line == null || line.length() > 2048) {
        throw new IOException("Incomplete sensor frame");
      }

      if (line.equals("END")) {
        target.values.putAll(batch.values);
        return;
      }

      String[] fields = line.split("\\t", -1);
      if (fields.length == 4 && fields[0].startsWith("/")) {
        try {
          WindowsProvider.decode(
              batch, fields[0], fields[1], fields[2], Double.parseDouble(fields[3]));
        } catch (NumberFormatException ignored) {
        }
      }
    }

    throw new IOException("Too many sensor records");
  }

  @Override
  public synchronized void close() {
    this.closed = true;
    this.timeouts.shutdownNow();
    this.adapter.shutdownNow();
    if (this.child != null) {
      terminate(this.child);
    }
  }
}
