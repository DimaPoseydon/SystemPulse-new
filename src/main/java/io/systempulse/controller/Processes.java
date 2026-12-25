package io.systempulse.controller;

import io.systempulse.dto.ProcessRow;
import io.systempulse.dto.Snapshot;
import io.systempulse.hardware.provider.WinProcesses;
import io.systempulse.monitoring.History;
import io.systempulse.security.Windows;
import io.systempulse.util.Text;
import io.systempulse.view.Plot;
import io.systempulse.view.Ui;
import java.awt.Desktop;
import java.lang.ProcessHandle.Info;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.DoubleSupplier;
import java.util.function.Function;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.collections.transformation.SortedList;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar.ButtonData;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.DialogPane;
import javafx.scene.control.Label;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableColumn.SortType;
import javafx.scene.control.TableRow;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

final class Processes {
  private final MainController c;
  private final ProcessIcons icons;
  private final TextField search = new TextField();
  private final ToggleGroup scope = new ToggleGroup();
  private final TableView<ProcessRow> table = Ui.table();
  private final ObservableList<ProcessRow> source = FXCollections.observableArrayList();
  private final Label totals = Ui.label("", "small muted");
  private final Label selected = Ui.grow(Ui.label("", "h3"));
  private final Button pause = Ui.button("", "pause", "tool", this::pause);
  private final Button info = Ui.button(Text.t("taskDetails"), "about", "", this::details);
  private final Button folder = Ui.tool("folder", "showFolder", () -> this.action("showFolder"));
  private final Button focus =
      Ui.button(Text.t("switchApp"), "expand", "", () -> this.action("switchApp"));
  private final Button close =
      Ui.button(Text.t("closeApp"), "close", "closeApp", () -> this.action("closeApp"));
  private final List<Consumer<Snapshot>> metrics = new ArrayList<>();
  private Snapshot displayed = Snapshot.empty();
  private boolean paused;
  private boolean oneFrame;
  private boolean updating;
  private double memoryScale = 1.0;

  Processes(MainController c) {
    this.c = c;
    this.icons = c.icons;
  }

  Consumer<Snapshot> build() {
    HBox cards = Ui.row(12.0);

    for (String id : List.of("cpu.load", "ram.load", "disk.read", "disk.write")) {
      cards.getChildren().add(Ui.equal(this.card(id)));
    }

    HBox modes = Ui.style(Ui.row(3.0), "segments");

    for (String key :
        Windows.HOST ? List.of("all", "apps", "busyTasks") : List.of("all", "busyTasks")) {
      ToggleButton toggle = Ui.style(new ToggleButton(Text.t(key)), "segment");
      toggle.setToggleGroup(this.scope);
      toggle.setUserData(key);
      toggle.setId("scope-" + key);
      if (key.equals("all")) {
        toggle.setSelected(true);
      }

      if (key.equals("busyTasks")) {
        Ui.tip(toggle, Text.t("activeHelp"));
      }

      modes.getChildren().add(toggle);
    }

    this.scope
        .selectedToggleProperty()
        .addListener(
            (o, a, b) -> {
              if (b == null) {
                this.scope.selectToggle(a);
              } else {
                this.filter();
              }
            });
    this.search.setPromptText(Text.t("searchTasks"));
    this.search.setId("processSearch");
    this.search.setPrefWidth(242.0);
    this.search.setMinWidth(105.0);
    this.search.textProperty().addListener((o, a, b) -> this.filter());
    this.pause.setId("pauseProcess");
    this.updatePause();
    Button refresh =
        Ui.tool(
            "history",
            "refresh",
            () -> {
              this.oneFrame = true;
              this.c.app.monitor.refresh();
            });
    refresh.setId("refreshProcess");
    HBox bar = Ui.row(9.0, modes, this.search, Ui.gap(), this.totals, this.pause, refresh);
    this.configureTable();
    HBox actions =
        Ui.row(8.0, this.selected, this.info, Ui.tool("copy", "copy", this::copy), this.folder);
    ((Button) actions.getChildren().get(2)).disableProperty().bind(this.info.disableProperty());
    if (Windows.HOST) {
      actions.getChildren().addAll(this.focus, this.close);
    }

    VBox panel = Ui.style(Ui.panel(bar, this.table, actions), "processPanel");
    this.c.content.getChildren().addAll(cards, panel);
    this.table
        .prefHeightProperty()
        .bind(Bindings.max(200, this.c.scroll.heightProperty().subtract(274)));
    this.table.setMinHeight(190.0);
    this.selection();
    return s -> {
      if (!this.paused || this.oneFrame) {
        this.oneFrame = false;
        this.displayed = s;
        double used = Optional.ofNullable(s.value("ram.used")).orElse(0.0);
        double free = Optional.ofNullable(s.value("ram.free")).orElse(0.0);
        this.memoryScale = Math.max(1.0, (used * 1024.0 + free) * 1048576.0);
        this.metrics.forEach(job -> job.accept(s));
        this.filter();
      }
    };
  }

