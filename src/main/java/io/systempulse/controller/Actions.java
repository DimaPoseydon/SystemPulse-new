package io.systempulse.controller;

import io.systempulse.dto.Snapshot;
import io.systempulse.report.Export;
import io.systempulse.repository.Repository;
import io.systempulse.safety.Guard;
import io.systempulse.security.Windows;
import io.systempulse.stress.StressEngine;
import io.systempulse.stress.TestPlan;
import io.systempulse.stress.TestResult;
import io.systempulse.util.Text;
import io.systempulse.view.Ui;
import java.io.File;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.sql.SQLException;
import java.sql.SQLTransactionRollbackException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar.ButtonData;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.DialogPane;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.control.TextFormatter;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javafx.stage.FileChooser.ExtensionFilter;
import javafx.util.StringConverter;

final class Actions {
  private static final Pattern DRIVE = Pattern.compile("disk\\.mount\\.[A-Z]");
  private final MainController c;
  private final Map<String, TextField> numbers = new LinkedHashMap<>();
  private final Map<String, CheckBox> flags = new LinkedHashMap<>();
  private final Map<String, int[]> ranges = new LinkedHashMap<>();
  private final int processors = Math.min(64, Runtime.getRuntime().availableProcessors());

  Actions(MainController c) {
    this.c = c;
  }

  Consumer<Snapshot> open(String key) {
    return switch (key) {
      case "stress" -> this.stress();
      case "reports" -> this.reports();
      case "settings" -> this.settings();
      default -> this.about();
    };
  }

  private ComboBox<String> choose(List<String> items, String value) {
    final ComboBox<String> box = new ComboBox<>();
    box.getItems().addAll(items);
    box.setPrefWidth(190.0);
    box.setConverter(
        new StringConverter<String>() {
          public String toString(String k) {
            return k == null
                ? ""
                : (k.equals("ru") ? "Русский" : (k.equals("en") ? "English" : Text.t(k)));
          }

          public String fromString(String s) {
            return box.getValue();
          }
        });
    box.setValue(items.contains(value) ? value : (items.isEmpty() ? null : items.getFirst()));
    return box;
  }

  private HBox field(String key, Node node) {
    return Ui.row(12.0, Ui.grow(Ui.label(Text.t(key), "")), node);
  }

  private Node numeric(String key, int value, int min, int max) {
    TextField node = new TextField(value + "");
    node.setPrefWidth(78.0);
    node.setMinWidth(66.0);
    this.numbers.put(key, node);
    this.ranges.put(key, new int[] {min, max});
    node.setTextFormatter(
        new TextFormatter<>(
            change -> change.getControlNewText().matches("[0-9]{0,6}") ? change : null));
    Label range = Ui.label(min + "–" + max, "tiny muted");
    return Ui.row(8.0, Ui.grow(Ui.label(Text.t(key), "")), range, node);
  }

  private int number(String key) {
    String raw = this.numbers.get(key).getText();
    int value = raw.isBlank() ? -1 : Integer.parseInt(raw);
    int[] range = this.ranges.get(key);
    if (value >= range[0] && value <= range[1]) {
      return value;
    }

    this.numbers.get(key).requestFocus();
    throw new IllegalArgumentException(key);
  }

  private CheckBox flag(String key, String title, boolean def) {
    CheckBox box = new CheckBox(Text.t(title));
    box.setSelected(this.c.cfg.flag(key, def));
    this.flags.put(key, box);
    return box;
  }

  private Node configNum(String key, int def, int min, int max) {
    return this.numeric(key, this.c.cfg.number(key, def, min, max), min, max);
  }

  private String limitsText() {
    return "CPU  "
        + this.c.cfg.limit("cpu")
        + " °C     GPU  "
        + this.c.cfg.limit("gpu")
        + " °C     "
        + Text.t("drive")
        + "  "
        + this.c.cfg.limit("disk")
        + " °C";
  }

  private VBox temperaturePanel() {
    Label summary = Ui.label(this.limitsText(), "small h3");
    summary.setWrapText(true);
    Button edit =
        Ui.button(
            Text.t("editTemps"), "thermometer", "closeApp", () -> this.editTemperatures(summary));
    edit.setId("editTemperatures");
    edit.setMaxWidth(Double.MAX_VALUE);
    return new VBox(10.0, summary, edit, Ui.note("limitHelp"));
  }

