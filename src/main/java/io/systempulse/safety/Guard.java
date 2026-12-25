package io.systempulse.safety;

import com.sun.jna.Native;
import com.sun.jna.platform.win32.Kernel32;
import io.systempulse.dto.Snapshot;
import io.systempulse.exception.UnsafeTestException;
import io.systempulse.model.Reading;
import io.systempulse.security.Windows;
import io.systempulse.stress.TestPlan;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public final class Guard {
  public static final long MAX_AGE_MS = 4000L;

  private Guard() {}

  public static boolean fresh(Snapshot s, long now) {
    return s.time() > 0L && now >= s.time() && now - s.time() <= 4000L;
  }

  public static List<String> requiredSensors(TestPlan plan) {
    ArrayList<String> ids = new ArrayList<>();
    ids.add("cpu.temp");
    if (plan.gpu()) {
      ids.add("gpu.temp");
    }

    if (plan.disk()) {
      ids.add("disk.mount." + plan.drive());
    }

    return ids;
  }

  public static boolean measured(Snapshot s, String key) {
    Reading reading = s.readings().get(key);
    return reading != null
        && reading.value() != null
        && (!Windows.HOST || !key.equals("cpu.temp") || !reading.source().equals("OSHI"));
  }

  public static Set<String> missing(TestPlan plan, Snapshot s) {
    LinkedHashSet<String> missing = new LinkedHashSet<>();

    for (String id : requiredSensors(plan)) {
      if (!measured(s, id)) {
        missing.add(id);
      }
    }

    return missing;
  }

  public static void check(TestPlan plan, Snapshot s, boolean initial, long now) {
    check(plan, s, initial, now, Set.of());
  }

  public static void check(
      TestPlan plan, Snapshot s, boolean initial, long now, Set<String> acknowledged) {
    plan.validate();
    if (initial && !fresh(s, now)
        || s.time() <= 0L
        || System.nanoTime() - s.nanos() > 4000000000L) {
      fail("timeout");
    }

    for (String id : requiredSensors(plan)) {
      Long at = s.sampledAt().get(id);
      if (at != null && System.nanoTime() - at > 4000000000L) {
        fail("timeout");
      }
    }

    if (s.value("ram.free") == null
        || s.value("ram.free")
            < plan.minFreeMiB() + (initial && plan.memory() ? plan.memoryMiB() : 0)) {
      fail("noMemory");
    }

    if (initial && plan.memory()) {
      Runtime r = Runtime.getRuntime();
      long free = r.maxMemory() - (r.totalMemory() - r.freeMemory());
      if (free < (plan.memoryMiB() + 128L) * 1048576L) {
        fail("noMemory");
      }
    }

    for (String key : missing(plan, s)) {
      if (!acknowledged.contains(key)) {
        fail(
            !initial
                ? "lost"
                : (key.startsWith("cpu.")
                    ? "noCpu"
                    : (key.startsWith("gpu.") ? "noGpuTemp" : "noDiskTemp")));
      }
    }

    if (plan.disk() && s.facts().stream().anyMatch(f -> f.value().equals("@smartWarning"))) {
      fail("smartWarning");
    }

    for (Reading m : s.readings().values()) {
      if (m.unit().equals("°C") && measured(s, m.id()) && controlled(plan, m.group())) {
        temperature(
            m.value(),
            m.group().equals("cpu")
                ? plan.cpuLimit()
                : (m.group().equals("gpu") ? plan.gpuLimit() : plan.diskLimit()),
            initial,
            "lost");
      }
    }
  }

  private static void temperature(Double value, int max, boolean initial, String reason) {
    if (value == null || !Double.isFinite(value) || value <= 0.0) {
      fail(initial ? reason : "lost");
    }

    if (value >= max - (initial ? 5 : 0)) {
      fail(initial ? "tooHot" : "heat");
    }
  }

  public static boolean controlled(TestPlan p, String group) {
    return group.equals("cpu")
        || group.equals("gpu") && p.gpu()
        || group.equals("disk") && p.disk();
  }

  public static String volumeId(Path path) {
    if (Windows.HOST && path != null) {
      char[] mount = new char[1024];
      char[] id = new char[128];
      Kernel32 kernel = Kernel32.INSTANCE;
      return kernel.GetVolumePathName(path.toString(), mount, mount.length)
              && kernel.GetVolumeNameForVolumeMountPoint(Native.toString(mount), id, id.length)
          ? Native.toString(id).toUpperCase(Locale.ROOT)
          : null;
    } else {
      return null;
    }
  }

  public static Path tempFolder() {
    try {
      return Path.of(System.getProperty("java.io.tmpdir")).toRealPath();
    } catch (Exception ignored) {
      return null;
    }
  }

  public static long requiredDiskBytes(TestPlan plan, boolean allocated) {
    return (plan.minDiskMiB() + (allocated ? 0L : 64L)) * 1048576L;
  }

  public static Path diskRoot(TestPlan plan) {
    return diskRoot(plan, false, null);
  }

  public static Path diskRoot(TestPlan plan, boolean allocated, String expectedVolume) {
    if (!Windows.HOST || !plan.disk() || plan.drive() == null) {
      fail("noDiskTemp");
    }

    if (plan.drive().equals("TEMP")) {
      try {
        Path tmp = Path.of(System.getProperty("java.io.tmpdir")).toRealPath();
        if (!Files.isDirectory(tmp)
            || !Files.isWritable(tmp)
            || tmp.getRoot() == null
            || Kernel32.INSTANCE.GetDriveType(tmp.getRoot().toString()) != 3) {
          fail("noDiskTemp");
        }

        if (Files.getFileStore(tmp).getUsableSpace() < requiredDiskBytes(plan, allocated)) {
          fail("lowSpace");
        }

        verifyVolume(tmp, expectedVolume);
        return tmp;
      } catch (IOException e) {
        throw new UnsafeTestException("noDiskTemp");
      }
    } else {
      if (!plan.drive().matches("[A-Z]")) {
        fail("noDiskTemp");
      }

      Path root = Path.of(plan.drive() + ":\\");

      try {
        if (root.equals(Windows.system().getRoot())
            || sameVolume(root, Windows.system().getRoot())
            || Kernel32.INSTANCE.GetDriveType(root.toString()) != 3
            || !root.toRealPath().equals(root)
            || !Files.isWritable(root)
            || Files.isSymbolicLink(root)) {
          fail("noDiskTemp");
        }

        if (Files.getFileStore(root).getUsableSpace() < requiredDiskBytes(plan, allocated)) {
          fail("lowSpace");
        }

        verifyVolume(root, expectedVolume);
        return root;
      } catch (IOException e) {
        throw new UnsafeTestException("noDiskTemp");
      }
    }
  }

  private static void verifyVolume(Path path, String expected) {
    String actual = volumeId(path);
    if (actual == null || expected != null && !expected.equals(actual)) {
      fail("volumeChanged");
    }
  }

  private static boolean sameVolume(Path candidate, Path system) {
    char[] a = new char[128];
    char[] b = new char[128];
    char[] target = new char[1024];
    Kernel32 kernel = Kernel32.INSTANCE;
    return kernel.GetVolumeNameForVolumeMountPoint(candidate.toString(), a, a.length)
            && kernel.GetVolumeNameForVolumeMountPoint(system.toString(), b, b.length)
            && kernel.QueryDosDevice(candidate.toString().substring(0, 2), target, target.length)
                != 0
            && Native.toString(target).startsWith("\\Device\\HarddiskVolume")
        ? Native.toString(a).equalsIgnoreCase(Native.toString(b))
        : true;
  }

  private static void fail(String reason) {
    throw new UnsafeTestException(reason);
  }
}
