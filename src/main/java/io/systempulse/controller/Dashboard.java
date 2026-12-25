package io.systempulse.controller;

import io.systempulse.dto.Snapshot;
import io.systempulse.model.Reading;
import io.systempulse.util.Text;
import io.systempulse.view.Ui;
import java.util.ArrayList;
import java.util.DoubleSummaryStatistics;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import javafx.geometry.Pos;
import javafx.scene.AccessibleRole;
import javafx.scene.Node;
import javafx.scene.control.Alert;
import javafx.scene.control.Alert.AlertType;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.shape.Circle;
import javafx.scene.text.TextAlignment;

final class Dashboard {
  private final MainController c;
  private final List<Consumer<Snapshot>> jobs = new ArrayList<>();
  private static final List<String> PARTS = List.of("cpu", "gpu", "ram", "disk");
  private Health health;
  private long now;

  Dashboard(MainController c) {
    this.c = c;
  }

  Consumer<Snapshot> build() {
    Pane body =
        switch (Ui.palette) {
          case DARK -> this.pulse();
          case LIGHT -> this.balance();
          case ARCADE -> this.retro();
          case COMPACT -> this.compact();
        };
    this.c.content.getChildren().setAll(stretch(body));
    return s -> {
      this.now = System.nanoTime();
      this.health = Health.read(s, this.c.cfg, this.now);
      this.jobs.forEach(j -> j.accept(s));
    };
  }

  static <T extends Region> T stretch(T v) {
    VBox.setVgrow(v, Priority.ALWAYS);
    v.setMaxHeight(Double.MAX_VALUE);
    return v;
  }

  static <T extends Region> T width(T v, double n) {
    v.setMinWidth(n);
    v.setPrefWidth(n);
    v.setMaxWidth(n);
    return v;
  }

  static VBox group(double space, Node... nodes) {
    VBox v = new VBox(space, nodes);
    v.setAlignment(Pos.CENTER_LEFT);
    v.setMinWidth(0.0);
    return v;
  }

  static String name(String key) {
    return Text.t(
        switch (key) {
          case "ram" -> "memory";
          case "disk" -> "systemDrive";
          default -> key;
        });
  }

  static String tempTitle(String key) {
    return Text.t(
        switch (key) {
          case "gpu.temp" -> "ratingGPU";
          case "disk.temp" -> "ratingDisk";
          default -> "ratingCPU";
        });
  }

  static String fmt(Double v, String unit) {
    return v == null ? "—" : Text.num(v) + unit;
  }

  static String percent(Double v) {
    return fmt(v, " %");
  }

  Double val(Snapshot s, String key) {
    return Health.value(s, key, this.c.cfg, this.now);
  }

  String temp(Snapshot s, String key) {
    return fmt(this.val(s, key), " °C");
  }

  String info(Snapshot s, String key) {
    return switch (key) {
      case "cpu", "gpu" -> s.fact(key + "Model");
      case "ram" -> s.fact("ramTotal");
      case "disk" -> s.fact("space");
      default -> s.fact(key);
    };
  }

  static <T extends Node> T click(T card, String title, Runnable run) {
    Ui.style(card, "clickable");
    card.setFocusTraversable(true);
    card.setAccessibleText(title);
    card.setAccessibleRole(AccessibleRole.BUTTON);
    card.setOnMouseClicked(
        e -> {
          if (e.isStillSincePress() && e.getButton() == MouseButton.PRIMARY) {
            run.run();
          }
        });
    card.setOnKeyPressed(
        e -> {
          if (e.getCode() == KeyCode.ENTER || e.getCode() == KeyCode.SPACE) {
            run.run();
            e.consume();
          }
        });
    return card;
  }

  private <T extends Node> T page(T card, String key) {
    return click(card, Text.t(key), () -> this.c.go(key));
  }

  private void explain() {
    Alert d = new Alert(AlertType.INFORMATION);
    d.initOwner(this.c.stage);
    d.setTitle(Text.t("pcScore"));
    d.setHeaderText(
        this.health.headline()
            + "   ·   "
            + (this.health.score() == null ? "—" : this.health.score())
            + " / 100");
    d.setContentText(this.health.description());
    d.getDialogPane().setPrefWidth(530.0);
    d.getDialogPane().getStylesheets().setAll(this.c.root.getStylesheets());
    d.showAndWait();
  }