  private VBox card(String id) {
    String group = id.substring(0, id.indexOf('.'));

    String title =
        switch (id) {
          case "cpu.load" -> "CPU";
          case "ram.load" -> "RAM";
          case "disk.read" -> Text.t("diskReading");
          default -> Text.t("diskWriting");
        };
    Label heading = Ui.grow(Ui.label(title, "muted small"));
    Label value = Ui.label("—", "mid");
    Plot plot = new Plot(25, true);
    VBox box = Ui.style(Ui.panel(Ui.row(7.0, Ui.dot(group), heading), value, plot), "processCard");
    box.setSpacing(3.0);
    this.metrics.add(
        s -> {
          String metric = id;
          if (id.startsWith("disk.") && s.value(id) == null) {
            metric = id.equals("disk.read") ? "processes.count" : "processes.threads";
          }

          heading.setText(
              metric.equals(id)
                  ? title
                  : Text.t(metric.endsWith("count") ? "processes" : "threads"));
          Double n = s.value(metric);
          value.setText(
              n == null
                  ? "—"
                  : (metric.endsWith("load")
                      ? Text.num(n) + "%"
                      : (metric.startsWith("processes.") ? Text.num(n) : rateText(n * 1048576.0))));
          List<History.Point> points = this.c.app.monitor.history.points(metric);
          long from =
              points.isEmpty()
                  ? s.time() - 60000L
                  : Math.max(points.getFirst().time(), s.time() - 60000L);
          plot.data(
              List.of(new Plot.Line("", group, points)),
              Math.min(from, s.time() - 1L),
              s.time(),
              "",
              0.0);
        });
    return box;
  }

  private void updatePause() {
    String text = Text.t(this.paused ? "resumeTasks" : "pauseTasks");
    this.pause.setGraphic(Ui.icon(this.paused ? "resume" : "pause", 17));
    this.pause.setAccessibleText(text);
    this.pause.setTooltip(new Tooltip(text));
  }

  private void pause() {
    this.paused = !this.paused;
    this.updatePause();
    if (!this.paused) {
      this.c.app.monitor.refresh();
    }

    this.filter();
  }

  static String rateText(Double v) {
    return v != null && !(v < 0.0) ? Text.size(Math.round(v)) + "/s" : "—";
  }

  static String state(ProcessRow p) {
    return Text.t("state" + p.state());
  }

  private static String memory(long value) {
    return value < 0L ? "—" : Text.size(value);
  }

  private static String percent(Double value) {
    return value == null ? "—" : Text.num(value) + "%";
  }

