package io.systempulse.hardware.provider;

import com.sun.jna.Platform;
import io.systempulse.hardware.Frame;
import io.systempulse.hardware.HardwareSensorProvider;
import io.systempulse.model.Fact;
import io.systempulse.security.Windows;
import io.systempulse.util.Text;
import java.io.IOException;
import java.net.SocketException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.DoubleSummaryStatistics;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.DoubleConsumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import oshi.SystemInfo;
import oshi.hardware.Baseboard;
import oshi.hardware.CentralProcessor;
import oshi.hardware.CentralProcessor.LogicalProcessor;
import oshi.hardware.CentralProcessor.ProcessorCache;
import oshi.hardware.CentralProcessor.ProcessorIdentifier;
import oshi.hardware.CentralProcessor.TickType;
import oshi.hardware.ComputerSystem;
import oshi.hardware.Firmware;
import oshi.hardware.GlobalMemory;
import oshi.hardware.GraphicsCard;
import oshi.hardware.HWDiskStore;
import oshi.hardware.HardwareAbstractionLayer;
import oshi.hardware.NetworkIF;
import oshi.hardware.PhysicalMemory;
import oshi.hardware.PowerSource;
import oshi.hardware.Sensors;
import oshi.hardware.SoundCard;
import oshi.hardware.UsbDevice;
import oshi.hardware.VirtualMemory;
import oshi.software.os.OSFileStore;
import oshi.software.os.OperatingSystem;

public final class OshiProvider implements HardwareSensorProvider {
  private static final double MIB = 1048576.0;
  private static final double GIB = 1.0737418E9F;
  private static final Logger LOG = LoggerFactory.getLogger(OshiProvider.class);
  private final SystemInfo system = new SystemInfo();
  private final HardwareAbstractionLayer hw = this.system.getHardware();
  private final OperatingSystem os = this.system.getOperatingSystem();
  private final CentralProcessor cpu = this.hw.getProcessor();
  private long[] lastTicks;
  private long[][] lastLogical;
  private long inventoryAt;
  private List<Fact> inventory = List.of();
  private List<HWDiskStore> disks = List.of();
  private List<NetworkIF> networks = List.of();
  private final Map<String, OshiProvider.Counter> counters = new HashMap<>();

  @Override
  public void sample(Frame f) {
    f.source = "OSHI";
    if (this.inventoryAt == 0L || f.nanos - this.inventoryAt > 120000000000L) {
      Frame data = new Frame();
      this.part(data, "cpu", () -> this.inventory(data));
      this.part(data, "disk", () -> this.disks = this.hw.getDiskStores());
      this.part(data, "net", () -> this.networks = this.hw.getNetworkIFs());
      Set<String> live = new HashSet<>();

      for (HWDiskStore d : this.disks) {
        for (String suffix : List.of(".r", ".w", ".a")) {
          live.add(diskCounter(d) + suffix);
        }
      }

      for (NetworkIF n : this.networks) {
        for (String suffix : List.of(".in", ".out")) {
          live.add(networkCounter(n) + suffix);
        }
      }

      this.counters.keySet().retainAll(live);
      this.inventory = data.facts;
      this.inventoryAt = f.nanos;
    }

    f.facts.addAll(this.inventory);
    this.part(f, "cpu", () -> this.processor(f));
    this.part(f, "ram", () -> this.memory(f));
    this.part(f, "disk", () -> this.storage(f));
    this.part(f, "net", () -> this.network(f));
    this.part(f, "battery", () -> this.battery(f));
    if (!Windows.HOST) {
      this.part(f, "board", () -> this.board(f));
    }

    f.fact("system", "uptime", Text.duration(this.os.getSystemUptime()));
    f.fact("system", "processes", this.os.getProcessCount());
    f.fact("system", "threads", this.os.getThreadCount());
    f.fact(
        "system",
        "heap",
        Text.size(Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()));
  }

  private void part(Frame f, String group, Runnable job) {
    try {
      job.run();
    } catch (RuntimeException | LinkageError ex) {
      LOG.debug("OSHI {}", group, ex);
      f.fact(group, "providerError", "@restricted");
    }
  }

