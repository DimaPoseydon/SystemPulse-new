package io.systempulse.controller;

import java.util.Random;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.image.Image;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.scene.paint.CycleMethod;
import javafx.scene.paint.LinearGradient;
import javafx.scene.paint.Stop;
import javafx.scene.shape.StrokeLineCap;

final class RetroArt {
  private static Image banner;

  static Image logo() {
    if (banner == null) {
      banner = new Image(RetroArt.class.getResource("/ui/arcade.png").toExternalForm());
    }

    return banner;
  }

  static Region strip(final boolean caution) {
    final int h = caution ? 16 : 10;
    Instrument row =
        new Instrument(0.0, h) {
          @Override
          void paint(GraphicsContext g, double w, double height) {
            g.setFill(Color.BLACK);
            g.fillRect(0.0, 0.0, w, h);
            g.setFill(caution ? Color.YELLOW : Color.WHITE);
            if (caution) {
              for (int i = -10; i < w; i += 40) {
                g.fillPolygon(
                    new double[] {i - 8, i + 12, i + 28, i + 8}, new double[] {h, h, 0.0, 0.0}, 4);
              }
            } else {
              for (int i = 0; i < w; i += 10) {
                g.fillRect(i, 0.0, 5.0, 5.0);
                g.fillRect(i + 5, 5.0, 5.0, 5.0);
              }
            }
          }
        };
    row.setMaxHeight(h);
    return row;
  }

  static Instrument storm() {
    Instrument sky =
        new Instrument(0.0, 0.0) {
          @Override
          void paint(GraphicsContext g, double w, double h) {
            Random rng = new Random(13L);
            g.setFill(Color.web("#3F002C"));
            g.fillRect(0.0, 0.0, w, h);

            for (int i = 0; i < 1900; i++) {
              double x = rng.nextDouble() * w;
              double y = rng.nextDouble() * h;
              double r = 1.0 + rng.nextDouble() * 8.0;
              g.setFill(Color.color(0.98, 0.06, 0.65, 0.14));
              g.fillOval(x, y, r, r);
              if (i % 9 == 0) {
                g.setFill(Color.WHITE);
                g.fillOval(x, y, 1.3, 1.3);
              }
            }

            for (int i = 0; i < 48; i++) {
              double x = rng.nextDouble() * w;
              double y = rng.nextDouble() * h;
              double[] a = new double[30];
              double[] b = new double[30];

              for (int k = 0; k < 30; k++) {
                a[k] = x;
                b[k] = y;
                x += rng.nextGaussian() * 10.0;
                y += rng.nextDouble() * 17.0 - 4.0;
              }

              g.setStroke(Color.color(1.0, 0.02, 0.78, 0.13));
              g.setLineWidth(18.0);
              g.strokePolyline(a, b, 30);
              g.setStroke(Color.color(0.94, 0.1, 0.76, 0.35));
              g.setLineWidth(5.0);
              g.strokePolyline(a, b, 30);
              g.setStroke(Color.color(1.0, 0.6, 1.0, 0.65));
              g.setLineWidth(1.0);
              g.strokePolyline(a, b, 30);
            }
          }
        };
    sky.setMouseTransparent(true);
    return sky;
  }

  static Instrument banana() {
    return new Instrument(0.0, 95.0) {
      @Override
      void paint(GraphicsContext g, double w, double h) {
        double s = Math.min(w / 104.0, h / 139.0);
        g.translate((w - 104.0 * s) / 2.0, (h - 139.0 * s) / 2.0);
        g.scale(s, s);
        g.setStroke(Color.web("#542001"));
        g.setLineWidth(4.0);

        for (int i : new int[] {-1, 1}) {
          int x = 52 + i * 22;
          g.strokeLine(52.0, 97.0, x, 125.0);
          g.strokeLine(54.0, 82.0, 52 + i * 39, 54.0);
          g.setFill(Color.WHITE);
          g.fillOval(x - 14, 121.0, 29.0, 14.0);
          g.fillOval(42 + i * 39, 42.0, 19.0, 21.0);
          g.setStroke(Color.WHITE);
          g.setLineWidth(6.0);
          g.strokeLine(52 + i * 39, 48.0, 52 + i * 42, 33.0);
          g.setLineWidth(4.0);
          g.setStroke(Color.web("#542001"));
        }

        g.beginPath();
        g.moveTo(32.0, 5.0);
        g.bezierCurveTo(100.0, 45.0, 91.0, 100.0, 23.0, 111.0);
        g.lineTo(17.0, 103.0);
        g.bezierCurveTo(56.0, 81.0, 61.0, 44.0, 28.0, 12.0);
        g.closePath();
        g.setFill(
            new LinearGradient(
                0.0,
                0.0,
                1.0,
                0.0,
                true,
                CycleMethod.NO_CYCLE,
                new Stop(0.0, Color.ORANGE),
                new Stop(0.65, Color.YELLOW),
                new Stop(1.0, Color.GOLD)));
        g.fill();
        g.stroke();
        g.setFill(Color.BLACK);
        g.fillOval(39.0, 62.0, 32.0, 25.0);
        g.setFill(Color.RED);
        g.fillOval(46.0, 75.0, 18.0, 11.0);

        for (int x : new int[] {43, 59}) {
          g.setFill(Color.WHITE);
          g.fillOval(x - 8, 43.0, 19.0, 22.0);
          g.setFill(Color.BLACK);
          g.fillOval(x - 6, 49.0, 10.0, 12.0);
        }
      }
    };
  }