  private ScoreDial dial(boolean segmented) {
    ScoreDial d = new ScoreDial(segmented);
    this.jobs.add(s -> d.show(this.health));
    return Ui.tip(click(d, Text.t("rateRead"), this::explain), Text.t("rateGuide"));
  }

  private static void tone(Label l, String key) {
    String css = "-fx-text-fill:-" + key + ";";
    if (!css.equals(l.getStyle())) {
      l.setStyle(css);
    }
  }

  private String heat(Snapshot s, String key, String normal) {
    Double v = this.val(s, key + ".temp");
    int limit = this.c.cfg.limit(key);
    return v != null && limit != 0
        ? (v >= limit ? "bad" : (v >= limit - 10 ? "warn" : normal))
        : normal;
  }

  private LivePlot mini(String id, String color, int height) {
    LivePlot plot = new LivePlot(this.c, LivePlot.Mode.MINI, height, id, color);
    this.jobs.add(plot::update);
    return plot;
  }

  static HBox periods(LivePlot plot, boolean pause) {
    HBox row = Ui.style(Ui.row(0.0), "range");
    ArrayList<Button> buttons = new ArrayList<>();

    for (int n : new int[] {1, 5, 15, 60, 1440}) {
      String label = n < 60 ? n + " " + Text.t("minute") : n / 60 + " " + Text.t("hour");
      Button b = Ui.button(label, null, "segment", () -> {});
      b.setId("range-" + n);
      b.setOnAction(
          e -> {
            buttons.forEach(x -> x.getStyleClass().remove("active"));
            b.getStyleClass().add("active");
            plot.period(n * 60000L);
          });
      if (n == 1) {
        b.getStyleClass().add("active");
      }

      row.getChildren().add(b);
      buttons.add(b);
    }

    if (!pause) {
      return row;
    }

    Button stop = Ui.tool("pause", "chartFreeze", () -> {});
    stop.setId("freeze");
    stop.setOnAction(
        e -> {
          boolean freeze = !stop.getStyleClass().contains("active");
          if (freeze) {
            stop.getStyleClass().add("active");
          } else {
            stop.getStyleClass().remove("active");
          }

          stop.setGraphic(Ui.icon(freeze ? "resume" : "pause", 15));
          String hint = Text.t(freeze ? "chartUnfreeze" : "chartFreeze");
          stop.setAccessibleText(hint);
          stop.setTooltip(new Tooltip(hint));
          buttons.forEach(bx -> bx.setDisable(freeze));
          plot.freeze(freeze);
        });
    return Ui.row(8.0, row, stop);
  }