  private void editTemperatures(Label summary) {
    if (this.c.app.busy()) {
      this.c.toast(Text.t("tempBusy"), "WARN");
    } else {
      Dialog<ButtonType> dialog = new Dialog<>();
      dialog.initOwner(this.c.stage);
      dialog.setTitle(Text.t("editTemps"));
      DialogPane pane = dialog.getDialogPane();
      pane.getStylesheets().setAll(this.c.root.getStylesheets());
      pane.setPrefWidth(530.0);
      Label title = Ui.label(Text.t("tempDanger"), "h2 bad");
      title.setWrapText(true);
      Label warning = Ui.note("tempWarning");
      Actions fields = new Actions(this.c);
      CheckBox ack = new CheckBox(Text.t("tempAccept"));
      ack.setId("tempAccept");
      ack.setWrapText(true);
      VBox form =
          Ui.panel(
              title,
              warning,
              Ui.rule(),
              fields.numeric("cpuLimit", this.c.cfg.limit("cpu"), 40, 90),
              fields.numeric("gpuLimit", this.c.cfg.limit("gpu"), 40, 85),
              fields.numeric("diskLimit", this.c.cfg.limit("disk"), 35, 65),
              Ui.rule(),
              Ui.note("tempEffect"),
              ack);
      fields.numbers.forEach((key, field) -> field.setId("edit-" + key));
      pane.setContent(form);
      ButtonType cancel = new ButtonType(Text.t("cancel"), ButtonData.CANCEL_CLOSE);
      ButtonType save = new ButtonType(Text.t("saveLimits"), ButtonData.OK_DONE);
      pane.getButtonTypes().setAll(cancel, save);
      Button submit = (Button) pane.lookupButton(save);
      submit.setId("saveLimits");
      submit.getStyleClass().add("danger");
      submit.setDefaultButton(false);
      ((Button) pane.lookupButton(cancel)).setDefaultButton(true);
      Runnable validate =
          () -> {
            boolean valid = true;
            boolean changed = false;

            for (String key : fields.numbers.keySet()) {
              TextField f = fields.numbers.get(key);
              int[] range = fields.ranges.get(key);
              int v = f.getText().isEmpty() ? -1 : Integer.parseInt(f.getText());
              boolean ok = v >= range[0] && v <= range[1];
              f.setStyle(ok ? "" : "-fx-border-color:-bad;");
              valid &= ok;
              changed |= v != this.c.cfg.limit(key.substring(0, key.length() - 5));
            }

            submit.setDisable(!valid || !changed || !ack.isSelected());
          };
      fields
          .numbers
          .values()
          .forEach(
              f ->
                  f.textProperty()
                      .addListener(
                          (o, a, b) -> {
                            ack.setSelected(false);
                            validate.run();
                          }));
      ack.selectedProperty().addListener((o, a, b) -> validate.run());
      validate.run();
      if (dialog.showAndWait().orElse(cancel) == save
          && !submit.isDisabled()
          && !this.c.app.busy()) {
        Map<String, String> before = this.c.cfg.copy();

        for (String group : List.of("cpu", "gpu", "disk")) {
          this.c.cfg.put("limit." + group, fields.number(group + "Limit"));
        }

        Map<String, String> after = this.c.cfg.copy();
        summary.setText(this.limitsText());
        List<Node> controls = List.copyOf(this.c.content.getChildren());
        controls.forEach(n -> n.setDisable(true));
        this.c
            .app
            .save()
            .whenComplete(
                (ok, error) ->
                    Platform.runLater(
                        () -> {
                          controls.forEach(n -> n.setDisable(false));
                          if (error != null) {
                            this.c.cfg.rollback(before, after);
                            summary.setText(this.limitsText());
                            this.c.toast(Text.t("settingsFailed"), "ERROR");
                          } else {
                            this.c.toast(Text.t("limitsSaved"), "INFO");
                          }
                        }));
      }
    }
  }

