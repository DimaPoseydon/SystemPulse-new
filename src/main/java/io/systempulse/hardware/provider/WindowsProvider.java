package io.systempulse.hardware.provider;

import com.sun.jna.platform.win32.COM.WbemcliUtil.WmiQuery;
import com.sun.jna.platform.win32.COM.WbemcliUtil.WmiResult;
import com.sun.jna.platform.win32.Ole32;
import io.systempulse.hardware.Frame;
import io.systempulse.hardware.HardwareSensorProvider;
import io.systempulse.model.Fact;
import io.systempulse.model.Reading;
import io.systempulse.safety.Guard;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

public final class WindowsProvider implements HardwareSensorProvider {
  private final Map<String, String> physical = new HashMap<>();
  private static final String STORAGE = "ROOT\\Microsoft\\Windows\\Storage";
  private static final String CIM = "ROOT\\CIMV2";
  private final Map<String, Long> retry = new HashMap<>();
  private List<Fact> inventory = List.of();
  private long refreshed;
  private final String sessionId = UUID.randomUUID().toString();

  private <T extends Enum<T>> WmiResult<T> query(String ns, String name, Class<T> cls) {
    if (this.retry.getOrDefault(name, 0L) > System.currentTimeMillis()) {
      return null;
    }

    try {
      return new WmiQuery<>(ns, name, cls).execute(1000);
    } catch (Exception ex) {
      this.retry.put(name, System.currentTimeMillis() + 60000L);
      return null;
    }
  }

  private static <T extends Enum<T>> String str(WmiResult<T> r, T k, int i) {
    return Objects.toString(r.getValue(k, i), "");
  }

  private static <T extends Enum<T>> double val(WmiResult<T> r, T k, int i) {
    try {
      return Double.parseDouble(str(r, k, i));
    } catch (NumberFormatException ex) {
      return Double.NaN;
    }
  }

  @Override
  public void sample(Frame f) {
    Ole32 ole = Ole32.INSTANCE;
    int hr = ole.CoInitializeEx(null, 0).intValue();
    if (hr >= 0) {
      try {
        if (this.refreshed == 0L || f.time - this.refreshed > 60000L) {
          Frame info = new Frame();
          this.inventory(info);
          this.inventory = info.facts;
          this.refreshed = f.time;
        }

        f.facts.addAll(this.inventory);
        f.source = "Windows Storage WMI";
        this.smart(f);
        this.engines(f);
      } finally {
        ole.CoUninitialize();
      }
    }
  }

  private void inventory(Frame f) {
    this.physical.clear();
    WmiResult<WindowsProvider.Disk> disks =
        this.query(
            "ROOT\\Microsoft\\Windows\\Storage", "MSFT_PhysicalDisk", WindowsProvider.Disk.class);
    HashSet<String> duplicates = new HashSet<>();
    if (disks != null) {
      for (int i = 0; i < disks.getResultCount(); i++) {
        String id = str(disks, WindowsProvider.Disk.DEVICEID, i);
        String serial = str(disks, WindowsProvider.Disk.SERIALNUMBER, i).trim();
        if (!serial.isBlank() && !serial.matches("0+")) {
          if (this.physical.containsValue(serial)) {
            duplicates.add(serial);
          }

          this.physical.put(id, serial);
        }
        String kind =
            switch (str(disks, WindowsProvider.Disk.MEDIATYPE, i)) {
              case "3" -> "HDD";
              case "4" -> "SSD";
              case "5" -> "SCM";
              default -> "";
            };
        f.fact(
            "disk",
            "drive#" + id,
            str(disks, WindowsProvider.Disk.FRIENDLYNAME, i)
                + " "
                + kind
                + ("17".equals(str(disks, WindowsProvider.Disk.BUSTYPE, i)) ? " NVMe" : ""));
        f.fact("disk", "vendor#" + id, str(disks, WindowsProvider.Disk.MANUFACTURER, i));

        f.fact(
            "disk",
            "health#" + id,
            switch (str(disks, WindowsProvider.Disk.HEALTHSTATUS, i)) {
              case "0" -> "@healthy";
              case "1", "2" -> "@smartWarning";
              default -> "@na";
            });
      }
    }

    this.physical.values().removeIf(duplicates::contains);
    WmiResult<WindowsProvider.Drive> drives =
        this.query("ROOT\\CIMV2", "Win32_DiskDrive", WindowsProvider.Drive.class);
    if (drives != null) {
      for (int i = 0; i < drives.getResultCount(); i++) {
        f.fact(
            "disk",
            "vendor#" + str(drives, WindowsProvider.Drive.INDEX, i),
            str(drives, WindowsProvider.Drive.MANUFACTURER, i));
        f.fact(
            "disk",
            "status#" + str(drives, WindowsProvider.Drive.MODEL, i),
            str(drives, WindowsProvider.Drive.STATUS, i));
      }
    }

    WmiResult<WindowsProvider.Video> adapters =
        this.query("ROOT\\CIMV2", "Win32_VideoController", WindowsProvider.Video.class);
    if (adapters != null) {
      for (int i = 0; i < adapters.getResultCount(); i++) {
        f.fact(
            "gpu",
            "driver#" + str(adapters, WindowsProvider.Video.NAME, i),
            str(adapters, WindowsProvider.Video.DRIVERVERSION, i));
      }
    }
  }