  private VBox pulse() {
    ScoreDial ring = this.dial(true);
    ring.setPrefWidth(195.0);
    ring.setMaxWidth(266.0);
    ring.setMinWidth(125.0);
    Ui.grow(ring);
    ring.setMinWidth(115.0);
    ring.setMaxWidth(265.0);
    Label state = Ui.label("", "statusTitle");
    Label metric = Ui.label("", "heroTemp");
    Label focus = Ui.label("", "h2");
    metric.getStyleClass().add("temperatureValue");
    VBox heroInfo =
        Ui.style(
            group(
                5.0,
                state,
                metric,
                Ui.button(
                    Text.t("ratingSensors"), "next", "sensorButton", () -> this.c.go("sensors"))),
            "heroInfo");
    heroInfo.setPrefWidth(250.0);
    Ui.grow(heroInfo);
    heroInfo.setMinWidth(206.0);
    heroInfo.setMaxWidth(370.0);
    LivePlot plot = new LivePlot(this.c, LivePlot.Mode.AXES, 124, "cpu.temp", "accent");
    VBox chart = group(6.0, Ui.row(8.0, Ui.grow(focus), periods(plot, false)), stretch(plot));
    Ui.grow(chart);
    chart.setPrefWidth(523.0);
    chart.setMinWidth(408.0);
    HBox hero = Ui.style(Ui.row(14.0, ring, heroInfo, chart), "panel hero");
    this.jobs.add(
        s -> {
          String id = this.health.focus();
          state.setText(this.health.headline());
          tone(state, this.health.tone());
          metric.setText(this.temp(s, id));
          metric.setMinHeight(Double.NEGATIVE_INFINITY);
          String ink = this.health.tone().equals("good") ? "accent" : this.health.tone();
          tone(metric, ink);
          String css = "hotFrame";
          if (this.health.tone().equals("bad") != hero.getStyleClass().contains(css)) {
            if (this.health.tone().equals("bad")) {
              hero.getStyleClass().add(css);
            } else {
              hero.getStyleClass().remove(css);
            }
          }

          focus.setText(tempTitle(id));
          plot.source(id, ink);
          plot.update(s);
        });
    chart
        .widthProperty()
        .addListener(
            (o, a, b) ->
                focus.setStyle("-fx-font-size:" + (b.doubleValue() < 490.0 ? 12 : 16) + "px;"));
    VBox table =
        Ui.style(
            Ui.panel(
                Ui.row(
                    8.0,
                    Ui.label(Text.t("partsLive"), "cardTitle"),
                    Ui.gap(),
                    Ui.button(Text.t("devices"), "next", "action", () -> this.c.go("devices")))),
            "parts");
    table.setSpacing(0.0);
    table
        .getChildren()
        .addAll(
            Ui.rule(),
            Ui.style(
                Ui.row(
                    16.0,
                    Ui.equal(Ui.label(Text.t("partName"), "small muted")),
                    Ui.equal(
                        Ui.label(Text.t("load") + " / " + Text.t("ratingLoad"), "small muted")),
                    width(Ui.label(Text.t("temperature"), "small muted"), 117.0),
                    Ui.equal(Ui.label(Text.t("minuteTrend"), "small muted")),
                    width(new Region(), 15.0)),
                "partHeader"));

    for (String k : PARTS) {
      table.getChildren().addAll(Ui.rule(), stretch(this.component(k)));
    }

    HBox bottom = Ui.row(14.0, Ui.equal(this.cooling()), Ui.equal(this.network()));
    return group(14.0, stretch(hero), stretch(table), stretch(bottom));
  }

  private HBox component(String key) {
    Label desc = Ui.label("", "muted small");
    Tooltip tt = new Tooltip();
    desc.setTooltip(tt);
    HBox title =
        Ui.row(13.0, Ui.icon(key, 25), Ui.equal(group(2.0, Ui.label(name(key), "rowName"), desc)));
    Label value = width(Ui.label("", "tableVal"), 81.0);
    value.setAlignment(Pos.CENTER_LEFT);
    ProgressBar progress = new ProgressBar(0.0);
    progress.setMaxWidth(Double.MAX_VALUE);
    HBox meter = Ui.row(10.0, value, Ui.equal(progress), width(new Region(), 12.0));
    Label temp = width(Ui.label("", "tableVal"), 117.0);
    LivePlot graph = new LivePlot(this.c, LivePlot.Mode.MINI, 32, key + ".load", "accent");
    HBox line =
        Ui.style(
            Ui.row(
                16.0, Ui.equal(title), Ui.equal(meter), temp, Ui.equal(graph), Ui.icon("next", 15)),
            "partRow");
    line.setMinHeight(41.0);
    this.jobs.add(
        s -> {
          String data = this.info(s, key);
          desc.setText(data);
          tt.setText(data);
          Double v = this.val(s, key + ".load");
          value.setText(percent(v));
          progress.setProgress(v == null ? 0.0 : v / 100.0);
          temp.setText(this.temp(s, key + ".temp"));
          String tone = this.heat(s, key, "sub");
          tone(temp, tone);
          graph.source(key + ".load", tone.equals("sub") ? "accent" : tone);
          graph.update(s);
        });
    return this.page(line, key);
  }

  private VBox cooling() {
    VBox fans = group(5.0);
    VBox panel =
        Ui.style(
            Ui.panel(
                Ui.row(
                    10.0,
                    Ui.icon("settings", 22),
                    Ui.label(Text.t("cooling"), "cardTitle"),
                    Ui.gap(),
                    Ui.icon("next", 14)),
                Ui.rule(),
                stretch(fans)),
            "bottomDeck");
    this.jobs.add(
        s -> {
          fans.getChildren().clear();

          for (Reading r : s.readings().values()) {
            if (("RPM".equalsIgnoreCase(r.unit()) || r.id().equals("gpu.fanPct"))
                && this.val(s, r.id()) != null) {
              String unit = r.unit().equals("%") ? " %" : " RPM";
              HBox line =
                  Ui.row(
                      8.0,
                      Ui.equal(Ui.label(r.name(), "h3")),
                      Ui.label(fmt(r.value(), unit), "h3 link"));
              if (unit.equals(" %")) {
                ProgressBar bar = width(new ProgressBar(r.value() / 100.0), 90.0);
                line.getChildren().add(bar);
              }

              fans.getChildren().add(stretch(line));
              if (fans.getChildren().size() >= 3) {
                break;
              }
            }
          }

          if (fans.getChildren().isEmpty()) {
            fans.getChildren().add(Ui.label(Text.t("noCooler"), "muted"));
          }
        });
    return this.page(panel, "sensors");
  }