  private Consumer<Snapshot> settings() {
    ComboBox<String> language = this.choose(List.of("ru", "en"), this.c.cfg.get("language", "ru"));
    language.setId("language");
    CheckBox tray = this.flag("minimizeTray", "tray", false);
    tray.setDisable(!this.c.trayAvailable());
    CheckBox startup = new CheckBox(Text.t("autorun"));
    startup.setSelected(Windows.auto());
    startup.setDisable(!Windows.packaged());
    if (!startup.isSelected() && Windows.startupPresent()) {
      startup.setText(Text.t("autorun") + " · " + Text.t("staleStartup"));
    }

    VBox general =
        Ui.panel(
            Ui.label(Text.t("general"), "h2"),
            this.field("language", language),
            Ui.rule(),
            tray,
            startup,
            this.flag("pin", "pin", false),
            Ui.note("restrictedOptions"));
    VBox logging =
        Ui.panel(
            Ui.label(Text.t("watch"), "h2"),
            this.numeric("pollMs", this.c.cfg.pollMillis(), 500, 60000),
            this.configNum("record", 10, 1, 300),
            this.configNum("days", 7, 1, 365),
            Ui.note("settingsInfo"));
    VBox alerts =
        Ui.panel(
            Ui.label(Text.t("thresholds"), "h2"),
            this.configNum("highCpu", 95, 10, 100),
            this.configNum("highRam", 90, 10, 100),
            this.configNum("lowDisk", 10, 1, 50),
            Ui.rule(),
            this.temperaturePanel());
    VBox options =
        Ui.panel(
            Ui.label(Text.t("notifications"), "h2"),
            this.flag("notify", "notify", true),
            Ui.rule());

    for (String key :
        List.of("heat", "cpu", "ram", "space", "smart", "missing", "stress", "error")) {
      options.getChildren().add(this.flag("notify." + key, key, true));
    }

    startup.setId("autoStart");
    this.numbers.forEach((key, field) -> field.setId("setting-" + key));
    this.flags.forEach((key, box) -> box.setId("setting-" + key.replace('.', '-')));
    language
        .valueProperty()
        .addListener(
            (observable, previous, newValue) -> {
              String selected = language.getValue();
              if (selected != null && !selected.equals(this.c.cfg.get("language", "ru"))) {
                double scroll = this.c.scroll.getVvalue();
                this.c.cfg.put("language", selected);
                this.c.persist();
                this.c.reload();
                this.numbers
                    .values()
                    .forEach(
                        field ->
                            ((TextField) this.c.content.lookup("#" + field.getId()))
                                .setText(field.getText()));
                this.flags
                    .values()
                    .forEach(
                        box ->
                            ((CheckBox) this.c.content.lookup("#" + box.getId()))
                                .setSelected(box.isSelected()));
                ((CheckBox) this.c.content.lookup("#autoStart")).setSelected(startup.isSelected());
                this.c.scroll.setVvalue(scroll);
              }
            });
    Map<String, String> defaults = new HashMap<>();
    this.numbers.forEach((key, node) -> defaults.put(key, node.getText()));
    this.flags.forEach((key, node) -> defaults.put(key, node.isSelected() + ""));
    Button apply =
        Ui.button(
            Text.t("save"),
            null,
            "primary",
            () -> {
              try {
                Map<String, String> previous = this.c.cfg.copy();
                HashMap<String, String> updates = new HashMap<>();

                for (String k : this.numbers.keySet()) {
                  String value = this.number(k) + "";
                  if (!value.equals(defaults.get(k))) {
                    updates.put(
                        k.endsWith("Limit") ? "limit." + k.substring(0, k.length() - 5) : k, value);
                  }
                }

                this.flags.forEach(
                    (kx, v) -> {
                      String valuex = v.isSelected() + "";
                      if (!valuex.equals(defaults.get(kx))) {
                        updates.put(kx, valuex);
                      }
                    });
                updates.forEach(this.c.cfg::put);
                this.saveSettings(language, previous, startup.isSelected(), false);
              } catch (IllegalArgumentException caught) {
                this.c.toast(
                    Text.t("invalid")
                        + (this.numbers.containsKey(caught.getMessage())
                            ? " · " + Text.t(caught.getMessage())
                            : ""),
                    "ERROR");
              } catch (RuntimeException ignored) {
                this.c.toast(Text.t("denied"), "ERROR");
              }
            });
    Button reset =
        Ui.button(
            Text.t("reset"),
            null,
            "",
            () -> {
              if (this.c.app.busy()) {
                this.c.toast(Text.t("tempBusy"), "WARN");
              } else {
                if (this.c.confirm("resetAsk")) {
                  if ((this.c.cfg.limit("cpu") < 85
                          || this.c.cfg.limit("gpu") < 80
                          || this.c.cfg.limit("disk") < 55)
                      && !this.c.confirmText(
                          Text.t("tempWarning") + "\n\n" + Text.t("limitReset"))) {
                    return;
                  }

                  Map<String, String> previous = this.c.cfg.copy();
                  this.c.cfg.reset();
                  this.saveSettings(language, previous, false, true);
                }
              }
            });
    this.c
        .content
        .getChildren()
        .addAll(
            this.c.themePanel(),
            Ui.row(
                16.0,
                Ui.equal(new VBox(16.0, general, logging)),
                Ui.equal(new VBox(16.0, alerts, options))),
            Ui.row(10.0, reset, Ui.gap(), apply));
    return null;
  }