  static String diskKey(String serial, String fallback) {
    String identity = serial == null ? fallback : serial;
    return "disk.device." + UUID.nameUUIDFromBytes(identity.getBytes(StandardCharsets.UTF_8)) + ".";
  }

  private void smart(Frame f) {
    String tmp = Guard.volumeId(Guard.tempFolder());
    if (tmp != null) {
      f.identities.put("disk.mount.TEMP", tmp);
    }

    WmiResult<WindowsProvider.Smart> r =
        this.query(
            "ROOT\\Microsoft\\Windows\\Storage",
            "MSFT_StorageReliabilityCounter",
            WindowsProvider.Smart.class);
    if (r != null && r.getResultCount() != 0) {
      WmiResult<WindowsProvider.Partition> mounts =
          this.query(
              "ROOT\\Microsoft\\Windows\\Storage",
              "MSFT_Partition",
              WindowsProvider.Partition.class);
      WmiResult<WindowsProvider.VolumeDisk> drives =
          this.query(
              "ROOT\\Microsoft\\Windows\\Storage", "MSFT_Disk", WindowsProvider.VolumeDisk.class);
      double hottest = 0.0;

      for (int i = 0; i < r.getResultCount(); i++) {
        String id = str(r, WindowsProvider.Smart.DEVICEID, i);
        if (id.matches("[0-9]+")) {
          String serial = this.physical.get(id);
          if (serial != null && drives != null) {
            for (int j = 0; j < drives.getResultCount(); j++) {
              if (id.equals(str(drives, WindowsProvider.VolumeDisk.NUMBER, j))
                  && !serial.equals(
                      str(drives, WindowsProvider.VolumeDisk.SERIALNUMBER, j).trim())) {
                serial = null;
                this.refreshed = 0L;
                break;
              }
            }
          }

          String key = diskKey(serial, this.sessionId + "." + id);
          double temp = val(r, WindowsProvider.Smart.TEMPERATURE, i);
          f.temp(key + "temp", "diskTemp#" + id, temp);
          if (temp > 0.0 && temp < 150.0) {
            hottest = Math.max(temp, hottest);
          }

          f.add(key + "hours", "hours#" + id, "h", val(r, WindowsProvider.Smart.POWERONHOURS, i));
          f.add(key + "wear", "wear#" + id, "%", val(r, WindowsProvider.Smart.WEAR, i));
          f.add(
              key + "readErrors",
              "badRead#" + id,
              "",
              val(r, WindowsProvider.Smart.READERRORSUNCORRECTED, i));
          f.add(
              key + "writeErrors",
              "badWrite#" + id,
              "",
              val(r, WindowsProvider.Smart.WRITEERRORSUNCORRECTED, i));
          if (drives != null && mounts != null && this.physical.containsKey(id)) {
            boolean dedicated = false;
            boolean matched = false;

            for (int j = 0; j < drives.getResultCount(); j++) {
              if (id.equals(str(drives, WindowsProvider.VolumeDisk.NUMBER, j))
                  && this.physical
                      .get(id)
                      .equals(str(drives, WindowsProvider.VolumeDisk.SERIALNUMBER, j).trim())
                  && Set.of("3", "11", "17")
                      .contains(str(drives, WindowsProvider.VolumeDisk.BUSTYPE, j))) {
                matched = true;
                if ("false".equalsIgnoreCase(str(drives, WindowsProvider.VolumeDisk.ISBOOT, j))
                    && "false".equalsIgnoreCase(str(drives, WindowsProvider.VolumeDisk.ISSYSTEM, j))
                    && "false"
                        .equalsIgnoreCase(str(drives, WindowsProvider.VolumeDisk.ISREADONLY, j))) {
                  dedicated = true;
                }
              }
            }

            if (matched) {
              for (int m = 0; m < mounts.getResultCount(); m++) {
                if (id.equals(str(mounts, WindowsProvider.Partition.DISKNUMBER, m))) {
                  String letter =
                      str(mounts, WindowsProvider.Partition.DRIVELETTER, m)
                          .toUpperCase(Locale.ROOT);
                  if (letter.matches("\\d+")) {
                    letter = String.valueOf((char) Integer.parseInt(letter));
                  }

                  if (letter.matches("[A-Z]")) {
                    String volume = Guard.volumeId(Path.of(letter + ":\\"));
                    applyVolume(
                        f,
                        letter,
                        volume,
                        tmp,
                        temp,
                        dedicated
                            && "false"
                                .equalsIgnoreCase(str(mounts, WindowsProvider.Partition.ISBOOT, m))
                            && "false"
                                .equalsIgnoreCase(
                                    str(mounts, WindowsProvider.Partition.ISSYSTEM, m)));
                  }
                }
              }
            }
          }
        }
      }

      f.temp("disk.temp", "diskTemp", hottest);
    } else {
      f.fact("disk", "SMART", "@noSmart");
    }
  }