  private void inventory(Frame f) {
    ProcessorIdentifier id = this.cpu.getProcessorIdentifier();
    f.fact("system", "os", this.os + " · " + this.os.getBitness() + " bit");
    f.fact(
        "system",
        "osShort",
        this.os.getFamily()
            + " "
            + this.os.getVersionInfo().getVersion()
            + " · "
            + this.os.getBitness()
            + " bit");
    f.fact("cpu", "cpuModel", id.getName());
    f.fact("cpu", "vendor", id.getVendor());
    f.fact("cpu", "arch", System.getProperty("os.arch"));
    f.fact("cpu", "cores", this.cpu.getPhysicalProcessorCount());
    f.fact("cpu", "threads", this.cpu.getLogicalProcessorCount());
    f.fact("cpu", "sockets", this.cpu.getPhysicalPackageCount());
    f.fact(
        "cpu",
        "maxFreq",
        this.cpu.getMaxFreq() > 0L ? Text.num(this.cpu.getMaxFreq() / 1000000.0) + " MHz" : "@na");
    if (!this.linuxCaches(f)) {
      for (ProcessorCache cache : this.cpu.getProcessorCaches()) {
        f.fact(
            "cpu",
            "cache#L" + cache.getLevel() + " · " + cache.getType(),
            Text.size(cache.getCacheSize()));
      }
    }

    this.part(
        f,
        "ram",
        () -> {
          List<PhysicalMemory> modules = this.hw.getMemory().getPhysicalMemory();
          if (modules.isEmpty()) {
            f.fact("ram", "modules", "@restricted");
          }

          for (PhysicalMemory module : modules) {
            f.fact(
                "ram",
                "module#" + module.getBankLabel(),
                module.getManufacturer()
                    + " · "
                    + module.getMemoryType()
                    + " · "
                    + Text.size(module.getCapacity())
                    + (module.getClockSpeed() > 0L
                        ? " · " + Text.num(module.getClockSpeed() / 1000000.0) + " MHz"
                        : ""));
          }
        });
    this.part(
        f,
        "board",
        () -> {
          ComputerSystem computer = this.hw.getComputerSystem();
          Baseboard board = computer.getBaseboard();
          Firmware bios = computer.getFirmware();
          f.fact("system", "machine", computer.getManufacturer() + " " + computer.getModel());
          f.fact("board", "vendor", board.getManufacturer());
          f.fact("board", "model", board.getModel());
          f.fact("board", "BIOS / UEFI", bios.getVersion());
          f.fact("board", "release", bios.getReleaseDate());

          for (UsbDevice usb : this.hw.getUsbDevices(false)) {
            f.fact("board", "USB", usb.getVendor() + " " + usb.getName());
          }
        });
    this.part(
        f,
        "gpu",
        () -> {
          List<GraphicsCard> cards = this.hw.getGraphicsCards();
          if (cards.isEmpty()) {
            f.fact("gpu", "gpuModel", "@noGpu");
          }

          for (GraphicsCard g : cards) {
            f.fact("gpu", "gpuModel", g.getName());
            f.fact("gpu", "vendor", g.getVendor());
            f.fact("gpu", "driver", g.getVersionInfo());
            f.fact("gpu", "VRAM", g.getVRam() > 0L ? Text.size(g.getVRam()) : "@na");
          }
        });

    for (SoundCard d : this.hw.getSoundCards()) {
      f.fact("board", "audio", d.getName());
    }
  }

  private boolean linuxCaches(Frame f) {
    if (!Platform.isLinux()) {
      return false;
    }

    Path cpu0 = Path.of("/sys/devices/system/cpu/cpu0/cache");
    ArrayList<Fact> facts = new ArrayList<>();

    try (DirectoryStream<Path> entries = Files.newDirectoryStream(cpu0, "index*")) {
      for (Path index : entries) {
        String level = Files.readString(index.resolve("level")).strip();
        String kind = Files.readString(index.resolve("type")).strip();
        String raw = Files.readString(index.resolve("size")).strip();
        if (!raw.matches("[0-9]+K")) {
          return false;
        }

        long bytes = Long.parseLong(raw.substring(0, raw.length() - 1)) * 1024L;
        facts.add(new Fact("cpu", "cache#L" + level + " · " + kind, Text.size(bytes)));
      }
    } catch (IOException | NumberFormatException e) {
      return false;
    }

    facts.sort(Comparator.comparing(Fact::label));
    f.facts.addAll(facts);
    return !facts.isEmpty();
  }

  private void processor(Frame f) {
    long[] ticks = this.cpu.getSystemCpuLoadTicks();
    long[][] logical = this.cpu.getProcessorCpuLoadTicks();
    if (this.lastTicks != null) {
      f.add("cpu.load", "cpuLoad", "%", load(this.lastTicks, ticks));
      Map<String, DoubleSummaryStatistics> cores = new LinkedHashMap<>();
      List<LogicalProcessor> info = this.cpu.getLogicalProcessors();

      for (int i = 0; i < Math.min(logical.length, this.lastLogical.length); i++) {
        double v = load(this.lastLogical[i], logical[i]);
        if (Double.isFinite(v)) {
          f.add("cpu.thread." + i, "thread#" + i, "%", v);
          LogicalProcessor p = info.get(i);
          String k =
              (this.cpu.getPhysicalPackageCount() > 1 ? p.getPhysicalPackageNumber() + "-" : "")
                  + p.getPhysicalProcessorNumber();
          cores.computeIfAbsent(k, n -> new DoubleSummaryStatistics()).accept(v);
        }
      }

      cores.forEach((kx, vx) -> f.add("cpu.core." + kx, "core#" + kx, "%", vx.getAverage()));
    }

    this.lastTicks = ticks;
    this.lastLogical = logical;
    f.positive(
        "cpu.freq",
        "cpuClock",
        "MHz",
        Arrays.stream(this.cpu.getCurrentFreq()).filter(vx -> vx > 0L).average().orElse(-1.0)
            / 1000000.0);
  }

