package io.systempulse.util;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.ResourceBundle;
import java.util.ResourceBundle.Control;

public final class Text {
  private static volatile ResourceBundle bundle;

  private Text() {}

  public static void language(String lang) {
    Locale selected = "en".equalsIgnoreCase(lang) ? Locale.ROOT : Locale.forLanguageTag("ru");
    bundle =
        ResourceBundle.getBundle(
            "i18n.messages", selected, Control.getNoFallbackControl(Control.FORMAT_PROPERTIES));
  }

  public static String t(String key) {
    if (key == null) {
      return "";
    }

    int suffix = key.indexOf('#');
    String base = suffix < 0 ? key : key.substring(0, suffix);
    ResourceBundle messages = bundle;
    String label = messages.containsKey(base) ? messages.getString(base) : base;
    return suffix < 0 ? label : label + " " + key.substring(suffix + 1);
  }

  public static String num(double x) {
    return String.format(
        Locale.ROOT,
        Math.abs(x) < 0.1 && x != 0.0
            ? "%.3f"
            : (Math.abs(x) < 100.0 && x != Math.rint(x) ? "%.1f" : "%.0f"),
        x);
  }

  public static String time(long millis, String pattern) {
    return DateTimeFormatter.ofPattern(pattern)
        .format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()));
  }

  public static String date(long millis) {
    return time(millis, "dd.MM.yyyy HH:mm:ss");
  }

  public static String duration(long sec) {
    return "%02d:%02d:%02d".formatted(sec / 3600L, sec % 3600L / 60L, sec % 60L);
  }

  public static String size(long bytes) {
    if (bytes < 0L) {
      return t("na");
    }

    int i = 0;

    double v;
    for (v = bytes; v >= 1024.0 && i < 4; v /= 1024.0) {
      i++;
    }

    return num(v) + " " + List.of("B", "KiB", "MiB", "GiB", "TiB").get(i);
  }

  static {
    language("ru");
  }
}
