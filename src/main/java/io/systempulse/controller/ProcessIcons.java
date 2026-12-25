package io.systempulse.controller;

import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.platform.win32.GDI32;
import com.sun.jna.platform.win32.Kernel32;
import com.sun.jna.platform.win32.Shell32;
import com.sun.jna.platform.win32.User32;
import com.sun.jna.platform.win32.WinBase.FILETIME;
import com.sun.jna.platform.win32.WinDef.HBITMAP;
import com.sun.jna.platform.win32.WinDef.HDC;
import com.sun.jna.platform.win32.WinDef.HICON;
import com.sun.jna.platform.win32.WinGDI.BITMAPINFO;
import com.sun.jna.platform.win32.WinGDI.BITMAPINFOHEADER;
import com.sun.jna.platform.win32.WinNT.HANDLE;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.ptr.PointerByReference;
import com.sun.jna.win32.StdCallLibrary;
import io.systempulse.dto.ProcessRow;
import io.systempulse.security.Windows;
import io.systempulse.view.Ui;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import javafx.application.Platform;
import javafx.scene.control.Label;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.image.PixelFormat;
import javafx.scene.image.WritableImage;
import javafx.scene.layout.StackPane;

final class ProcessIcons implements AutoCloseable {
  static final int SIZE = 32;
  private final Map<ProcessIcons.Key, CompletableFuture<Image>> requests = lru(512);
  private final Map<String, Optional<Image>> pathCache = lru(256);
  private final ExecutorService worker =
      new ThreadPoolExecutor(
          0,
          1,
          15L,
          TimeUnit.SECONDS,
          new ArrayBlockingQueue<>(128),
          Thread.ofPlatform().daemon().name("systempulse-icons").factory());
  private boolean closed;

  private static <K, V> Map<K, V> lru(final int limit) {
    return new LinkedHashMap<K, V>(16, 0.75F, true) {
      @Override
      protected boolean removeEldestEntry(Entry<K, V> oldest) {
        return this.size() > limit;
      }
    };
  }

  private CompletableFuture<Image> find(ProcessIcons.Key key) {
    if (!this.closed && Windows.HOST && key.start > 0L && key.pid > 0) {
      CompletableFuture<Image> ready = this.requests.get(key);
      if (ready != null) {
        return ready;
      }

      try {
        CompletableFuture<Image> task =
            CompletableFuture.supplyAsync(
                () -> {
                  try {
                    String path = ProcessIcons.NativeIcons.command(key.pid, key.start);
                    return path == null
                        ? null
                        : this.pathCache
                            .computeIfAbsent(
                                path.toLowerCase(Locale.ROOT),
                                ignored -> Optional.ofNullable(ProcessIcons.NativeIcons.read(path)))
                            .orElse(null);
                  } catch (Exception | LinkageError failure) {
                    return null;
                  }
                },
                this.worker);
        this.requests.put(key, task);
        return task;
      } catch (RejectedExecutionException full) {
        return null;
      }
    } else {
      return null;
    }
  }

  ProcessIcons.Badge badge(ProcessRow p) {
    ProcessIcons.Badge b = new ProcessIcons.Badge();
    b.assign(p);
    return b;
  }

  @Override
  public void close() {
    this.closed = true;
    this.worker.shutdownNow();
    this.requests.clear();
  }

  final class Badge extends StackPane {
    final Label initial = Ui.label("", "appInitial");
    final ImageView graphic = Ui.style(new ImageView(), "processImage");
    private ProcessIcons.Key key;

    Badge() {
      this.setMinSize(26.0, 26.0);
      this.setMaxSize(26.0, 26.0);
      this.graphic.setFitWidth(23.0);
      this.graphic.setFitHeight(23.0);
      this.graphic.setSmooth(true);
      this.getChildren().addAll(this.initial, this.graphic);
    }

    void assign(ProcessRow row) {
      ProcessIcons.Key next =
          row == null ? null : new ProcessIcons.Key(row.pid(), row.start(), row.name());
      if (!Objects.equals(this.key, next)) {
        this.key = next;
        this.graphic.setImage(null);
        this.initial.setVisible(true);
        if (next == null) {
          this.initial.setText("");
        } else {
          String name = row.name();
          this.initial.setText(
              name.isBlank()
                  ? "?"
                  : name.substring(0, name.offsetByCodePoints(0, 1)).toUpperCase(Locale.ROOT));
          this.initial
              .getStyleClass()
              .setAll("label", "appInitial", "mark" + Math.floorMod(name.hashCode(), 4));
          CompletableFuture<Image> result = ProcessIcons.this.find(next);
          if (result != null) {
            if (result.isDone() && !result.isCompletedExceptionally()) {
              this.show(next, result.getNow(null));
            } else {
              result.thenAccept(
                  image -> {
                    if (image != null) {
                      Platform.runLater(() -> this.show(next, image));
                    }
                  });
            }
          }
        }
      }
    }

