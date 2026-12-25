package io.systempulse.report;

import io.systempulse.util.Text;
import java.util.Locale;

public record ReportMetric(String name, String unit) {
  public static ReportMetric of(String key) {
    if (key.endsWith(".temp.hottest")) {
      String sensor = key.substring(0, key.length() - ".hottest".length());
      return new ReportMetric(of(sensor).name() + " · " + Text.t("sensorPeak"), "°C");
    }
    if (key.startsWith("disk.physical."))
      return new ReportMetric(Text.t("drive") + " " + key.substring(14), "°C");
    return switch (key) {
      case "ram.temp" -> new ReportMetric(Text.t("briefMemory"), "°C");
      case "board.temp" -> new ReportMetric(Text.t("briefBoard"), "°C");
      case "battery.temp" -> new ReportMetric(Text.t("briefBattery"), "°C");
      case "cpu.load" -> new ReportMetric(Text.t("cpuLoad"), "%");
      case "gpu.load" -> new ReportMetric(Text.t("gpuLoad"), "%");
      case "ram.load" -> new ReportMetric(Text.t("ramLoad"), "%");
      case "disk.load" -> new ReportMetric(Text.t("diskLoad"), "%");
      case "disk.busy" -> new ReportMetric(Text.t("reportDiskBusy"), "%");
      case "cpu.temp" -> new ReportMetric(Text.t("reportCpuTemp"), "°C");
      case "gpu.temp" -> new ReportMetric(Text.t("reportGpuTemp"), "°C");
      case "disk.temp" -> new ReportMetric(Text.t("diskTemp") + " · " + Text.t("max"), "°C");
      case "cpu.freq" -> new ReportMetric(Text.t("cpuClock"), "MHz");
      case "gpu.freq" -> new ReportMetric(Text.t("gpuClock"), "MHz");
      case "cpu.power" -> new ReportMetric(Text.t("cpuPower"), "W");
      case "gpu.power" -> new ReportMetric(Text.t("gpuPower"), "W");
      case "disk.read" ->
          new ReportMetric(Text.t("diskReading") + " · " + Text.t("allDrives"), "MiB/s");
      case "disk.write" ->
          new ReportMetric(Text.t("diskWriting") + " · " + Text.t("allDrives"), "MiB/s");
      case "test.batchesPerSecond" ->
          new ReportMetric(Text.t("batchRate"), Text.t("batchesPerSec"));
      default -> {
        if (key.startsWith("disk.mount.")) {
          String drive = key.substring("disk.mount.".length()).toUpperCase(Locale.ROOT);
          String suffix =
              drive.matches("[A-Z]") ? drive + ":" : (drive.equals("TEMP") ? Text.t("TEMP") : "");
          yield new ReportMetric((Text.t("diskTemp") + " " + suffix).strip(), "°C");
        } else {
          yield key.endsWith(".temp")
              ? new ReportMetric(Text.t("temperature"), "°C")
              : new ReportMetric(key.replace('.', ' '), "");
        }
      }
    };
  }

  public String title() {
    return this.unit.isBlank() ? this.name : this.name + " (" + this.unit + ")";
  }
}