  private void saveSettings(
      ComboBox<String> owner, Map<String, String> previous, boolean startup, boolean reset) {
    Map<String, String> submitted = this.c.cfg.copy();
    List<Node> panels = List.copyOf(this.c.content.getChildren());
    panels.forEach(panel -> panel.setDisable(true));
    this.c
        .app
        .save()
        .whenComplete(
            (ok, error) ->
                Platform.runLater(
                    () -> {
                      panels.forEach(panel -> panel.setDisable(false));
                      if (error != null) {
                        this.c.cfg.rollback(previous, submitted);
                        this.c.toast(
                            Text.t(
                                cause(error) instanceof SQLTransactionRollbackException
                                    ? "settingsConflict"
                                    : "settingsFailed"),
                            "ERROR");
                      } else {
                        boolean denied = false;

                        try {
                          if (startup != Windows.auto() || reset && Windows.startupPresent()) {
                            Windows.startup(startup);
                          }
                        } catch (RuntimeException ignored) {
                          denied = true;
                        }

                        this.c.stage.setAlwaysOnTop(this.c.cfg.flag("pin", false));
                        this.c.app.monitor.refresh();
                        if (this.c.content.lookup("#language") == owner || reset) {
                          this.c.reload();
                        }

                        this.c.toast(
                            Text.t(denied ? "autorunFailed" : "settingsSaved"),
                            denied ? "ERROR" : "INFO");
                      }
                    }));
  }

  private Consumer<Snapshot> about() {
    VBox top =
        Ui.panel(
            Ui.row(14.0, Ui.icon("sensors", 34), Ui.label("SystemPulse", "title")),
            Ui.note("aboutText"),
            Ui.note("local"),
            Ui.rule(),
            this.field("privileges", Ui.label(Text.t(Windows.admin() ? "admin" : "limited"), "h3")),
            this.field("Java", Ui.label(Runtime.version().toString(), "h3")),
            this.field("folder", Ui.label(this.c.app.home.toString(), "small")),
            Ui.note("tempSource"));
    if (Windows.HOST && !Windows.admin()) {
      top.getChildren().add(Ui.note("adminHint"));
    }

    if (Windows.HOST) {
      top.getChildren()
          .add(
              Ui.button(
                  Text.t("extended"),
                  "system",
                  "",
                  () -> {
                    if (this.c.confirm("confirmDiag")) {
                      CompletableFuture.supplyAsync(Windows::diagnostics, this.c.app.io)
                          .thenAccept(
                              ok ->
                                  Platform.runLater(
                                      () ->
                                          this.c.toast(
                                              Text.t(ok ? "done" : "denied"),
                                              ok ? "INFO" : "ERROR")));
                    }
                  }));
    }

    VBox facts = new VBox(10.0);
    this.c.content.getChildren().addAll(top, Ui.panel(Ui.label(Text.t("info"), "h2"), facts));
    return s -> {
      facts.getChildren().clear();
      DeviceSummary.facts(s, "system").stream()
          .forEach(
              f -> facts.getChildren().add(this.field(f.label(), Ui.label(f.display(), "h3"))));
    };
  }

  private FileChooser chooser(String suffix, String name) {
    FileChooser chooser = new FileChooser();
    chooser.setTitle(Text.t("save"));
    chooser
        .getExtensionFilters()
        .add(new ExtensionFilter(suffix.toUpperCase(Locale.ROOT), "*." + suffix));
    chooser.setInitialFileName(
        "SystemPulse-"
            + name
            + "-"
            + Text.time(System.currentTimeMillis(), "yyyyMMdd-HHmmss")
            + "."
            + suffix);
    return chooser;
  }

  private static Throwable cause(Throwable e) {
    while (e instanceof CompletionException && e.getCause() != null) {
      e = e.getCause();
    }

    return e;
  }

  static String fileFailure(Export.Format format, Path path, Throwable failure) {
    Throwable error = cause(failure);

    String why =
        switch (error) {
          case FileAlreadyExistsException exists -> Text.t("fileExists");
          case AccessDeniedException denied -> Text.t("denied");
          case NoSuchFileException missing -> Text.t("folderMissing");
          case SQLException sql -> Text.t("databaseFailure");
          default -> Objects.toString(error.getMessage(), error.getClass().getSimpleName());
        };
    return Text.t(format == null ? "backupFailed" : "exportFailed")
        + " · "
        + path.getFileName()
        + " · "
        + why
        + " · "
        + Text.t("retryFile");
  }

  private void save(Export.Format format, Export.Detail level, Repository.TestEntry test) {
    File file =
        this.chooser(
                format == null ? "db" : format.name().toLowerCase(Locale.ROOT),
                format == null
                    ? "backup"
                    : (test == null ? "system-" : "stress-")
                        + level.name().toLowerCase(Locale.ROOT))
            .showSaveDialog(this.c.stage);
    if (file != null) {
      Path path = file.toPath();
      Snapshot s = this.c.app.monitor.latest();
      if (Files.exists(path)) {
        this.c.toast(Text.t("fileExists"), "ERROR");
      } else {
        CompletableFuture<Void> task;
        if (format == null) {
          task = this.c.app.db.backup(path);
        } else {
          CompletableFuture<TestResult> input =
              test == null
                  ? CompletableFuture.completedFuture(null)
                  : this.c.app.db.result(test.id());
          task =
              input.thenAcceptAsync(
                  r -> {
                    try {
                      (r == null ? Export.system(s, level) : Export.test(r, level))
                          .write(path, format);
                    } catch (Exception caught) {
                      throw new CompletionException(caught);
                    }
                  },
                  this.c.app.io);
        }

        task.whenComplete(
            (v, e) ->
                Platform.runLater(
                    () -> {
                      if (e == null) {
                        this.c.toast(Text.t("okExport") + " · " + file.getName(), "INFO");
                      } else {
                        this.c.app.error(e);
                        this.c.toast(fileFailure(format, path, e), "ERROR");
                      }
                    }));
      }
    }
  }

