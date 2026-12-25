package io.systempulse.controller;

import io.systempulse.dto.Snapshot;
import io.systempulse.model.Fact;
import io.systempulse.model.Reading;
import io.systempulse.repository.Repository;
import io.systempulse.security.Windows;
import io.systempulse.util.Text;
import io.systempulse.view.TimelinePane;
import io.systempulse.view.Ui;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.DoubleSummaryStatistics;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.collections.transformation.SortedList;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableRow;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.control.TitledPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.util.StringConverter;

final class DataPages {
  private final MainController c;

  DataPages(MainController c) {
    this.c = c;
  }

  Consumer<Snapshot> open(String key) {
    return switch (key) {
      case "events" -> this.events();
      case "history" -> this.history();
      default -> this.device("sensors");
    };
  }

  private <T> Consumer<List<T>> items(TableView<T> view) {
    ObservableList<T> source = FXCollections.observableArrayList();
    SortedList<T> sorted = new SortedList<>(source);
    sorted.comparatorProperty().bind(view.comparatorProperty());
    view.setItems(sorted);
    return source::setAll;
  }

  private TextField search() {
    TextField field = new TextField();
    field.setPromptText(Text.t("search") + "…");
    field.setPrefWidth(270.0);
    return field;
  }

  private Consumer<Snapshot> events() {
    TableView<Repository.Event> view = Ui.table();
    Consumer<List<Repository.Event>> data = this.items(view);
    Ui.col(view, "time", 180.0, Repository.Event::time, (event, time) -> Text.date(time));
    Ui.col(view, "level", 95.0, Repository.Event::level);
    Ui.col(view, "event", 540.0, Repository.Event::message);
    CheckBox only = new CheckBox(Text.t("notifications"));
    Runnable reload =
        () ->
            this.c
                .app
                .db
                .events(only.isSelected())
                .thenAccept(
                    list -> Platform.runLater(() -> data.accept((List<Repository.Event>) list)));
    only.setOnAction(e -> reload.run());
    reload.run();
    this.c
        .content
        .getChildren()
        .add(
            Ui.panel(
                Ui.row(12.0, only, Ui.gap(), Ui.button(Text.t("refresh"), "history", "", reload)),
                view));
    return s -> reload.run();
  }

  private ComboBox<Reading> selector(TimelinePane chart) {
    final ComboBox<Reading> box = new ComboBox<>();
    box.setMaxWidth(465.0);
    box.setPrefWidth(355.0);
    box.setPromptText(Text.t("select"));
    box.setConverter(
        new StringConverter<Reading>() {
          public String toString(Reading m) {
            return m == null ? "" : m.name() + "  ·  " + m.unit();
          }

          public Reading fromString(String value) {
            return box.getValue();
          }
        });
    box.setOnAction(e -> chart.select(box.getValue()));
    return box;
  }

  private Consumer<Snapshot> history() {
    TimelinePane chart =
        new TimelinePane(this.c.app.db, this.c.app.monitor.history, this.c.cfg, true, false);
    ComboBox<Reading> box = this.selector(chart);
    TextField filter = this.search();
    ArrayList<Reading> catalog = new ArrayList<>();
    Runnable select =
        () -> {
          String q = filter.getText().toLowerCase(Locale.ROOT);
          box.getItems()
              .setAll(
                  catalog.stream()
                      .filter(m -> (m.id() + " " + m.name()).toLowerCase(Locale.ROOT).contains(q))
                      .toList());
          box.getSelectionModel().selectFirst();
          chart.select(box.getValue());
        };
    Runnable load =
        () ->
            this.c
                .app
                .db
                .catalog()
                .thenAccept(
                    list ->
                        Platform.runLater(
                            () -> {
                              catalog.clear();
                              catalog.addAll(list);
                              select.run();
                            }));
    load.run();
    filter.textProperty().addListener((o, a, b) -> select.run());
    this.c
        .content
        .getChildren()
        .addAll(
            Ui.panel(Ui.row(10.0, filter, box, Ui.gap(), Ui.tool("history", "refresh", load))),
            chart);
    return s -> {
      if (catalog.isEmpty()) {
        load.run();
      }

      chart.tick(s);
    };
  }

