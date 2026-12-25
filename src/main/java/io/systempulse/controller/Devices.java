package io.systempulse.controller;

import io.systempulse.dto.Snapshot;
import io.systempulse.hardware.WinKernels;
import io.systempulse.model.Fact;
import io.systempulse.security.Windows;
import io.systempulse.util.Text;
import io.systempulse.view.Ui;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar.ButtonData;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.DialogPane;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.util.StringConverter;

final class Devices {
  private static final List<String> GROUPS =
      List.of(
          "all",
          "groupCpu",
          "groupVideo",
          "disk",
          "groupNet",
          "groupMedia",
          "groupInput",
          "system",
          "other",
          "mainDevices");
  private static final List<String> ICONS =
      List.of("devices", "cpu", "gpu", "disk", "net", "sensors", "board", "system", "devices");
  private final MainController c;
  private final TextField search = new TextField();
  private final VBox body = new VBox(14.0);
  private final ListView<Devices.Entry> rows = new ListView<>();
  private final ComboBox<String> group = new ComboBox<>();
  private final Label count = Ui.label("", "small muted");
  private final Label hint = Ui.note("wait");
  private final ToggleGroup tabs = new ToggleGroup();
  private final ToggleButton summary = new ToggleButton(Text.t("overviewDevices"));
  private final ToggleButton windows = new ToggleButton(Text.t("windowsDevices"));
  private final List<Devices.Entry> all = new ArrayList<>();
  private Snapshot snapshot = Snapshot.empty();
  private boolean loading;
  private Map<String, List<Fact>> shown = Map.of();
  private final List<Label> values = new ArrayList<>();

  Devices(MainController c) {
    this.c = c;
  }

  Consumer<Snapshot> build() {
    this.summary.setToggleGroup(this.tabs);
    this.windows.setToggleGroup(this.tabs);
    this.summary.setSelected(true);
    this.windows.setVisible(Windows.HOST);
    this.windows.setManaged(Windows.HOST);
    this.search.setPromptText(Text.t("deviceSearch"));
    this.search.setPrefWidth(245.0);
    this.search.setMinWidth(105.0);
    this.search.textProperty().addListener((o, a, b) -> this.render());
    this.group.getItems().setAll(GROUPS);
    this.group.setValue("mainDevices");
    this.group.setConverter(
        new StringConverter<String>() {
          public String toString(String value) {
            return Text.t(value);
          }

          public String fromString(String value) {
            return Devices.this.group.getValue();
          }
        });
    this.group.setPrefWidth(226.0);
    this.group.setOnAction(e -> this.filter());
    this.rows.setFixedCellSize(78.0);
    this.rows.setPlaceholder(this.hint);
    this.rows.setCellFactory(
        view ->
            new ListCell<Devices.Entry>() {
              protected void updateItem(Devices.Entry item, boolean empty) {
                super.updateItem(item, empty);
                this.setText(null);
                this.setGraphic(null);
                if (!empty && item != null) {
                  String key = Devices.ICONS.get(item.group);
                  Label name = Ui.label(item.name, "h3");
                  Label subtitle =
                      Ui.label(
                          Devices.join(
                              Text.t(Devices.GROUPS.get(item.group)),
                              DeviceSummary.useful(item.maker) ? item.maker : ""),
                          "muted small");
                  name.setMinWidth(0.0);
                  subtitle.setMinWidth(0.0);
                  VBox text = Ui.grow(new VBox(5.0, name, subtitle));
                  text.setPrefWidth(0.0);
                  Label state =
                      Ui.label(
                          item.status(),
                          "pill "
                              + (item.problem == 0
                                  ? "positive"
                                  : (item.problem < 0 ? "warn" : "bad")));
                  state.setMinWidth(Double.NEGATIVE_INFINITY);
                  HBox line = Ui.row(14.0, Devices.badge(key), text, state, Ui.icon("next", 15));
                  line.prefWidthProperty().bind(view.widthProperty().subtract(52));
                  line.setMaxWidth(Double.NEGATIVE_INFINITY);
                  this.setGraphic(line);
                }
              }
            });
    this.rows.getStyleClass().add("deviceList");
    this.rows.prefHeightProperty().bind(this.c.stage.heightProperty().subtract(290));
    this.rows.setMinHeight(330.0);
    this.rows.setOnMouseClicked(
        e -> {
          if (e.getButton() == MouseButton.PRIMARY) {
            Node node = e.getPickResult().getIntersectedNode();

            while (node != null && !(node instanceof ListCell)) {
              node = node.getParent();
            }

            if (node instanceof ListCell<?> cell && cell.getItem() instanceof Devices.Entry item) {
              this.details(item);
            }
          }
        });
    this.rows.setOnKeyPressed(
        e -> {
          Devices.Entry item = this.rows.getSelectionModel().getSelectedItem();
          if (e.getCode() == KeyCode.ENTER && item != null) {
            this.details(item);
          }
        });
    this.tabs
        .selectedToggleProperty()
        .addListener(
            (o, a, b) -> {
              if (b == null) {
                this.tabs.selectToggle(a);
              } else {
                if (b == this.windows && this.all.isEmpty()) {
                  this.scan();
                }

                this.render();
              }
            });
    Button refresh =
        Ui.tool(
            "history",
            "refresh",
            () -> {
              this.snapshot = this.c.app.monitor.latest();
              if (this.windows.isSelected()) {
                this.scan();
              }

              this.render();
            });
    HBox header =
        Ui.row(
            10.0,
            this.summary,
            this.windows,
            Ui.gap(),
            this.search,
            refresh,
            Ui.tool("copy", "copy", this::copyVisible));
    this.c.content.getChildren().addAll(header, this.body);
    return s -> {
      this.snapshot = s;
      if (!this.windows.isSelected()) {
        this.render();
      }
    };
  }

