package io.systempulse.stress;

import com.sun.nio.file.ExtendedOpenOption;
import io.systempulse.hardware.WinKernels;
import io.systempulse.safety.Guard;
import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;
import java.util.zip.CRC32C;

final class Workloads {
  private Workloads() {}

  static void run(
      TestPlan plan, int worker, long start, BooleanSupplier active, IntConsumer heartbeat)
      throws Exception {
    run(plan, worker, start, active, heartbeat, new Workloads.Progress(), null);
  }

  static void run(
      TestPlan plan,
      int worker,
      long start,
      BooleanSupplier active,
      IntConsumer heartbeat,
      Workloads.Progress progress,
      String target)
      throws Exception {
    if (active.getAsBoolean()) {
      try (Workloads.Job job = create(plan, worker, progress, target)) {
        while (active.getAsBoolean() && !Thread.currentThread().isInterrupted()) {
          long now = System.nanoTime();
          double ramp = Math.min(1.0, 0.35 + 0.65 * (now - start) / 2.0E9);
          double duty = plan.intensity() * 0.01 * ramp;
          long busy = (long) (TimeUnit.MILLISECONDS.toNanos(40L) * duty);
          int count = 0;

          do {
            job.batch();
            count++;
          } while (active.getAsBoolean()
              && System.nanoTime() - now < busy
              && !Thread.currentThread().isInterrupted());

          heartbeat.accept(count);
          long spent = System.nanoTime() - now;
          long cycle = Math.max(40000000L, (long) (spent / duty));
          if (active.getAsBoolean()) {
            LockSupport.parkNanos(Math.clamp(cycle - spent, 0L, 500000000L));
          }
        }
      }
    }
  }

  private static Workloads.Job create(
      final TestPlan p, final int worker, final Workloads.Progress progress, String target)
      throws Exception {
    return switch (p.kind()) {
      case CPU -> new Workloads.IntegerTask();
      case FPU -> floatingPoint(worker);
      case RAM -> memory(p, worker, progress);
      case DISK -> new Workloads.DiskTask(p, progress, target);
      case GPU -> new GpuTask(target);
      case COMBINED, STABILITY ->
          new Workloads.Job() {
            final Workloads.Job[] phases =
                new Workloads.Job[] {
                  new Workloads.IntegerTask(),
                  Workloads.floatingPoint(worker),
                  Workloads.memory(p, worker, progress)
                };
            int phase = worker % 3;

            @Override
            public void batch() throws Exception {
              if (p.kind() == TestPlan.Kind.COMBINED) {
                for (Workloads.Job job : this.phases) {
                  job.batch();
                }
              } else {
                this.phases[this.phase].batch();
                this.phase = (this.phase + 1) % 3;
              }
            }
          };
    };
  }

  private static Workloads.Job memory(TestPlan p, int i, Workloads.Progress progress) {
    long total = p.memoryMiB() * 1048576L;
    int n = (int) (total / p.threads() + (i < total % p.threads() ? 1 : 0));
    return new Workloads.MemoryTask(n, progress);
  }

  private static Workloads.Job floatingPoint(int worker) {
    WinKernels.Api api = WinKernels.API;
    return api == null
        ? new Workloads.FloatTask()
        : () -> {
          if (api.checkFpu(worker) != 1) {
            throw new ArithmeticException("FPU mismatch");
          }
        };
  }

  static final class DiskBlocks {
    private static final int MIB = 1048576;
    private final FileChannel file;
    private final ByteBuffer block = ByteBuffer.allocateDirect(1052672).alignedSlice(4096);
    private final long[] checksums = new long[64];
    private final CRC32C crc = new CRC32C();
    private final Workloads.Progress progress;
    private int index;
    private boolean writing = true;

    DiskBlocks(FileChannel file, Workloads.Progress progress) {
      this.file = file;
      this.progress = progress;
    }

    void batch() throws IOException {
      this.block.clear().limit(1048576);
      if (this.writing) {
        long tag = this.index * 1048576L;

        while (this.block.hasRemaining()) {
          this.block.putLong(++tag * -7046029254386353131L);
        }

        this.crc.reset();
        this.crc.update(this.block.flip());
        this.checksums[this.index] = this.crc.getValue();
        this.block.rewind();

        while (this.block.hasRemaining()) {
          if (this.file.write(this.block) <= 0) {
            throw new IOException("No write progress");
          }
        }

        this.progress.written = (this.index + 1L) * 1048576L;
      } else {
        while (this.block.hasRemaining()) {
          if (this.file.read(this.block) <= 0) {
            throw new EOFException();
          }
        }

        this.crc.reset();
        this.crc.update(this.block.flip());
        if (this.crc.getValue() != this.checksums[this.index]) {
          throw new IOException("Disk checksum mismatch");
        }

        if (this.progress.verified < 67108864L) {
          this.progress.verified = (this.index + 1L) * 1048576L;
        }
      }

      if (++this.index == this.checksums.length) {
        if (this.writing) {
          this.file.force(false);
        }

        this.file.position(0L);
        this.writing = false;
        this.index = 0;
      }
    }
  }