  static void applyVolume(
      Frame f, String letter, String volume, String tempVolume, double temp, boolean dedicated) {
    if (volume != null) {
      if (volume.equals(tempVolume)) {
        f.identities.put("disk.mount.TEMP", volume);
        f.temp("disk.mount.TEMP", "diskTemp#TEMP", temp);
      }

      if (dedicated) {
        f.identities.put("disk.mount." + letter, volume);
        f.temp("disk.mount." + letter, "diskTemp#" + letter + ":", temp);
      }
    }
  }

  private void engines(Frame f) {
    WmiResult<WindowsProvider.Engine> r =
        this.query(
            "ROOT\\CIMV2",
            "Win32_PerfFormattedData_GPUPerformanceCounters_GPUEngine",
            WindowsProvider.Engine.class);
    if (r != null) {
      Map<String, Double> engines = new HashMap<>();

      for (int i = 0; i < r.getResultCount(); i++) {
        String name = str(r, WindowsProvider.Engine.NAME, i);
        double load = val(r, WindowsProvider.Engine.UTILIZATIONPERCENTAGE, i);
        if (Double.isFinite(load) && load >= 0.0) {
          engines.merge(name.replaceFirst("^pid_\\d+_", ""), load, Double::sum);
        }
      }

      f.source = "Windows GPU Engine";
      engines.values().stream()
          .mapToDouble(Double::doubleValue)
          .max()
          .ifPresent(n -> f.add("gpu.load", "engine", "%", Math.min(100.0, n)));
    }
  }