  private Consumer<Snapshot> reports() {
    ComboBox<Export.Detail> level = new ComboBox<>();
    level.setId("reportDetail");
    level.setAccessibleText(Text.t("reportDetail"));
    level.getItems().setAll(Export.Detail.values());
    level.setValue(Export.Detail.BRIEF);
    level.setConverter(
        new StringConverter<>() {
          public String toString(Export.Detail value) {
            return value == null
                ? ""
                : Text.t(value == Export.Detail.FULL ? "reportFull" : "reportShort");
          }

          public Export.Detail fromString(String value) {
            return level.getValue();
          }
        });
    Label hint = Ui.note("reportShortHint");
    hint.setId("reportHint");
    hint.getStyleClass().add("small");
    level
        .valueProperty()
        .addListener(
            (o, previous, current) ->
                hint.setText(
                    Text.t(current == Export.Detail.FULL ? "reportFullHint" : "reportShortHint")));
    ComboBox<Export.Format> format = new ComboBox<>();
    format.setId("reportFormat");
    format.setAccessibleText(Text.t("reportFormat"));
    format.getItems().setAll(Export.Format.values());
    format.setValue(Export.Format.PDF);
    Button system =
        Ui.button(
            Text.t("exportSystem"),
            "system",
            "",
            () -> this.save(format.getValue(), level.getValue(), null));
    Button backup = Ui.button(Text.t("backup"), "disk", "", () -> this.save(null, null, null));
    TableView<Repository.TestEntry> view = Ui.table();
    view.setPrefHeight(225.0);
    view.setPlaceholder(Ui.note("noTests"));
    Ui.col(view, "startTime", 185.0, Repository.TestEntry::time, (item, time) -> Text.date(time));
    Ui.col(view, "kind", 165.0, item -> Text.t(item.kind()));
    Ui.col(view, "reason", 365.0, item -> RunSummary.reason(item.reason()));
    Button export =
        Ui.button(
            Text.t("saveTest"),
            "export",
            "primary",
            () ->
                this.save(
                    format.getValue(),
                    level.getValue(),
                    view.getSelectionModel().getSelectedItem()));
    export.setId("exportTest");
    system.setId("exportSystem");
    export.disableProperty().bind(view.getSelectionModel().selectedItemProperty().isNull());
    VBox detail = new VBox(8.0);
    TestResult[] latest = new TestResult[] {this.c.app.stress.completed()};
    view.getSelectionModel()
        .selectedItemProperty()
        .addListener(
            (o, a, b) -> {
              detail.getChildren().clear();
              if (b != null) {
                this.c
                    .app
                    .db
                    .result(b.id())
                    .thenAccept(
                        r ->
                            Platform.runLater(
                                () -> {
                                  if (view.getSelectionModel().getSelectedItem() == b) {
                                    detail.getChildren().setAll(RunSummary.card(r, null));
                                  }
                                }));
              }
            });
    Runnable reload =
        () ->
            this.c
                .app
                .db
                .tests()
                .thenAccept(
                    entries ->
                        Platform.runLater(
                            () -> {
                              view.getItems()
                                  .setAll((Collection<? extends Repository.TestEntry>) entries);
                              view.sort();
                              view.getSelectionModel().selectFirst();
                            }));
    reload.run();
    this.c
        .content
        .getChildren()
        .addAll(
            new VBox(8, Ui.row(10, level, format, Ui.gap(), system, export), hint),
            detail,
            Ui.panel(
                Ui.row(
                    12.0,
                    Ui.label(Text.t("briefHistory"), "h2"),
                    Ui.gap(),
                    Ui.tool("history", "refresh", reload)),
                view),
            Ui.row(12, Ui.gap(), backup));
    return s -> {
      system.setDisable(s.time() == 0L);
      TestResult last = this.c.app.stress.completed();
      if (last != latest[0]) {
        latest[0] = last;
        reload.run();
      }
    };
  }