  private void configureTable() {
    this.table.setId("processTable");
    this.table.getStyleClass().add("taskTable");
    SortedList<ProcessRow> sorted = new SortedList<>(this.source);
    sorted.comparatorProperty().bind(this.table.comparatorProperty());
    this.table.setItems(sorted);
    this.table.setFixedCellSize(42.0);
    this.table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
    TableColumn<ProcessRow, ProcessRow> name = new TableColumn<>(Text.t("process"));
    name.setPrefWidth(240.0);
    name.setMinWidth(134.0);
    name.setComparator(Comparator.comparing(ProcessRow::name, String.CASE_INSENSITIVE_ORDER));
    name.setCellValueFactory(e -> new ReadOnlyObjectWrapper<>(e.getValue()));
    this.table.getColumns().add(name);
    name.setCellFactory(
        tc ->
            new TableCell<ProcessRow, ProcessRow>() {
              final ProcessIcons.Badge badge = Processes.this.icons.badge(null);
              final Label text = Ui.grow(Ui.label("", "h3"));
              final HBox box = Ui.row(9.0, this.badge, this.text);
              final Tooltip tip = new Tooltip();

              {
                this.box.prefWidthProperty().bind(this.widthProperty().subtract(17));
              }

              protected void updateItem(ProcessRow v, boolean empty) {
                super.updateItem(v, empty);
                this.setText(null);
                this.badge.assign(empty ? null : v);
                if (!empty && v != null) {
                  this.text.setText(v.name());
                  this.tip.setText(v.name());
                  this.setGraphic(this.box);
                  this.setTooltip(this.tip);
                } else {
                  this.setGraphic(null);
                  this.setTooltip(null);
                }
              }
            });
    TableColumn<ProcessRow, Integer> pid = Ui.col(this.table, "PID", 76.0, ProcessRow::pid);
    pid.setMinWidth(60.0);
    pid.setMaxWidth(92.0);
    TableColumn<ProcessRow, Double> cpu =
        this.number("CPU", 102, ProcessRow::cpu, Processes::percent, () -> 100.0, "cpu");
    TableColumn<ProcessRow, Double> ram =
        this.number(
            "RAM",
            128,
            p -> p.bytes() < 0L ? null : (double) p.bytes(),
            v -> v == null ? "—" : Text.size(v.longValue()),
            () -> this.memoryScale,
            "ram");
    this.number("read", 112, ProcessRow::readRate, Processes::rateText, null, "");
    this.number("write", 112, ProcessRow::writeRate, Processes::rateText, null, "");
    TableColumn<ProcessRow, Integer> threads =
        Ui.col(this.table, "threads", 90.0, ProcessRow::threads);
    threads.visibleProperty().bind(this.table.widthProperty().greaterThan(890));
    TableColumn<ProcessRow, String> state = Ui.col(this.table, "status", 141.0, Processes::state);
    state.setMinWidth(103.0);
    state.visibleProperty().bind(this.table.widthProperty().greaterThan(790));
    cpu.setSortType(SortType.DESCENDING);
    ram.setSortType(SortType.DESCENDING);
    this.table.getSortOrder().add(ram);
    this.table
        .getSelectionModel()
        .selectedItemProperty()
        .addListener(
            (o, a, b) -> {
              if (!this.updating) {
                if (b != null && b.start() <= 0L && !this.paused) {
                  this.paused = true;
                  this.updatePause();
                  this.c.toast(Text.t("limitedPaused"), "INFO");
                }

                this.selection();
              }
            });
    this.table.setRowFactory(
        tv -> {
          TableRow<ProcessRow> row = new TableRow<>();
          row.setOnMouseClicked(
              e -> {
                if (!row.isEmpty()
                    && e.getButton() == MouseButton.PRIMARY
                    && e.getClickCount() == 2) {
                  this.details();
                }
              });
          return row;
        });
    this.table.setOnKeyPressed(
        e -> {
          if (e.getCode() == KeyCode.ENTER) {
            this.details();
          }

          if (e.isShortcutDown() && e.getCode() == KeyCode.C) {
            this.copy();
          }
        });
  }