  public static double load(long[] a, long[] b) {
    long total = 0L;
    long idle = 0L;

    for (int i = 0; i < a.length; i++) {
      long d = b[i] - a[i];
      if (d < 0L) {
        return Double.NaN;
      }

      total += d;
      if (i == TickType.IDLE.getIndex() || i == TickType.IOWAIT.getIndex()) {
        idle += d;
      }
    }

    return total == 0L ? Double.NaN : 100.0 * (total - idle) / total;
  }

  private void memory(Frame f) {
    GlobalMemory m = this.hw.getMemory();
    long total = m.getTotal();
    long free = m.getAvailable();
    f.fact("ram", "ramTotal", Text.size(total));
    f.fact("ram", "ramUsed", Text.size(total - free));
    f.fact("ram", "available", Text.size(free));
    f.add("ram.free", "available", "MiB", free / 1048576.0);
    f.add("ram.used", "ramUsed", "GiB", (total - free) / 1.0737418E9F);
    f.add("ram.load", "ramLoad", "%", 100.0 * (total - free) / total);
    VirtualMemory vm = m.getVirtualMemory();
    f.fact(
        "ram", "virtual", Text.size(vm.getVirtualInUse()) + " / " + Text.size(vm.getVirtualMax()));
    f.fact("ram", "swap", Text.size(vm.getSwapUsed()) + " / " + Text.size(vm.getSwapTotal()));
    f.add("ram.swap", "swap", "MiB", vm.getSwapUsed() / 1048576.0);
  }

  private void rate(Frame f, String key, long value, DoubleConsumer consumer) {
    OshiProvider.Counter before = this.counters.put(key, new OshiProvider.Counter(value, f.nanos));
    if (before != null && value >= before.value && f.nanos > before.at) {
      consumer.accept((value - before.value) * 1.0E9 / (f.nanos - before.at));
    }
  }

  private static String diskCounter(HWDiskStore disk) {
    return "disk." + disk.getName() + "/" + disk.getSerial();
  }

  private static String networkCounter(NetworkIF network) {
    return "net." + network.getName() + "/" + network.getMacaddr();
  }

  private void storage(Frame f) {
    DoubleSummaryStatistics reads = new DoubleSummaryStatistics();
    DoubleSummaryStatistics writes = new DoubleSummaryStatistics();
    DoubleSummaryStatistics busy = new DoubleSummaryStatistics();

    for (HWDiskStore d : this.disks) {
      String name = d.getName();
      String id = "disk." + name;
      f.fact("disk", "drive#" + name, d.getModel() + " · " + Text.size(d.getSize()));
      if (d.updateAttributes()) {
        String counter = diskCounter(d);
        this.rate(
            f,
            counter + ".r",
            d.getReadBytes(),
            vx -> {
              reads.accept(vx);
              f.add(id + ".read", "read#" + name, "MiB/s", vx / 1048576.0);
            });
        this.rate(
            f,
            counter + ".w",
            d.getWriteBytes(),
            vx -> {
              writes.accept(vx);
              f.add(id + ".write", "write#" + name, "MiB/s", vx / 1048576.0);
            });
        this.rate(
            f,
            counter + ".a",
            d.getTransferTime(),
            vx -> {
              double activity = Math.min(100.0, vx / 10.0);
              busy.accept(activity);
              f.add(id + ".busy", "busy#" + name, "%", activity);
            });
      }
    }

    if (reads.getCount() > 0L) {
      f.add("disk.read", "read", "MiB/s", reads.getSum() / 1048576.0);
    }

    if (writes.getCount() > 0L) {
      f.add("disk.write", "write", "MiB/s", writes.getSum() / 1048576.0);
    }

    if (busy.getCount() > 0L) {
      f.add("disk.busy", "busy", "%", busy.getMax());
    }

    String systemRoot = System.getenv().getOrDefault("SystemDrive", "/").toLowerCase(Locale.ROOT);

    for (OSFileStore v : this.os.getFileSystem().getFileStores(true)) {
      String mount = v.getMount();
      long total = v.getTotalSpace();
      long free = v.getUsableSpace();
      if (total > 0L
          && free >= 0L
          && !mount.startsWith("/proc/")
          && !mount.startsWith("/sys/")
          && !mount.startsWith("/dev/")
          && !Set.of("tmpfs", "devtmpfs", "proc", "sysfs", "ramfs").contains(v.getType())) {
        f.fact(
            "disk",
            "volume#" + mount + " · " + v.getType(),
            Text.size(free) + " / " + Text.size(total));
        double load = 100.0 * (total - free) / total;
        f.add("disk.fill." + mount, "fill#" + mount, "%", load);
        if (mount.replace("\\", "").equalsIgnoreCase(systemRoot)) {
          f.add("disk.load", "diskLoad", "%", load);
          f.fact("disk", "space", Text.size(total - free) + " / " + Text.size(total));
        }
      }
    }
  }