    private void show(ProcessIcons.Key expected, Image image) {
      if (!ProcessIcons.this.closed && image != null && expected.equals(this.key)) {
        this.graphic.setImage(image);
        this.initial.setVisible(false);
      }
    }
  }

  private record Key(int pid, long start, String name) {}

  static final class NativeIcons {
    static String command(int pid, long started) {
      Kernel32 k = Kernel32.INSTANCE;
      HANDLE handle = k.OpenProcess(4096, false, pid);
      if (handle == null) {
        return null;
      }

      try {
        FILETIME created = new FILETIME();
        if (k.GetProcessTimes(handle, created, new FILETIME(), new FILETIME(), new FILETIME())
            && created.toTime() == started) {
          char[] path = new char[32768];
          IntByReference len = new IntByReference(path.length);
          if (!k.QueryFullProcessImageName(handle, 0, path, len)) {
            return null;
          } else {
            String file = new String(path, 0, len.getValue());
            if (file.length() >= 4
                && file.charAt(1) == ':'
                && file.charAt(2) == '\\'
                && file.toLowerCase(Locale.ROOT).endsWith(".exe")) {
              int kind = k.GetDriveType(file.substring(0, 3));
              return kind != 2 && kind != 3 ? null : file;
            } else {
              return null;
            }
          }
        } else {
          return null;
        }
      } finally {
        k.CloseHandle(handle);
      }
    }

    static Image read(String path) {
      HICON[] icon = new HICON[1];

      try {
        if (Shell32.INSTANCE.ExtractIconEx(path, 0, icon, null, 1) == 1 && icon[0] != null) {
          GDI32 g = GDI32.INSTANCE;
          HDC dc = g.CreateCompatibleDC(null);
          if (dc == null) {
            return null;
          }

          try {
            BITMAPINFO info = new BITMAPINFO();
            BITMAPINFOHEADER head = info.bmiHeader;
            head.biSize = head.size();
            head.biBitCount = 32;
            head.biPlanes = 1;
            head.biWidth = 32;
            head.biHeight = -32;
            head.biCompression = 0;
            PointerByReference address = new PointerByReference();
            HBITMAP buffer = g.CreateDIBSection(dc, info, 0, address, null, 0);
            if (buffer == null) {
              return null;
            }

            try {
              HANDLE old = g.SelectObject(dc, buffer);
              if (old == null) {
                return null;
              }

              try {
                int[] black = draw(dc, icon[0], address.getValue(), (byte) 0);
                int[] white = draw(dc, icon[0], address.getValue(), (byte) -1);
                if (black != null && white != null) {
                  boolean painted = false;

                  for (int i = 0; i < black.length; i++) {
                    int alpha = Math.clamp(255 - (white[i] & 0xFF) + (black[i] & 0xFF), 0, 255);
                    black[i] = alpha << 24 | black[i] & 16777215;
                    if (alpha != 0) {
                      painted = true;
                    }
                  }

                  if (!painted) {
                    return null;
                  }

                  WritableImage image = new WritableImage(32, 32);
                  image
                      .getPixelWriter()
                      .setPixels(0, 0, 32, 32, PixelFormat.getIntArgbPreInstance(), black, 0, 32);
                  return image;
                } else {
                  return null;
                }
              } finally {
                g.SelectObject(dc, old);
              }
            } finally {
              g.DeleteObject(buffer);
            }
          } finally {
            g.DeleteDC(dc);
          }
        } else {
          return null;
        }
      } finally {
        if (icon[0] != null && icon[0].getPointer() != null) {
          User32.INSTANCE.DestroyIcon(icon[0]);
        }
      }
    }

    private static int[] draw(HDC dc, HICON icon, Pointer bits, byte matte) {
      bits.setMemory(0L, 4096L, matte);
      if (!ProcessIcons.NativeIcons.Draw.INSTANCE.DrawIconEx(dc, 0, 0, icon, 32, 32, 0, null, 3)) {
        return null;
      }

      ProcessIcons.NativeIcons.Flush.INSTANCE.GdiFlush();
      return bits.getIntArray(0L, 1024);
    }

    interface Draw extends StdCallLibrary {
      ProcessIcons.NativeIcons.Draw INSTANCE =
          Native.load("user32", ProcessIcons.NativeIcons.Draw.class);

      boolean DrawIconEx(
          HDC dc,
          int x,
          int y,
          HICON icon,
          int width,
          int height,
          int frame,
          Pointer brush,
          int flags);
    }

    interface Flush extends StdCallLibrary {
      ProcessIcons.NativeIcons.Flush INSTANCE =
          Native.load("gdi32", ProcessIcons.NativeIcons.Flush.class);

      boolean GdiFlush();
    }
  }
}