  private TableColumn<ProcessRow, Double> number(
      String title,
      int width,
      Function<ProcessRow, Double> get,
      Function<Double, String> format,
      DoubleSupplier scale,
      String kind) {
    TableColumn<ProcessRow, Double> column = Ui.col(this.table, title, width, get);
    column.setMinWidth(kind.isEmpty() ? 83.0 : 82.0);
    column.setComparator(Comparator.nullsFirst(Double::compare));
    column.setCellFactory(
        tc ->
            new TableCell<ProcessRow, Double>() {
              final Region fill = Ui.style(new Region(), "meter " + kind);
              final Label value = Ui.label("", "small");
              final StackPane area = new StackPane(this.fill, this.value);

              {
                this.area.setAlignment(Pos.CENTER_LEFT);
                this.area.prefWidthProperty().bind(this.widthProperty().subtract(17));
              }

              protected void updateItem(Double n, boolean empty) {
                super.updateItem(n, empty);
                this.setText(null);
                this.setGraphic(null);
                this.setTooltip(null);
                if (!empty) {
                  this.value.setText(format.apply(n));
                  this.fill.maxWidthProperty().unbind();
                  double ratio =
                      scale != null && n != null
                          ? Math.clamp(n / scale.getAsDouble(), 0.0, 1.0)
                          : 0.0;
                  this.fill.maxWidthProperty().bind(this.area.widthProperty().multiply(ratio));
                  this.fill.setVisible(ratio > 0.0);
                  this.setGraphic(this.area);
                  this.setTooltip(
                      new Tooltip(
                          this.value.getText() + (scale == null ? " · " + Text.t("ioHint") : "")));
                }
              }
            });
    return column;
  }

  private ProcessRow current() {
    return this.table.getSelectionModel().getSelectedItem();
  }

  private void filter() {
    String q = this.search.getText().strip().toLowerCase(Locale.ROOT);
    String mode = this.scope.getSelectedToggle().getUserData().toString();
    ProcessRow before = this.current();
    List<ProcessRow> rows =
        this.displayed.processes().stream()
            .filter(
                p -> {
                  return switch (mode) {
                    case "apps" -> p.app();
                    case "busyTasks" -> p.busy();
                    default -> true;
                  };
                })
            .filter(
                p ->
                    q.isEmpty()
                        || p.name().toLowerCase(Locale.ROOT).contains(q)
                        || Integer.toString(p.pid()).contains(q))
            .toList();
    this.updating = true;

    try {
      if (!this.source.equals(rows)) {
        this.table.getSelectionModel().clearSelection();
        this.source.setAll(rows);
        if (before != null) {
          rows.stream()
              .filter(before::sameProcess)
              .findFirst()
              .ifPresent(this.table.getSelectionModel()::select);
        }
      }
    } finally {
      this.updating = false;
    }

    this.totals.setText(
        (this.paused ? Text.t("pausedTasks") + "  ·  " : "")
            + rows.size()
            + " / "
            + this.displayed.processes().size());
    this.totals.setTooltip(
        new Tooltip(Text.t("lastSample") + "  " + Text.time(this.displayed.time(), "HH:mm:ss")));
    if (rows.isEmpty()) {
      this.table.setPlaceholder(
          Ui.note(this.displayed.processes().isEmpty() ? "standby" : "notFound"));
    }

    this.selection();
  }

  private void selection() {
    ProcessRow p = this.current();
    this.selected.setText(p == null ? Text.t("pickTask") : p.name() + "  ·  PID " + p.pid());
    this.selected.setTooltip(p == null ? null : new Tooltip(p.name() + "   " + state(p)));
    this.info.setDisable(p == null);
    this.folder.setDisable(p == null || p.start() <= 0L);
    this.close.setDisable(!WinProcesses.allowed(p));
    this.focus.setDisable(!WinProcesses.allowed(p));
  }