  private void network(Frame f) {
    DoubleSummaryStatistics in = new DoubleSummaryStatistics();
    DoubleSummaryStatistics out = new DoubleSummaryStatistics();

    for (NetworkIF n : this.networks) {
      String k = n.getName();
      String id = "net." + k;
      if (n.updateAttributes()) {
        String counter = networkCounter(n);
        f.fact("net", "adapter#" + k, n.getDisplayName());

        try {
          f.fact("net", "status", n.queryNetworkInterface().isUp() ? "@up" : "@down");
        } catch (SocketException e) {
          f.fact("net", "status", "@na");
        }

        f.fact("net", "IPv4", String.join(", ", n.getIPv4addr()));
        f.fact("net", "IPv6", String.join(", ", n.getIPv6addr()));
        f.fact("net", "MAC", n.getMacaddr());
        f.fact(
            "net",
            "link",
            n.getSpeed() > 0L ? Text.num(n.getSpeed() / 1000000.0) + " Mbps" : "@na");
        f.fact("net", "traffic", Text.size(n.getBytesRecv()) + " / " + Text.size(n.getBytesSent()));
        this.rate(
            f,
            counter + ".in",
            n.getBytesRecv(),
            v -> {
              in.accept(v);
              f.add(id + ".in", "download#" + k, "MiB/s", v / 1048576.0);
            });
        this.rate(
            f,
            counter + ".out",
            n.getBytesSent(),
            v -> {
              out.accept(v);
              f.add(id + ".out", "upload#" + k, "MiB/s", v / 1048576.0);
            });
      }
    }

    if (in.getCount() > 0L) {
      f.add("net.in", "download", "MiB/s", in.getSum() / 1048576.0);
    }

    if (out.getCount() > 0L) {
      f.add("net.out", "upload", "MiB/s", out.getSum() / 1048576.0);
    }
  }

  private void board(Frame f) {
    Sensors s = this.hw.getSensors();
    f.temp("cpu.temp", "cpuTemp", s.getCpuTemperature());
    f.positive("board.volt", "voltage", "V", s.getCpuVoltage());
    int i = 0;

    for (int rpm : s.getFanSpeeds()) {
      f.positive("board.fan" + (i == 0 ? "" : "." + i), "fan#" + ++i, "RPM", rpm);
    }
  }

  private void battery(Frame f) {
    List<PowerSource> batteries = this.hw.getPowerSources();
    if (batteries.isEmpty()) {
      f.fact("battery", "battery", "@noBattery");
    }

    for (PowerSource b : batteries) {
      String id = "battery." + b.getName();
      f.fact("battery", "model", b.getManufacturer() + " " + b.getDeviceName());
      f.add(id + ".level", "charge#" + b.getName(), "%", b.getRemainingCapacityPercent() * 100.0);
      f.fact(
          "battery",
          "status",
          b.isCharging()
              ? "@charging"
              : (b.isDischarging() ? "@discharging" : (b.isPowerOnLine() ? "@ac" : "@na")));
      f.fact(
          "battery",
          "remaining",
          b.getTimeRemainingEstimated() > 0.0
              ? Text.duration((long) b.getTimeRemainingEstimated())
              : "@na");
      int full = b.getMaxCapacity();
      int design = b.getDesignCapacity();
      f.fact("battery", "design", design > 0 ? design + " " + b.getCapacityUnits() : "@na");
      f.fact("battery", "actual", full > 0 ? full + " " + b.getCapacityUnits() : "@na");
      if (full > 0 && design > 0) {
        f.add(id + ".wear", "wear", "%", Math.max(0.0, 100.0 - 100.0 * full / design));
      }

      f.fact("battery", "cycles", b.getCycleCount() >= 0 ? b.getCycleCount() : "@na");
      f.temp(id + ".temp", "batteryTemp", b.getTemperature());
    }
  }

  private record Counter(long value, long at) {}
}
