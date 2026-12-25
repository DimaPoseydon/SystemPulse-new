package io.systempulse.view;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public enum Palette {
  DARK,
  LIGHT,
  ARCADE,
  COMPACT;

  private final Map<String, String> colors = new HashMap<>();

  Palette() {
    try (InputStream css = Palette.class.getResourceAsStream("/ui/" + this.id() + ".css")) {
      Matcher m =
          Pattern.compile("-([a-z]+)\\s*:\\s*(#[a-fA-F0-9]{6})")
              .matcher(new String(css.readAllBytes(), StandardCharsets.UTF_8));

      while (m.find()) {
        this.colors.put(m.group(1), m.group(2));
      }
    } catch (IOException caught) {
      throw new UncheckedIOException(caught);
    }
  }

  public String id() {
    return this.name().equals("DARK")
        ? "pulse"
        : (this.name().equals("LIGHT") ? "balance" : this.name().toLowerCase(Locale.ROOT));
  }

  public String color(String key) {
    return Objects.requireNonNull(this.colors.get(key), key);
  }

  public static Palette resolve(String id) {
    for (Palette p : values()) {
      if (p.id().equals(id)) {
        return p;
      }
    }

    return !"light".equals(id) && !"sand".equals(id) ? DARK : LIGHT;
  }
}