  Consumer<Snapshot> device(String group) {
    boolean all = group.equals("sensors");
    TimelinePane chart =
        new TimelinePane(this.c.app.db, this.c.app.monitor.history, this.c.cfg, false, false);
    ComboBox<Reading> selector = this.selector(chart);
    TableView<DataPages.Row> view = Ui.table();
    Consumer<List<DataPages.Row>> data = this.items(view);
    view.setPrefHeight(all ? 410.0 : 320.0);
    TextField filter = this.search();
    CheckBox fav = new CheckBox(Text.t("favorite"));
    Set<String> favorites = this.c.cfg.selected("fav", "");
    TableColumn<DataPages.Row, String> star = Ui.col(view, "★", 48.0, DataPages.Row::star);
    star.setMaxWidth(53.0);
    Ui.col(view, "sensor", 218.0, r -> r.m.name());
    TableColumn<DataPages.Row, Double> current =
        Ui.col(view, "current", 114.0, r -> r.m.value(), (row, v) -> v == null ? "—" : Text.num(v));
    Ui.col(view, "unit", 72.0, r -> r.m.unit());
    TableColumn<DataPages.Row, Double> min =
        Ui.col(view, "min", 89.0, DataPages.Row::min, (row, v) -> v == null ? "—" : Text.num(v));
    TableColumn<DataPages.Row, Double> avg =
        Ui.col(view, "avg", 89.0, DataPages.Row::avg, (row, v) -> v == null ? "—" : Text.num(v));
    TableColumn<DataPages.Row, Double> max =
        Ui.col(view, "max", 89.0, DataPages.Row::max, (row, v) -> v == null ? "—" : Text.num(v));

    for (TableColumn<DataPages.Row, Double> column : List.of(current, min, avg, max)) {
      column.setComparator(Comparator.nullsLast(Double::compare));
    }

    Ui.col(view, "source", 176.0, r -> r.m.hint());
    Label hint = Ui.note("select");
    Consumer<Snapshot> updateHint =
        s -> {
          Reading picked = selector.getValue();
          Reading actual = picked == null ? null : s.readings().get(picked.id());
          hint.setText(
              actual == null
                  ? Text.t("select")
                  : actual.name() + "  ·  " + actual.display() + "  ·  " + actual.hint());
        };
    selector.setOnAction(
        e -> {
          chart.select(selector.getValue());
          updateHint.accept(this.c.app.monitor.latest());
        });
    VBox facts = new VBox(4.0);
    ArrayList<Fact> displayedFacts = new ArrayList<>();
    TitledPane info = new TitledPane(Text.t("details"), facts);
    info.setAnimated(true);
    Button copy = Ui.tool("copy", "copy", () -> this.c.copy(all ? null : group));
    CpuTemperature temp = new CpuTemperature(false);
    boolean showTemp = all || group.equals("cpu");
    HBox heading = Ui.row(10.0, selector, Ui.gap());
    if (showTemp) {
      heading.getChildren().add(temp);
    }

    heading.getChildren().add(copy);
    VBox top = Ui.panel(heading);
    if (!all) {
      top.getChildren().add(info);
    }

    VBox list =
        Ui.panel(
            Ui.row(12.0, filter, fav, Ui.gap(), Ui.label(Text.t("watch"), "muted small")),
            view,
            hint);
    Label access = Ui.note("cpuAccess");
    if (showTemp && Windows.HOST) {
      top.getChildren().add(access);
    }

    if (all) {
      this.c.content.getChildren().addAll(top, list, chart);
    } else {
      this.c.content.getChildren().addAll(top, chart, list);
    }

    List<String> signatures = new ArrayList<>();
    Consumer<Snapshot> refresh =
        s -> {
          if (showTemp) {
            temp.update(s, this.c.cfg.limit("cpu"));
          }

          boolean showAccess = s.time() > 0L && CpuTemperature.measured(s) == null;
          if (showAccess && showTemp) {
            access.setText(CpuTemperature.explanation(s));
          }

          access.setManaged(showAccess);
          access.setVisible(showAccess);
          List<Reading> metrics =
              s.readings().values().stream()
                  .filter(mx -> all || mx.group().equals(group) && DeviceSummary.important(mx))
                  .toList();
          List<String> ids = metrics.stream().map(Reading::id).toList();
          if (!signatures.equals(ids)) {
            signatures.clear();
            signatures.addAll(ids);
            String selected =
                selector.getValue() == null
                    ? (group.equals("cpu") && CpuTemperature.measured(s) != null
                        ? "cpu.temp"
                        : group + ".load")
                    : selector.getValue().id();
            selector.getItems().setAll(metrics);
            Reading m =
                metrics.stream()
                    .filter(a -> a.id().equals(selected))
                    .findFirst()
                    .orElseGet(
                        () ->
                            metrics.stream()
                                .filter(a -> a.value() != null)
                                .findFirst()
                                .orElse(metrics.isEmpty() ? null : metrics.getFirst()));
            selector.setValue(m);
            chart.select(m);
          }

          chart.tick(s);
          updateHint.accept(s);
          String q = filter.getText().toLowerCase(Locale.ROOT);
          ArrayList<DataPages.Row> rows = new ArrayList<>();

          for (Reading m : metrics) {
            boolean favorite = favorites.contains(m.id());
            if ((!fav.isSelected() || favorite)
                && (m.name() + " " + m.id() + " " + m.source())
                    .toLowerCase(Locale.ROOT)
                    .contains(q)) {
              DoubleSummaryStatistics st = this.c.app.monitor.history.stats(m.id());
              rows.add(
                  new DataPages.Row(
                      m,
                      st.getCount() > 0L ? st.getMin() : null,
                      st.getCount() > 0L ? st.getAverage() : null,
                      st.getCount() > 0L ? st.getMax() : null,
                      favorite ? "★" : "☆"));
            }
          }

          data.accept(rows);
          if (!all) {
            List<Fact> details = DeviceSummary.facts(s, group);
            if (!details.equals(displayedFacts) || facts.getChildren().isEmpty()) {
              displayedFacts.clear();
              displayedFacts.addAll(details);
              facts.getChildren().clear();

              for (Fact f : details) {
                if (!f.label().equals("temperature")) {
                  facts.getChildren().add(Devices.property(Text.t(f.label()), f.display()));
                }
              }

              if (details.isEmpty()) {
                facts.getChildren().add(Ui.note("reasonMissing"));
              }
            }
          }
        };
    view.setRowFactory(
        v -> {
          TableRow<DataPages.Row> r = new TableRow<>();
          r.setOnMouseClicked(
              e -> {
                if (!r.isEmpty()) {
                  Reading item = r.getItem().m;
                  if (e.getX() < star.getWidth()) {
                    if (!favorites.add(item.id())) {
                      favorites.remove(item.id());
                    }

                    this.c.cfg.put("fav", String.join(",", favorites));
                    this.c.persist();
                  } else {
                    selector.setValue(item);
                    chart.select(item);
                  }

                  refresh.accept(this.c.app.monitor.latest());
                }
              });
          return r;
        });
    filter.textProperty().addListener((o, a, b) -> refresh.accept(this.c.app.monitor.latest()));
    fav.setOnAction(e -> refresh.accept(this.c.app.monitor.latest()));
    return refresh;
  }

  private record Row(Reading m, Double min, Double avg, Double max, String star) {}
}