  private static final class DiskTask implements Workloads.Job {
    final TestPlan plan;
    final String volume;
    final Workloads.DiskBlocks blocks;

    DiskTask(TestPlan p, Workloads.Progress progress, String volume) throws Exception {
      this.volume = volume;
      this.plan = p;
      Path path =
          Guard.diskRoot(p, false, volume).resolve(".SystemPulse-" + UUID.randomUUID() + ".tmp");
      FileChannel file =
          FileChannel.open(
              path,
              StandardOpenOption.CREATE_NEW,
              StandardOpenOption.READ,
              StandardOpenOption.WRITE,
              StandardOpenOption.DELETE_ON_CLOSE,
              LinkOption.NOFOLLOW_LINKS,
              ExtendedOpenOption.DIRECT);

      try {
        this.blocks = new Workloads.DiskBlocks(file, progress);
      } catch (Throwable e) {
        file.close();
        throw e;
      }
    }

    @Override
    public void batch() throws Exception {
      if (this.blocks.index == 0) {
        Guard.diskRoot(this.plan, !this.blocks.writing, this.volume);
      }

      this.blocks.batch();
    }

    @Override
    public void close() throws Exception {
      this.blocks.file.close();
    }
  }

  private static final class FloatTask implements Workloads.Job {
    private volatile double x = 0.375;

    @Override
    public void batch() {
      double value = this.x;

      for (int i = 0; i < 4096; i++) {
        double a = Math.sin(value);
        double b = Math.cos(value);
        if (!(Math.abs(Math.fma(a, a, b * b) - 1.0) < 1.0E-12)) {
          throw new ArithmeticException("FPU mismatch");
        }

        value = Math.sqrt(2.0 + value) + a * b;
      }

      this.x = value;
    }
  }

  private static final class IntegerTask implements Workloads.Job {
    private volatile long state = 6840178512597976933L;

    @Override
    public void batch() {
      long original = this.state;
      long a = original;
      long b = ~original;
      long c = original ^ -2401053092306725256L;
      long d = -original;

      for (int i = 1; i <= 32768; i++) {
        a = Long.rotateLeft(a + i, 17) ^ -2401053092306725256L;
        b = Long.rotateLeft(b ^ i, 31) + 7046029254386353131L;
        c = Long.rotateLeft(c - i, 23) ^ -7046029254386353131L;
        d = Long.rotateLeft(d + i, 13) - 2685821657736338717L;
      }

      this.state = a ^ b ^ c ^ d;

      for (int i = 32768; i > 0; i--) {
        a = Long.rotateRight(a ^ -2401053092306725256L, 17) - i;
        b = Long.rotateRight(b - 7046029254386353131L, 31) ^ i;
        c = Long.rotateRight(c ^ -7046029254386353131L, 23) + i;
        d = Long.rotateRight(d + 2685821657736338717L, 13) - i;
      }

      if (a != original
          || b != ~original
          || c != (original ^ -2401053092306725256L)
          || d != -original) {
        throw new ArithmeticException("Integer mismatch");
      }
    }
  }

  @FunctionalInterface
  interface Job extends AutoCloseable {
    void batch() throws Exception;

    @Override
    default void close() throws Exception {}
  }

  static final class MemoryTask implements Workloads.Job {
    private final long[] words;
    private int cursor;
    private long pass;
    private static final long STEP = -7046029254386353131L;
    private final int bytes;
    private final Workloads.Progress progress;

    MemoryTask(int n, Workloads.Progress progress) {
      this.progress = progress;
      this.bytes = n;
      this.words = new long[(n + 7) / 8];
    }

    @Override
    public void batch() {
      int end = Math.min(this.words.length, this.cursor + 65536);
      long previous = (this.pass - 1L) * -2960836687051489901L;
      long current = this.pass * -2960836687051489901L;
      long mismatch = 0L;

      for (int i = this.cursor; i < end; i++) {
        if (this.pass > 0L) {
          mismatch |= this.words[i] ^ i * -7046029254386353131L + previous;
        }

        this.words[i] = i * -7046029254386353131L + current;
      }

      if (mismatch != 0L) {
        throw new ArithmeticException("RAM mismatch at block " + this.cursor);
      }

      if (this.pass == 0L) {
        this.progress.written = Math.min(this.bytes, end * 8L);
      }

      if (this.pass == 1L) {
        this.progress.verified = Math.min(this.bytes, end * 8L);
      }

      this.cursor = end;
      if (this.cursor == this.words.length) {
        this.cursor = 0;
        this.pass++;
      }
    }
  }

  static final class Progress {
    volatile long written;
    volatile long verified;
  }
}