  private void scan() {
    if (!this.loading) {
      this.loading = true;
      this.hint.setText(Text.t("wait"));
      CompletableFuture.<ArrayList<Devices.Entry>>supplyAsync(
              () -> {
                ArrayList<Devices.Entry> result = new ArrayList<>();
                WinKernels.Api api = WinKernels.API;
                if (api != null
                    && api.enumerateDevices(
                            (g, n, m, ty, d, l, id, p) ->
                                result.add(
                                    new Devices.Entry(
                                        g, n.toString(), m.toString(), d.toString(), p)))
                        == 1) {
                  return result;
                } else {
                  throw new IllegalStateException("SetupAPI");
                }
              },
              this.c.app.io)
          .whenComplete(
              (list, error) ->
                  Platform.runLater(
                      () -> {
                        this.loading = false;
                        this.all.clear();
                        if (error == null) {
                          this.all.addAll(
                              list.stream()
                                  .distinct()
                                  .sorted(
                                      Comparator.<Devices.Entry, Boolean>comparing(
                                              e -> e.problem <= 0)
                                          .thenComparingInt(Devices.Entry::group)
                                          .thenComparing(Devices.Entry::name))
                                  .toList());
                        }

                        this.hint.setText(Text.t(error == null ? "notFound" : "reasonMissing"));
                        this.filter();
                      }));
    }
  }

  private static String join(String... parts) {
    return String.join("  ·  ", Arrays.stream(parts).filter(s -> !s.isBlank()).distinct().toList());
  }

  private static StackPane badge(String key) {
    return Ui.style(new StackPane(Ui.icon(key, 21)), "tileIcon " + key);
  }

  private void copyVisible() {
    StringBuilder text = new StringBuilder();
    if (this.windows.isSelected()) {
      for (Devices.Entry entry : this.rows.getItems()) {
        text.append(join(entry.name, entry.maker, entry.driver, entry.status())).append("\n");
      }
    } else {
      this.shown.forEach(
          (key, facts) -> {
            text.append(Text.t(key)).append("\n");

            for (Fact f : facts) {
              text.append(Text.t(f.label())).append("  ").append(f.display()).append("\n");
            }

            text.append("\n");
          });
    }

    if (!text.isEmpty()) {
      this.c.clipboard(text.toString());
    }
  }

  private static boolean primary(Devices.Entry d) {
    if (d.problem > 0) {
      return true;
    } else if (d.group == 4 && NetworkPage.auxiliary(d.name)) {
      return false;
    } else if (d.group >= 1 && d.group <= 6) {
      String name = d.name.toLowerCase(Locale.ROOT);
      return !name.contains("wan miniport")
          && !name.contains("минипорт wan")
          && !name.contains("root enumerator");
    } else {
      return false;
    }
  }

  private void filter() {
    String q = this.search.getText().strip().toLowerCase(Locale.ROOT);
    int index = this.group.getSelectionModel().getSelectedIndex();
    List<Devices.Entry> found =
        this.all.stream()
            .filter(
                d ->
                    (index <= 0
                            || d.group == index && (index != 4 || !q.isEmpty() || primary(d))
                            || index == GROUPS.size() - 1 && (!q.isEmpty() || primary(d)))
                        && join(d.name, d.maker, d.driver, d.status(), Text.t(GROUPS.get(d.group)))
                            .toLowerCase(Locale.ROOT)
                            .contains(q))
            .toList();
    this.rows.getItems().setAll(found);
    this.count.setText(
        this.loading
            ? Text.t("wait")
            : Text.t("found") + "  " + found.size() + " / " + this.all.size());
  }

