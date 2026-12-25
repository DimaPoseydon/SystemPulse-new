package io.systempulse.stress;

import io.systempulse.exception.UnsafeTestException;
import io.systempulse.security.Windows;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.lang.ProcessBuilder.Redirect;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

final class GpuTask implements Workloads.Job {
  private static final AtomicReference<Process> CURRENT = new AtomicReference<>();
  private final Process process;

  GpuTask(String target) throws Exception {
    if (!Windows.HOST || target != null && !target.isBlank()) {
      Path java =
          Path.of(System.getProperty("java.home"), "bin", Windows.HOST ? "java.exe" : "java");
      Path app = Path.of(GpuTask.class.getProtectionDomain().getCodeSource().getLocation().toURI());
      String cp = Files.isDirectory(app) ? System.getProperty("java.class.path") : app.toString();
      this.process =
          new ProcessBuilder(
                  java.toString(),
                  "-Xmx80m",
                  "-cp",
                  cp,
                  (Windows.HOST ? Direct3DWorker.class : OpenClWorker.class).getName(),
                  target == null ? "" : target)
              .directory(app.getParent().toFile())
              .redirectError(Redirect.DISCARD)
              .start();
      if (!CURRENT.compareAndSet(null, this.process)) {
        this.process.destroyForcibly();
        throw new IllegalStateException("GPU busy");
      }

      if (Thread.currentThread().isInterrupted()) {
        this.close();
        throw new InterruptedException();
      }
    } else {
      throw new UnsafeTestException("gpuUnavailable");
    }
  }

  @Override
  public void batch() throws IOException {
    this.process.getOutputStream().write(1);
    this.process.getOutputStream().flush();
    readResponse(this.process.getInputStream());
  }

  static void readResponse(InputStream input) throws IOException {
    int response = input.read();
    if (response == 3) {
      UnsafeTestException failure = new UnsafeTestException("gpuReadFailed");

      try {
        int code = new DataInputStream(input).readInt();
        failure.initCause(new IOException("HRESULT 0x%08X".formatted(code)));
      } catch (EOFException truncated) {
        failure.initCause(truncated);
      }

      throw failure;
    } else {
      checkResponse(response);
    }
  }

  static void checkResponse(int response) {
    if (response == 3) {
      throw new UnsafeTestException("gpuReadFailed");
    }

    if (response == 2) {
      throw new ArithmeticException("GPU mismatch");
    }

    if (response != 1) {
      throw new UnsafeTestException("gpuUnavailable");
    }
  }

  static void halt() {
    Process p = CURRENT.getAndSet(null);
    if (p != null) {
      p.destroyForcibly();
    }
  }

  @Override
  public void close() throws InterruptedException {
    CURRENT.compareAndSet(this.process, null);
    this.process.destroyForcibly();
    this.process.waitFor(1L, TimeUnit.SECONDS);
  }
}