  private Map<String, String> facts(ProcessRow p) {
    Map<String, String> pairs = new LinkedHashMap<>();
    pairs.put("PID", p.pid() + "");
    pairs.put("status", state(p));
    Optional<ProcessRow> parent =
        this.displayed.processes().stream()
            .filter(row -> row.pid() == p.parent() && row.start() > 0L && row.start() <= p.start())
            .findFirst();
    pairs.put(
        "parentTask",
        parent
            .<String>map(v -> v.name() + "  ·  PID " + p.parent())
            .orElse(p.parent() > 0 ? "PID " + p.parent() : "—"));
    pairs.put("startTime", p.start() > 0L ? Text.date(p.start()) : "—");
    pairs.put(
        "uptime",
        p.start() > 0L
            ? Text.duration(Math.max(0L, this.displayed.time() - p.start()) / 1000L)
            : "—");
    pairs.put("threads", p.threads() + "");
    pairs.put("CPU", percent(p.cpu()));
    pairs.put("RAM", memory(p.bytes()));
    pairs.put(
        "read", rateText(p.readRate()) + "   ·   " + memory(p.read()) + " " + Text.t("totalIO"));
    pairs.put(
        "write",
        rateText(p.writeRate()) + "   ·   " + memory(p.written()) + " " + Text.t("totalIO"));
    return pairs;
  }

  private void copy() {
    ProcessRow p = this.current();
    if (p != null) {
      StringBuilder s = new StringBuilder(p.name()).append('\n');
      this.facts(p).forEach((k, v) -> s.append(Text.t(k)).append("   ").append(v).append('\n'));
      this.c.clipboard(s.toString());
    }
  }

  private void details() {
    ProcessRow p = this.current();
    if (p != null) {
      Dialog<ButtonType> dialog = new Dialog<>();
      dialog.setTitle(Text.t("taskDetails"));
      dialog.initOwner(this.c.stage);
      DialogPane pane = dialog.getDialogPane();
      pane.getStylesheets().setAll(this.c.root.getStylesheets());
      VBox box =
          new VBox(
              5.0,
              Ui.row(
                  10.0,
                  this.icons.badge(p),
                  Ui.grow(Ui.label(p.name(), "h2")),
                  Ui.label(Text.time(this.displayed.time(), "HH:mm:ss"), "small muted")),
              Ui.rule());
      this.facts(p).forEach((k, v) -> box.getChildren().add(Devices.property(Text.t(k), v)));
      box.getChildren().add(Ui.note("ioHint"));
      pane.setContent(box);
      pane.setPrefWidth(505.0);
      pane.getButtonTypes().add(new ButtonType(Text.t("close"), ButtonData.CANCEL_CLOSE));
      dialog.showAndWait();
    }
  }

  private void action(String key) {
    ProcessRow p = this.current();
    if (p != null) {
      if (!key.equals("closeApp")
          || this.c.confirmText(
              Text.t("askCloseTask") + "\n\n" + p.name() + "  ·  PID " + p.pid())) {
        CompletableFuture.<Boolean>supplyAsync(
                () -> {
                  try {
                    if (key.equals("showFolder")) {
                      Path path =
                          WinProcesses.identity(p)
                              .flatMap(Info::command)
                              .map(Path::of)
                              .orElseThrow();
                      if (path.isAbsolute()
                          && Files.isRegularFile(path)
                          && path.getParent() != null) {
                        Desktop.getDesktop().open(path.getParent().toFile());
                        return true;
                      } else {
                        return false;
                      }
                    } else {
                      return Windows.HOST && WinProcesses.windowAction(p, key.equals("closeApp"));
                    }
                  } catch (Exception | LinkageError ex) {
                    return false;
                  }
                },
                this.c.app.io)
            .thenAccept(
                ok ->
                    Platform.runLater(
                        () -> {
                          if (!ok) {
                            this.c.toast(Text.t("taskUnavailable"), "ERROR");
                          } else if (key.equals("closeApp")) {
                            this.c.toast(Text.t("closeRequested"), "INFO");
                          }

                          if (!this.paused) {
                            this.c.app.monitor.refresh();
                          }
                        }));
      }
    }
  }
}
