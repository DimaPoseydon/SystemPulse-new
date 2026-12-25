package io.systempulse.security;

import com.sun.jna.Platform;
import com.sun.jna.platform.win32.Advapi32Util;
import com.sun.jna.platform.win32.KnownFolders;
import com.sun.jna.platform.win32.Shell32;
import com.sun.jna.platform.win32.Shell32Util;
import com.sun.jna.platform.win32.WinReg;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

public final class Windows {
  public static final boolean HOST = Platform.isWindows();
  private static final String RUN = "Software\\Microsoft\\Windows\\CurrentVersion\\Run";

  private Windows() {}

  public static Path system() {
    return Path.of(Shell32Util.getKnownFolderPath(KnownFolders.FOLDERID_System));
  }

  public static boolean admin() {
    try {
      return HOST
          ? Advapi32Util.isCurrentProcessElevated()
          : "root".equals(System.getProperty("user.name"));
    } catch (RuntimeException | LinkageError e) {
      return false;
    }
  }

  public static String cpuAccessHint() {
    if (!HOST) {
      return "noTemp";
    }

    try {
      if (!Advapi32Util.registryKeyExists(
          WinReg.HKEY_LOCAL_MACHINE, "SYSTEM\\CurrentControlSet\\Services\\PawnIO")) {
        return "cpuDriver";
      } else {
        return admin() ? "cpuUnavailable" : "cpuRights";
      }
    } catch (RuntimeException | LinkageError e) {
      return "cpuAccess";
    }
  }

  public static boolean dark() {
    if (!HOST) {
      return false;
    }

    try {
      return Advapi32Util.registryGetIntValue(
              WinReg.HKEY_CURRENT_USER,
              "Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize",
              "AppsUseLightTheme")
          == 0;
    } catch (RuntimeException e) {
      return false;
    }
  }

  public static boolean packaged() {
    String path = System.getProperty("jpackage.app-path", "");
    return HOST
        && path.toLowerCase(Locale.ROOT).endsWith("\\systempulse.exe")
        && Files.isRegularFile(Path.of(path));
  }

  static boolean currentStartup(String stored, String expected) {
    if (stored != null && expected != null && !expected.isBlank()) {
      String value = stored.strip();
      if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
        value = value.substring(1, value.length() - 1);
      }

      return expected.equalsIgnoreCase(value);
    } else {
      return false;
    }
  }

  public static boolean startupPresent() {
    try {
      return packaged()
          && Advapi32Util.registryValueExists(
              WinReg.HKEY_CURRENT_USER,
              "Software\\Microsoft\\Windows\\CurrentVersion\\Run",
              "SystemPulse");
    } catch (RuntimeException e) {
      return false;
    }
  }

  public static boolean auto() {
    try {
      return startupPresent()
          && currentStartup(
              Advapi32Util.registryGetStringValue(
                  WinReg.HKEY_CURRENT_USER,
                  "Software\\Microsoft\\Windows\\CurrentVersion\\Run",
                  "SystemPulse"),
              System.getProperty("jpackage.app-path"));
    } catch (RuntimeException e) {
      return false;
    }
  }

  public static void startup(boolean enabled) {
    if (!packaged()) {
      throw new UnsupportedOperationException();
    }

    if (enabled) {
      Advapi32Util.registryCreateKey(
          WinReg.HKEY_CURRENT_USER, "Software\\Microsoft\\Windows\\CurrentVersion\\Run");
      Advapi32Util.registrySetStringValue(
          WinReg.HKEY_CURRENT_USER,
          "Software\\Microsoft\\Windows\\CurrentVersion\\Run",
          "SystemPulse",
          "\"" + System.getProperty("jpackage.app-path") + "\"");
    } else if (startupPresent()) {
      Advapi32Util.registryDeleteValue(
          WinReg.HKEY_CURRENT_USER,
          "Software\\Microsoft\\Windows\\CurrentVersion\\Run",
          "SystemPulse");
    }
  }

  public static boolean authorized(Windows.Elevation request) {
    try {
      return request.execute() > 32L;
    } catch (RuntimeException | LinkageError denied) {
      return false;
    }
  }

  public static boolean diagnostics() {
    return HOST
        && authorized(
            () -> {
              Path dir = system();
              return Shell32.INSTANCE
                  .ShellExecute(
                      null,
                      "runas",
                      dir.resolve("perfmon.exe").toString(),
                      "/report",
                      dir.toString(),
                      1)
                  .longValue();
            });
  }

  @FunctionalInterface
  public interface Elevation {
    long execute();
  }
}