  private Consumer<Snapshot> stress() {
    ComboBox<String> kind =
        this.choose(Arrays.stream(TestPlan.Kind.values()).map(Enum::name).toList(), "CPU");
    kind.setId("testKind");
    ComboBox<String> profile =
        this.choose(List.of("easy", "standard", "intense", "custom"), "standard");
    TestCharts charts = new TestCharts(this.c);
    int usual = Math.max(1, (this.processors * 3 + 3) / 4);
    ComboBox<String> drive = this.choose(List.of(), "");
    drive.setId("testDrive");
    drive.setPromptText(Text.t("notSelected"));
    HBox driveRow = this.field("chooseDisk", drive);
    String[] selectedVolume = new String[] {null};
    drive
        .valueProperty()
        .addListener(
            (o, old, letter) ->
                selectedVolume[0] =
                    letter == null
                        ? null
                        : this.c.app.monitor.latest().identities().get("disk.mount." + letter));
    VBox left =
        Ui.panel(
            Ui.label(Text.t("load"), "h2"),
            this.field("kind", kind),
            this.field("profile", profile),
            this.numeric("seconds", 60, 5, 3600),
            this.numeric("intensity", 85, 5, 100),
            this.numeric("threads", usual, 1, this.processors),
            this.numeric("memoryMiB", 512, 16, 4096),
            driveRow,
            Ui.note("profileInfo"));
    VBox right =
        Ui.panel(
            Ui.label(Text.t("limit"), "h2"),
            this.numeric("cpuLimit", this.c.cfg.limit("cpu"), 40, this.c.cfg.limit("cpu")),
            this.numeric("gpuLimit", this.c.cfg.limit("gpu"), 40, this.c.cfg.limit("gpu")),
            this.numeric("diskLimit", this.c.cfg.limit("disk"), 35, this.c.cfg.limit("disk")),
            this.numeric("logSeconds", 1, 1, 60),
            this.numeric("minFreeMiB", 768, 512, 65536),
            this.numeric("minDiskMiB", 2048, 2048, 131072),
            Ui.note("testLimits"),
            Ui.note("statusError"));
    this.numbers.forEach((key, node) -> node.setId("test-" + key));
    boolean[] editing = new boolean[] {false};
    String[] profileThreads = new String[] {Integer.toString(usual)};
    Runnable controls =
        () -> {
          String k = kind.getValue();
          boolean special = k.equals("DISK") || k.equals("GPU");
          TextField threads = this.numbers.get("threads");
          if (special != threads.isDisable()) {
            if (special) {
              profileThreads[0] = threads.getText();
            }

            threads.setDisable(special);
            threads.setText(special ? "1" : profileThreads[0]);
          }

          this.numbers
              .get("memoryMiB")
              .setDisable(!List.of("RAM", "COMBINED", "STABILITY").contains(k));
          driveRow.setManaged(k.equals("DISK"));
          driveRow.setVisible(k.equals("DISK"));
          this.numbers.get("gpuLimit").setDisable(!k.equals("GPU"));
          this.numbers.get("diskLimit").setDisable(!k.equals("DISK"));
          this.numbers.get("minDiskMiB").setDisable(!k.equals("DISK"));
        };
    kind.setOnAction(
        e -> {
          editing[0] = true;
          controls.run();
          editing[0] = false;
        });
    controls.run();
    profile.setOnAction(
        e -> {
          if (!editing[0] && !profile.getValue().equals("custom")) {
            String selectedProfile = profile.getValue();

            int[] values =
                switch (selectedProfile) {
                  case "standard" -> new int[] {60, 85, usual, 512};
                  case "intense" ->
                      new int[] {180, 100, this.processors, Math.min(2048, this.processors * 1024)};
                  default -> new int[] {30, 50, Math.max(1, this.processors / 2), 128};
                };
            editing[0] = true;
            profileThreads[0] = Integer.toString(values[2]);
            if (this.numbers.get("threads").isDisable()) {
              values[2] = 1;
            }

            int i = 0;

            for (String key : List.of("seconds", "intensity", "threads", "memoryMiB")) {
              this.numbers.get(key).setText(values[i++] + "");
            }

            editing[0] = false;
          }
        });
    this.numbers
        .values()
        .forEach(
            field ->
                field
                    .textProperty()
                    .addListener(
                        (o, a, b) -> {
                          if (!editing[0]) {
                            profile.setValue("custom");
                          }
                        }));
    TestPlan current = this.c.app.requestedPlan();
    if (current != null) {
      kind.setValue(current.kind().name());
      controls.run();
      profile.setValue("custom");
      int[] fields =
          new int[] {
            current.seconds(),
            current.intensity(),
            current.threads(),
            current.memoryMiB(),
            current.cpuLimit(),
            current.gpuLimit(),
            current.diskLimit(),
            current.logSeconds(),
            current.minFreeMiB(),
            current.minDiskMiB()
          };
      int index = 0;

      for (TextField field : this.numbers.values()) {
        field.setText(Integer.toString(fields[index++]));
      }

      if (!current.memory()) {
        this.numbers.get("memoryMiB").setText("512");
      }

      if (current.disk()) {
        drive.setValue(current.drive());
      }
    }

    Label status = Ui.label("", "h3");
    status.setWrapText(true);
    ProgressBar progress = new ProgressBar(0.0);
    progress.setMaxWidth(Double.MAX_VALUE);
    Button start =
        Ui.button(
            Text.t("start"),
            "stress",
            "primary",
            () -> {
              if (!this.c.app.busy()) {
                try {
                  TestPlan.Kind type = TestPlan.Kind.valueOf(kind.getValue());
                  TestPlan plan =
                      new TestPlan(
                          type,
                          this.number("seconds"),
                          this.number("intensity"),
                          this.numbers.get("threads").isDisabled() ? 1 : this.number("threads"),
                          this.numbers.get("memoryMiB").isDisabled()
                              ? 16
                              : this.number("memoryMiB"),
                          this.number("cpuLimit"),
                          type == TestPlan.Kind.GPU
                              ? this.number("gpuLimit")
                              : this.c.cfg.limit("gpu"),
                          type == TestPlan.Kind.DISK
                              ? this.number("diskLimit")
                              : this.c.cfg.limit("disk"),
                          this.number("logSeconds"),
                          this.number("minFreeMiB"),
                          type == TestPlan.Kind.DISK ? this.number("minDiskMiB") : 2048,
                          type == TestPlan.Kind.DISK ? drive.getValue() : null);
                  if (plan.memory() && plan.memoryMiB() > 1024 * plan.threads()) {
                    throw new IllegalArgumentException("memoryMiB");
                  }

                  plan.validate();
                  if (plan.cpuLimit() > this.c.cfg.limit("cpu")
                      || plan.gpuLimit() > this.c.cfg.limit("gpu")
                      || plan.diskLimit() > this.c.cfg.limit("disk")) {
                    throw new IllegalArgumentException("limit");
                  }

                  Snapshot chosen = this.c.app.monitor.latest();
                  if (plan.disk()
                      && !Objects.equals(
                          selectedVolume[0],
                          chosen.identities().get("disk.mount." + plan.drive()))) {
                    drive.setValue(null);
                    this.c.toast(Text.t("volumeChanged"), "ERROR");
                    return;
                  }

                  Set<String> missing = Guard.missing(plan, chosen);
                  String warning = Text.t("testWarning");
                  if (plan.disk()) {
                    warning =
                        warning
                            + "\n\n"
                            + Text.t("chooseDisk")
                            + "  "
                            + (plan.drive().equals("TEMP")
                                ? "TEMP · " + System.getProperty("java.io.tmpdir")
                                : plan.drive() + ":\\");
                  }

                  if (plan.disk() && missing.contains("disk.mount." + plan.drive())) {
                    warning = warning + "\n" + Text.t("unboundDisk");
                  }

                  if (plan.gpu() && missing.contains("gpu.temp")) {
                    warning = warning + "\n" + Text.t("gpuHint");
                  }

                  if (!missing.isEmpty()) {
                    warning = warning + "\n\n" + missingText(missing) + "\n" + Text.t("noShutdown");
                  }

                  if (!this.c.confirmText(warning)) {
                    return;
                  }

                  left.setDisable(true);
                  right.setDisable(true);
                  this.c
                      .app
                      .begin(plan, chosen, missing)
                      .whenComplete(
                          (ok, error) ->
                              Platform.runLater(
                                  () -> {
                                    if (error != null) {
                                      this.c.toast(
                                          Text.t("blocked")
                                              + " · "
                                              + Text.t(
                                                  Objects.toString(
                                                      (error.getCause() == null
                                                              ? error
                                                              : error.getCause())
                                                          .getMessage(),
                                                      "blocked")),
                                          "ERROR");
                                    }
                                  }));
                } catch (IllegalArgumentException caught) {
                  this.c.toast(
                      Text.t("invalid")
                          + (this.numbers.containsKey(caught.getMessage())
                              ? " · " + Text.t(caught.getMessage())
                              : ""),
                      "ERROR");
                }
              }
            });
    Button stop = Ui.button("STOP", null, "danger", this.c.app::stop);
    Label safety = Ui.note("tempSource");
    safety.getStyleClass().add("small");
    CpuTemperature temperature = new CpuTemperature(false);
    VBox summary =
        Ui.style(
            Ui.panel(Ui.row(14.0, Ui.grow(status), temperature, start, stop), progress, safety),
            "runPanel");
    VBox resultBox = new VBox();
    resultBox.setVisible(false);
    resultBox.managedProperty().bind(resultBox.visibleProperty());
    TestResult[] displayed = new TestResult[] {null};
    this.c
        .content
        .getChildren()
        .addAll(summary, resultBox, charts.view(), Ui.row(16.0, Ui.equal(left), Ui.equal(right)));
    return s -> {
      StressEngine engine = this.c.app.stress;
      StressEngine.Trace trace = engine.trace();
      boolean active = trace != null && trace.reason() == null;
      TestPlan p = active ? trace.plan() : this.c.app.requestedPlan();
      boolean pending = !active && p != null;
      TestResult last = engine.completed();
      if (last != null && displayed[0] != last && !active) {
        resultBox.getChildren().setAll(RunSummary.card(last, () -> this.c.go("reports")));
        displayed[0] = last;
        this.c.scroll.setVvalue(0.0);
      }

      resultBox.setVisible(!active && !pending && last != null);
      int threshold = this.c.cfg.limit("cpu");
      String configured = this.numbers.get("cpuLimit").getText();
      if (configured.matches("[0-9]{2}")) {
        int n = Integer.parseInt(configured);
        if (n >= 40 && n <= this.c.cfg.limit("cpu")) {
          threshold = n;
        }
      }

      temperature.update(s, active ? p.cpuLimit() : threshold);
      boolean locked = active || pending;
      left.setDisable(locked);
      right.setDisable(locked);
      stop.setDisable(!locked);
      stop.setVisible(locked);
      stop.setManaged(locked);
      start.setVisible(!locked);
      start.setManaged(!locked);
      String selected = locked ? p.kind().name() : kind.getValue();
      ArrayList<String> letters = new ArrayList<>();
      if (Windows.HOST) {
        letters.add("TEMP");
      }

      s.readings().keySet().stream()
          .filter(
              k -> k.startsWith("disk.mount.") && DRIVE.matcher(k).matches() && s.value(k) != null)
          .map(k -> k.substring(k.length() - 1))
          .sorted()
          .forEach(letters::add);
      if (!locked
          && selectedVolume[0] != null
          && !selectedVolume[0].equals(s.identities().get("disk.mount." + drive.getValue()))) {
        drive.setValue(null);
      }

      if (!locked && !drive.getItems().equals(letters)) {
        String before = drive.getValue();
        drive.getItems().setAll(letters);
        drive.setValue(letters.contains(before) ? before : null);
      }

      LinkedHashSet<String> absent = new LinkedHashSet<>();
      if (!Guard.measured(s, "cpu.temp")) {
        absent.add("cpu.temp");
      }

      if (selected.equals("GPU") && !Guard.measured(s, "gpu.temp")) {
        absent.add("gpu.temp");
      }

      String diskKey = "disk.mount." + (locked ? p.drive() : drive.getValue());
      if (selected.equals("DISK") && !Guard.measured(s, diskKey)) {
        absent.add(diskKey);
      }

      String why = "";
      if (s.time() == 0L) {
        why = "wait";
      } else if (!Guard.fresh(s, System.currentTimeMillis())) {
        why = "refreshing";
      } else if (s.value("ram.free") == null) {
        why = "ramMissing";
      } else if (selected.equals("DISK") && !locked && drive.getValue() == null) {
        why = "selectDrive";
      } else if (selected.equals("DISK") && !locked && !s.identities().containsKey(diskKey)) {
        why = "volumeChanged";
      }

      start.setDisable(locked || !why.isEmpty());
      status.setText(
          active
              ? Text.t("running")
                  + " · "
                  + Text.t(selected)
                  + " · "
                  + Text.duration(trace.elapsed())
                  + " / "
                  + Text.duration(p.seconds())
                  + " · "
                  + p.intensity()
                  + "%"
              : (pending
                  ? Text.t("wait")
                  : (!why.isEmpty()
                      ? (!why.equals("wait") && !why.equals("refreshing")
                          ? Text.t("blocked")
                          : Text.t("wait"))
                      : Text.t("ready"))));
      String message =
          !why.isEmpty()
              ? Text.t(why)
              : (!absent.isEmpty()
                  ? missingText(absent) + " " + Text.t("noShutdown")
                  : Text.t("testInfo"));
      if (selected.equals("DISK")) {
        message = message + " " + Text.t("diskHint");
      }

      if (selected.equals("GPU")) {
        message = message + " " + Text.t("gpuHint");
      }

      safety.setText(message);
      safety
          .getStyleClass()
          .setAll("label", "small", why.isEmpty() && absent.isEmpty() ? "muted" : "warn");
      progress.setVisible(active);
      progress.setManaged(active);
      progress.setProgress(
          !active ? 0.0 : Math.min(1.0, (double) trace.elapsed() / trace.plan().seconds()));
      charts.update(s, pending ? null : trace, selected, drive.getValue());
    };
  }

  private static String missingText(Set<String> sensors) {
    return Text.t("unmonitored")
        + " "
        + sensors.stream()
            .map(
                k ->
                    k.startsWith("cpu.") ? "CPU" : (k.startsWith("gpu.") ? "GPU" : Text.t("drive")))
            .collect(Collectors.joining(", "))
        + ".";
  }
}