  private void details(Devices.Entry item) {
    Dialog<ButtonType> d = new Dialog<>();
    d.initOwner(this.c.stage);
    d.setTitle(Text.t("details"));
    DialogPane pane = d.getDialogPane();
    pane.getStylesheets().setAll(this.c.root.getStylesheets());
    Label title = Ui.grow(Ui.label(item.name, "h2"));
    title.setWrapText(true);
    VBox info = new VBox(12.0, Ui.row(12.0, badge(ICONS.get(item.group)), title), Ui.rule());

    for (String[] pair :
        List.of(
            new String[] {"status", item.status()},
            new String[] {"vendor", item.maker},
            new String[] {"driver", item.driver})) {
      if (DeviceSummary.useful(pair[1])) {
        info.getChildren().add(property(Text.t(pair[0]), pair[1]));
      }
    }

    ScrollPane scroll = new ScrollPane(info);
    scroll.setFitToWidth(true);
    scroll.setPrefViewportWidth(530.0);
    scroll.setMaxHeight(450.0);
    pane.setContent(scroll);
    pane.getButtonTypes().add(new ButtonType(Text.t("close"), ButtonData.CANCEL_CLOSE));
    d.showAndWait();
  }

  static HBox property(String key, String value) {
    Label k = Ui.label(key, "muted small");
    k.setWrapText(true);
    k.setMinWidth(85.0);
    k.setPrefWidth(112.0);
    Label v = Ui.grow(Ui.label(value, "h3"));
    v.setWrapText(true);
    v.setPrefWidth(80.0);
    v.setMinHeight(Double.NEGATIVE_INFINITY);
    HBox line = Ui.style(Ui.row(12.0, k, v), "propertyLine");
    line.setAlignment(Pos.TOP_LEFT);
    return line;
  }

  private void render() {
    if (this.windows.isSelected()) {
      this.shown = Map.of();
      if (this.rows.getScene() == null) {
        this.body
            .getChildren()
            .setAll(Ui.panel(Ui.row(12.0, this.group, Ui.gap(), this.count), this.rows));
      }

      this.filter();
    } else {
      Map<String, List<Fact>> next = DeviceSummary.cards(this.snapshot, this.search.getText());
      if (!next.isEmpty()
          && this.shown.keySet().equals(next.keySet())
          && next.entrySet().stream()
              .allMatch(
                  entry ->
                      entry.getValue().stream()
                          .map(Fact::label)
                          .toList()
                          .equals(
                              this.shown.get(entry.getKey()).stream().map(Fact::label).toList()))) {
        int i = 0;

        for (List<Fact> list : next.values()) {
          for (Fact fact : list) {
            this.values.get(i++).setText(fact.display());
          }
        }

        this.shown = next;
      } else {
        this.shown = next;
        this.values.clear();
        ArrayList<VBox> cards = new ArrayList<>();

        for (Map.Entry<String, List<Fact>> entry : next.entrySet()) {
          String key = entry.getKey();
          String destination = key.equals("system") ? "about" : key;
          HBox header =
              Ui.row(
                  10.0,
                  badge(key),
                  Ui.grow(Ui.label(Text.t(key), "h2")),
                  Ui.tip(
                      Ui.button("", "next", "bare", () -> this.c.go(destination)),
                      Text.t("details")));
          VBox card = Ui.style(Ui.panel(header, Ui.rule()), "deviceCard");
          card.setSpacing(6.0);

          for (Fact fact : entry.getValue()) {
            HBox line = property(Text.t(fact.label()), fact.display());
            this.values.add((Label) line.getChildren().getLast());
            card.getChildren().add(line);
          }

          cards.add(card);
        }

        this.body.getChildren().clear();

        for (int i = 0; i < cards.size(); i += 2) {
          HBox line =
              Ui.row(
                  16.0,
                  Ui.equal(cards.get(i)),
                  i + 1 < cards.size() ? Ui.equal(cards.get(i + 1)) : Ui.equal(new Region()));
          line.setAlignment(Pos.TOP_LEFT);
          this.body.getChildren().add(line);
        }

        if (cards.isEmpty()) {
          this.body
              .getChildren()
              .add(Ui.panel(Ui.note(this.snapshot.time() == 0L ? "wait" : "notFound")));
        }
      }
    }
  }

  private record Entry(int group, String name, String maker, String driver, int problem) {
    String status() {
      return this.problem < 0
          ? Text.t("na")
          : (this.problem == 0
              ? Text.t("deviceOK")
              : (this.problem == 22
                  ? Text.t("disabledDevice")
                  : Text.t("deviceCode") + " " + this.problem));
    }
  }
}