  public static void decode(Frame f, String path, String name, String kind, double value) {
    if (Double.isFinite(value) && !(value < 0.0) && !path.isBlank()) {
      String p = path.toLowerCase(Locale.ROOT);
      String n = name.toLowerCase(Locale.ROOT);
      String group =
          p.contains("gpu-")
              ? "gpu"
              : (p.contains("cpu/")
                  ? "cpu"
                  : (p.matches(".*(hdd|nvme|ssd|storage)/.*") ? "disk" : "board"));

      String unit =
          switch (kind) {
            case "Temperature" -> "°C";
            case "Load", "Control", "Level" -> "%";
            case "Fan" -> "RPM";
            case "Power" -> "W";
            case "Clock" -> "MHz";
            case "Voltage" -> "V";
            case "SmallData" -> "MiB";
            case "Data" -> "GiB";
            case "Factor" -> "";
            default -> null;
          };
      if (unit != null
          && (value != 0.0
              || !kind.equals("Power") && !kind.equals("Clock") && !kind.equals("Voltage"))) {
        String id = group + ".lhm." + path;
        if (!kind.equals("Temperature") || !n.contains("distance")) {
          if (kind.equals("Temperature")) {
            f.temp(id, name, value);
          } else {
            f.add(id, name, unit, value);
          }

          if (group.equals("cpu")) {
            if (kind.equals("Temperature") && value > 0.0 && value < 150.0) {
              Reading old = f.values.get("cpu.temp");
              if (old == null
                  || old.value() == null
                  || !old.source().equals(f.source)
                  || old.value() < value) {
                f.temp("cpu.temp", "cpuTemp", value);
              }
            }

            if (kind.equals("Power") && n.contains("package")) {
              f.add("cpu.power", "cpuPower", "W", value);
            }

            if (kind.equals("Voltage") && n.contains("core")) {
              f.add("board.volt", "voltage", "V", value);
            }
          }

          if (kind.equals("Fan") && !group.equals("gpu")) {
            f.add("board.fan", "fan", "RPM", value);
          }

          if (group.equals("disk") && n.contains("power cycle")) {
            f.add(id + ".cycles", "powerCycles#" + path, "", value);
          }

          if (group.equals("disk") && n.contains("power on hour")) {
            f.add(id + ".hours", "hours#" + path, "h", value);
          }

          if (group.equals("disk") && kind.equals("Temperature")) {
            Reading m = f.values.get("disk.temp");
            if (m == null || m.value() == null || m.value() < value) {
              f.temp("disk.temp", "diskTemp", value);
            }
          }

          if (group.equals("gpu")) {
            int end = p.indexOf('/', p.indexOf('/', p.indexOf("gpu-")) + 1);
            if (end > 0) {
              String device = p.substring(0, end);
              String previous = f.identities.putIfAbsent("gpu.sensor", device);
              if (previous != null && !previous.equals(device)) {
                f.identities.put("gpu.ambiguous", "true");
              }
            }

            if (f.identities.containsKey("gpu.ambiguous")) {
              f.values.remove("gpu.temp");
              f.missing("gpu.temp", "gpuTemp", "°C", "ambiguousGpu");
              return;
            }
          }

          if (group.equals("gpu") && p.matches(".*/gpu-[^/]+/0/.*")) {
            if (kind.equals("Temperature") && (n.contains("core") || n.equals("gpu temperature"))) {
              Reading prev = f.values.get("gpu.temp");
              if (prev == null || prev.value() == null || prev.value() < value) {
                f.temp("gpu.temp", "gpuTemp", value);
              }
            }

            if (kind.equals("Load")) {
              f.prefer(
                  "gpu.load",
                  "gpuLoad",
                  "%",
                  value,
                  n.contains("core")
                      ? 3
                      : (n.equals("gpu total") ? 2 : (n.contains("d3d 3d") ? 1 : -1)));
            }

            if (kind.equals("Power") && (n.contains("package") || n.contains("board"))) {
              f.add("gpu.power", "gpuPower", "W", value);
            }

            if (kind.equals("Clock") && n.contains("core")) {
              f.add("gpu.freq", "gpuClock", "MHz", value);
            }

            if (kind.equals("Clock") && n.contains("memory")) {
              f.add("gpu.memoryClock", "vramClock", "MHz", value);
            }

            if (kind.equals("Fan")) {
              f.add("gpu.fan", "gpuFan", "RPM", value);
            }

            if (n.contains("memory used") && kind.equals("SmallData")) {
              if (n.contains("shared")) {
                f.add("gpu.shared", "gpuShared", "MiB", value);
              } else {
                f.prefer(
                    "gpu.vram",
                    "gpuMem",
                    "MiB",
                    value,
                    n.equals("gpu memory used") ? 2 : (n.contains("dedicated") ? 1 : -1));
              }
            }
          }
        }
      }
    }
  }

  private enum Disk {
    DEVICEID,
    FRIENDLYNAME,
    MANUFACTURER,
    MEDIATYPE,
    BUSTYPE,
    HEALTHSTATUS,
    SERIALNUMBER;
  }

  private enum Drive {
    INDEX,
    MODEL,
    MANUFACTURER,
    STATUS;
  }

  private enum Engine {
    NAME,
    UTILIZATIONPERCENTAGE;
  }

  private enum Partition {
    DISKNUMBER,
    DRIVELETTER,
    ISBOOT,
    ISSYSTEM;
  }

  private enum Smart {
    DEVICEID,
    TEMPERATURE,
    POWERONHOURS,
    WEAR,
    READERRORSUNCORRECTED,
    WRITEERRORSUNCORRECTED;
  }

  private enum Video {
    NAME,
    DRIVERVERSION;
  }

  private enum VolumeDisk {
    NUMBER,
    SERIALNUMBER,
    BUSTYPE,
    ISBOOT,
    ISSYSTEM,
    ISREADONLY;
  }
}