  static final class Burst extends Instrument {
    String label = "";

    Burst() {
      super(0.0, 90.0);
    }

    void value(String s) {
      this.label = s;
      this.setAccessibleText(s);
      this.requestLayout();
    }

    @Override
    void paint(GraphicsContext g, double w, double h) {
      g.translate(w / 2.0, h / 2.0);
      g.rotate(-8.0);
      double[] x = new double[42];
      double[] y = new double[42];

      for (int i = 0; i < 42; i++) {
        double a = i * Math.PI / 21.0;
        double k = i % 2 == 0 ? 0.48 : 0.35;
        x[i] = w * k * Math.cos(a);
        y[i] = h * k * Math.sin(a);
      }

      g.setFill(Color.YELLOW);
      g.fillPolygon(x, y, 42);
      g.setStroke(Color.RED);
      g.setLineWidth(4.0);
      g.strokePolygon(x, y, 42);
      g.transform(1.0, 0.0, -0.22, 1.0, 0.0, 0.0);
      this.text(g, this.label, Math.min(w * 0.16, h * 0.34), Color.BLACK, 0.0, 0.0, w * 0.71);
    }
  }

  static final class Digits extends Instrument {
    String str = "--°C";

    Digits() {
      super(0.0, 86.0);
    }

    void value(Double temp) {
      this.str = (temp == null ? "--" : String.valueOf(Math.round(temp))) + "°C";
      this.requestLayout();
      this.setAccessibleText(this.str);
    }

    @Override
    void paint(GraphicsContext g, double w, double h) {
      double unit = Math.min(w / (this.str.length() * 6.6 + 1.0), h / 11.0);
      g.translate((w - unit * (this.str.length() * 6.6 - 0.8)) / 2.0, (h - 10.0 * unit) / 2.0);
      g.scale(unit, unit);
      g.transform(1.0, 0.0, -0.09, 1.0, 0.6, 0.0);

      for (char ch : this.str.toCharArray()) {
        String map =
            switch (ch) {
              case '0' -> "abcdef";
              case '1' -> "bc";
              case '2' -> "abged";
              case '3' -> "abgcd";
              case '4' -> "fgbc";
              case '5' -> "afgcd";
              case '6' -> "afgecd";
              case '7' -> "abc";
              case '8' -> "abcdefg";
              case '9' -> "abfgcd";
              case 'C' -> "afed";
              case '°' -> "abfg";
              default -> "g";
            };
        g.save();
        if (ch == 176) {
          g.scale(0.67, 0.7);
        }

        int i = 0;

        for (double[] a :
            new double[][] {
              {0.6, 0.6, 5.0, 0.6},
              {5.1, 0.7, 5.1, 4.9},
              {5.1, 5.1, 5.1, 9.3},
              {0.6, 9.4, 5.0, 9.4},
              {0.5, 5.1, 0.5, 9.3},
              {0.5, 0.7, 0.5, 4.9},
              {0.6, 5.0, 5.0, 5.0}
            }) {
          boolean on = map.indexOf("abcdefg".charAt(i++)) >= 0;
          g.setStroke(on ? Color.web("#FF3122") : Color.web("#2C090E"));
          g.setLineWidth(0.9);
          g.setLineCap(StrokeLineCap.BUTT);
          g.strokeLine(a[0], a[1], a[2], a[3]);
        }

        g.restore();
        g.translate(6.6, 0.0);
      }
    }
  }

  static final class Meter extends Instrument {
    private final String on;
    private double level = -1.0;

    Meter(String on) {
      super(0.0, 28.0);
      this.on = on;
      this.setMaxHeight(46.0);
    }

    void value(Double v) {
      this.level = v == null ? -1.0 : v;
      this.requestLayout();
    }

    @Override
    void paint(GraphicsContext g, double w, double h) {
      double unit = w / 20.0;

      for (int i = 0; i < 20; i++) {
        Color c = i < Math.round(this.level / 5.0) ? this.color(this.on) : Color.web("#542150");
        g.setFill(
            new LinearGradient(
                0.0,
                0.0,
                0.0,
                1.0,
                true,
                CycleMethod.NO_CYCLE,
                new Stop(0.0, c.darker()),
                new Stop(0.24, c.brighter()),
                new Stop(0.44, c),
                new Stop(1.0, c.darker().darker())));
        g.fillRoundRect(unit * i, 1.0, unit - 2.0, h - 2.0, 4.0, 4.0);
        g.setFill(Color.rgb(255, 255, 255, 0.25));
        g.fillRect(unit * i + 2.0, 4.0, unit - 6.0, 2.0);
      }
    }
  }
}