  private VBox network() {
    HBox parts = Ui.row(16.0);

    for (boolean in : List.of(true, false)) {
      String id = in ? "net.in" : "net.out";
      Label v = Ui.label("", "mid");
      VBox meter =
          group(
              3.0,
              Ui.row(
                  5.0,
                  Ui.icon(in ? "in" : "out", 15),
                  Ui.label(Text.t(in ? "download" : "upload"), "muted")),
              v,
              stretch(this.mini(id, "accent", 35)));
      this.jobs.add(
          s -> {
            Double x = this.val(s, id);
            v.setText(x == null ? "—" : Text.num(x * 8.388608) + " " + Text.t("netMb"));
          });
      parts.getChildren().add(Ui.equal(meter));
    }

    return this.page(
        Ui.style(
            Ui.panel(
                Ui.row(
                    9.0,
                    Ui.icon("net", 21),
                    Ui.label(Text.t("net"), "cardTitle"),
                    Ui.gap(),
                    Ui.icon("next", 14)),
                Ui.rule(),
                stretch(parts)),
            "bottomDeck"),
        "net");
  }

  private HBox balance() {
    Label state = Ui.label("", "statusTitle");
    Label note = Ui.label("", "muted");
    note.setWrapText(true);
    note.setTextAlignment(TextAlignment.CENTER);
    note.setMinHeight(Double.NEGATIVE_INFINITY);
    state.setWrapText(true);
    state.setMinHeight(Double.NEGATIVE_INFINITY);
    state.setTextAlignment(TextAlignment.CENTER);
    VBox words = group(5.0, state, note);
    words.setAlignment(Pos.CENTER);
    this.page(words, "sensors");
    this.jobs.add(
        s -> {
          state.setText(this.health.headline());
          tone(state, this.health.tone());
          note.setText(this.health.note());
        });
    VBox left = Ui.style(Ui.panel(stretch(this.dial(false)), words, Ui.rule()), "overviewFacts");
    left.setSpacing(13.0);
    left.setMinWidth(255.0);
    left.setMaxWidth(435.0);
    left.prefWidthProperty().bind(this.c.content.widthProperty().multiply(0.273));

    for (String key : List.of("os", "cpu", "gpu", "ram", "disk")) {
      Label v = Ui.label("", "rowName");
      Tooltip tooltip = new Tooltip();
      v.setTooltip(tooltip);
      v.setWrapText(true);
      v.setMaxHeight(39.0);
      HBox detail =
          Ui.row(
              14.0,
              Ui.icon(key.equals("os") ? "system" : key, 22),
              Ui.equal(group(2.0, Ui.label(name(key), "small muted"), v)));
      left.getChildren().add(this.page(detail, key.equals("os") ? "devices" : key));
      this.jobs.add(
          s -> {
            String text = this.info(s, key);
            v.setText(text);
            tooltip.setText(text);
          });
    }

    LivePlot plot =
        new LivePlot(this.c, LivePlot.Mode.AXES, 127, "cpu.load", "#5861FF")
            .compare("gpu.load", "#00BDA6");
    this.jobs.add(plot::update);
    HBox legend =
        Ui.row(
            7.0,
            this.dotColor("#5861FF"),
            Ui.label("CPU", "h3"),
            width(new Region(), 12.0),
            this.dotColor("#00BDA6"),
            Ui.label("GPU", "h3"));
    VBox history =
        Ui.style(
            Ui.panel(
                Ui.row(
                    8.0, Ui.grow(Ui.label(Text.t("workload"), "cardTitle")), periods(plot, true)),
                legend,
                stretch(plot)),
            "workloadPanel");
    history.setSpacing(7.0);
    history.setPrefHeight(264.0);
    VBox right =
        group(
            14.0,
            stretch(Ui.row(14.0, Ui.equal(this.tile("cpu")), Ui.equal(this.tile("gpu")))),
            stretch(Ui.row(14.0, Ui.equal(this.tile("ram")), Ui.equal(this.tile("disk")))),
            stretch(history));
    return Ui.row(14.0, left, Ui.equal(right));
  }

  Node dotColor(String color) {
    return new Circle(6.0, Color.web(color));
  }

  private VBox tile(String key) {
    String metric = key + ".load";
    boolean heat = key.equals("cpu") || key.equals("gpu");
    Label v = Ui.label("", "tileValue");
    v.setMinWidth(Double.NEGATIVE_INFINITY);
    Label info = Ui.label("", "h3");

    String line =
        switch (key) {
          case "cpu" -> "#2185FF";
          case "gpu" -> "#A164FF";
          case "disk" -> "#FF8C00";
          default -> "#00BE88";
        };
    VBox tile =
        Ui.style(
            Ui.panel(
                Ui.row(
                    12.0,
                    Ui.style(new StackPane(Ui.icon(key, 22)), "tileIcon " + key),
                    Ui.equal(
                        group(
                            2.0,
                            Ui.label(name(key), "h2"),
                            Ui.label(Text.t(heat ? "load" : "chartUse"), "muted small"))),
                    Ui.icon("next", 14)),
                Ui.row(6.0, v, Ui.gap(), heat ? Ui.icon("thermometer", 17) : new Region(), info),
                stretch(this.mini(metric, line, 35))),
            "metricTile");
    tile.setSpacing(5.0);
    tile.setPrefHeight(167.0);
    this.jobs.add(
        s -> {
          v.setText(percent(this.val(s, metric)));
          info.setText(
              heat
                  ? this.temp(s, key + ".temp")
                  : (key.equals("ram")
                      ? s.fact("ramUsed") + " / " + s.fact("ramTotal")
                      : s.fact("space")));
          if (heat) {
            tone(info, this.heat(s, key, "ink"));
          }
        });
    tile.widthProperty()
        .addListener(
            (o, a, b) -> {
              boolean small = b.doubleValue() < 392.0;
              v.setStyle("-fx-font-size:" + (small ? 27 : 38) + "px;");
              if (!heat) {
                info.setStyle("-fx-font-size:" + (small ? 11 : 13) + "px;");
              }
            });
    return this.page(tile, key);
  }

  private VBox retro() {
    Label headline = Ui.label("", "retroCPU");
    LivePlot plot = new LivePlot(this.c, LivePlot.Mode.CRT, 87, "cpu.load", "#35FF1C");
    VBox top = this.page(Ui.style(group(4.0, headline, stretch(plot)), "crtBox"), "cpu");
    top.setPrefHeight(204.0);
    this.jobs.add(
        s -> {
          plot.update(s);
          headline.setText(
              Text.t("cpu").toUpperCase(Locale.ROOT) + "    " + percent(this.val(s, "cpu.load")));
        });
    RetroArt.Digits seven = new RetroArt.Digits();
    RetroArt.Burst burst = new RetroArt.Burst();
    StackPane digits = this.page(Ui.style(new StackPane(seven), "display"), "sensors");
    click(burst, Text.t("rateRead"), this::explain);
    this.jobs.add(
        s -> {
          seven.value(this.val(s, "cpu.temp"));

          burst.value(
              Text.t(
                  switch (this.health.tone()) {
                    case "bad" -> "retroHot";
                    case "warn" -> "retroWarn";
                    case "good" -> "retroOk";
                    default -> "retroNa";
                  }));
        });
    VBox lower =
        group(
            9.0,
            this.retroBar("ram", "#30FE00"),
            this.retroBar("gpu", "#08E8FF"),
            stretch(Ui.row(8.0, Ui.equal(digits), Ui.equal(burst))));
    Instrument mascot = RetroArt.banana();
    mascot.prefWidthProperty().bind(this.c.content.widthProperty().multiply(0.17));
    VBox panel =
        Ui.style(
            group(12.0, stretch(top), stretch(Ui.row(5.0, Ui.equal(lower), mascot))), "retroMain");
    StackPane stage = new StackPane(RetroArt.storm(), panel);
    return group(0.0, stretch(stage));
  }

  private HBox retroBar(String key, String color) {
    Label l = Ui.label("", "retroText");
    RetroArt.Meter meter = new RetroArt.Meter(color);
    StackPane amount = Ui.style(new StackPane(meter), "barBevel");
    StackPane caption = Ui.style(new StackPane(l), "barBevel");
    caption.prefWidthProperty().bind(this.c.content.widthProperty().multiply(0.275));
    caption.setMinWidth(180.0);
    caption
        .widthProperty()
        .addListener(
            (o, old, w) ->
                l.setStyle(
                    "-fx-font-size:"
                        + Math.floor(Math.clamp(w.doubleValue() * 0.065, 12.0, 25.0))
                        + "px;"));
    this.jobs.add(
        s -> {
          Double v = this.val(s, key + ".load");
          l.setText(name(key).toUpperCase(Locale.ROOT) + "  " + percent(v));
          meter.value(v);
        });
    return this.page(Ui.row(5.0, caption, Ui.equal(amount)), key);
  }

  private VBox compact() {
    Button shrink =
        Ui.button(
            Text.t(this.c.isMini() ? "compactFull" : "compactSmall"), "expand", "chip", () -> {});
    shrink.setId("miniWindow");
    shrink.setOnAction(
        e -> {
          this.c.toggleMini();
          shrink.setText(Text.t(this.c.isMini() ? "compactFull" : "compactSmall"));
        });
    ToggleButton pin = new ToggleButton(Text.t("pin"));
    pin.setSelected(this.c.stage.isAlwaysOnTop());
    Ui.style(pin, "chip");
    pin.setOnAction(
        e -> {
          this.c.stage.setAlwaysOnTop(pin.isSelected());
          this.c.cfg.put("pin", pin.isSelected());
          this.c.persist();
        });
    Label alert = Ui.label("", "h3");
    click(alert, Text.t("rateRead"), this::explain);
    this.jobs.add(
        s -> {
          alert.setText(this.health.headline());
          tone(alert, this.health.tone());
        });
    HBox tools = Ui.row(8.0, Ui.equal(alert), pin, shrink);
    VBox grid = group(7.0, tools);

    for (String[] pair :
        new String[][] {
          {"cpu.load", "gpu.load"}, {"cpu.temp", "gpu.temp"}, {"ram.load", "disk.load"}
        }) {
      HBox cards = Ui.row(8.0);

      for (String id : pair) {
        String key = id.split("\\.")[0];
        boolean temp = id.endsWith(".temp");
        String title = temp ? (key.equals("cpu") ? "cpuTemp" : "gpuTemp") : key + "Chart";
        Label value = Ui.label("", "compactValue");
        Label range = Ui.label("", "tiny muted");
        LivePlot plot = new LivePlot(this.c, LivePlot.Mode.GRID, 25, id, Ui.token(key));
        value.setMinWidth(Double.NEGATIVE_INFINITY);
        HBox headline =
            Ui.row(
                7.0,
                Ui.icon(temp ? "thermometer" : key, 16),
                Ui.equal(Ui.label(Text.t(title), "h3")),
                value);
        VBox tile = Ui.style(group(2.0, headline, stretch(plot), range), "panel compactTile");
        this.jobs.add(
            s -> {
              Double v = this.val(s, id);
              String u = temp ? " °C" : " %";
              value.setText(fmt(v, u));
              String token = temp ? this.heat(s, key, Ui.token(key)) : Ui.token(key);
              tone(value, token);
              plot.source(id, token);
              plot.update(s);
              DoubleSummaryStatistics stats =
                  this.c.app.monitor.history.points(id).stream()
                      .filter(p -> p.time() >= s.time() - 60000L)
                      .mapToDouble(p -> p.value())
                      .summaryStatistics();
              range.setText(
                  stats.getCount() == 0L
                      ? Text.t("na")
                      : "1 "
                          + Text.t("minute")
                          + "    ↓ "
                          + Text.num(stats.getMin())
                          + "    ↑ "
                          + Text.num(stats.getMax())
                          + u);
            });
        cards.getChildren().add(Ui.equal((VBox) this.page(tile, key)));
      }

      grid.getChildren().add(stretch(cards));
    }

    return grid;
  }
}
