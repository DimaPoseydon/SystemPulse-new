package io.systempulse.view;

import io.systempulse.config.Settings;
import io.systempulse.dto.Snapshot;
import io.systempulse.model.Reading;
import io.systempulse.monitoring.History;
import io.systempulse.repository.Repository;
import io.systempulse.util.Text;
import java.util.ArrayList;
import java.util.DoubleSummaryStatistics;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.scene.shape.Circle;

public final class TimelinePane extends VBox {
  private static final int[] MINUTES = new int[] {1, 5, 15, 60, 1440};
  private final Plot plot;
  private final HBox ranges = Ui.row(1.0);
  private final Label stats = Ui.label("", "small muted");
  private final Button pause;
  private final History history;
  private final Repository repo;
  private final Settings settings;
  private final boolean archived;
  private final boolean overview;
  private final List<Reading> chosen = new ArrayList<>();
  private long latest;
  private long end;
  private long cleared;
  private long revision;
  private final Map<String, List<History.Point>> cache = new LinkedHashMap<>();
  private final Set<String> querying = new HashSet<>();
  private long cachedFrom;
  private long cachedTo;
  private long lastFetch;
  private String selection = "";
  private int index;
  private boolean frozen;

  public TimelinePane(
      Repository repo, History history, Settings settings, boolean archived, boolean overview) {
    this.repo = repo;
    this.history = history;
    this.settings = settings;
    this.archived = archived;
    this.overview = overview;
    this.plot = new Plot(overview ? 184 : 246, false);
    Ui.style(this, "panel");
    this.setSpacing(13.0);
    this.index = archived ? 2 : 0;
    this.pause = Ui.tool("pause", "pause", this::pause);
    Ui.style(this.ranges, "segments");
    this.ranges.setAlignment(Pos.CENTER);

    for (int i = 0; i < 5; i++) {
      int pos = i;
      int m = MINUTES[i];
      this.ranges
          .getChildren()
          .add(
              Ui.button(
                  (m >= 60 ? m / 60 : m) + " " + Text.t(m >= 60 ? "hour" : "minute"),
                  null,
                  "segment",
                  () -> {
                    this.index = pos;
                    if (!this.frozen) {
                      this.end = this.latest;
                    }

                    this.redraw();
                  }));
    }

    HBox header =
        Ui.row(
            8.0,
            Ui.label(Text.t(overview ? "workload" : (archived ? "history" : "watch")), "h2"),
            Ui.gap(),
            this.ranges,
            this.pause);
    if (!overview) {
      header
          .getChildren()
          .addAll(
              Ui.tool("back", "back", () -> this.pan(-this.duration() / 2L)),
              Ui.tool("next", "next", () -> this.pan(this.duration() / 2L)));
      if (!archived) {
        header
            .getChildren()
            .add(
                Ui.tool(
                    "clear",
                    "clear",
                    () -> {
                      this.cleared = this.latest + 1L;
                      this.redraw();
                    }));
      }
    }

    this.getChildren().add(header);
    if (overview) {
      HBox legend = Ui.row(18.0);

      for (String s : List.of("cpu", "ram", "gpu")) {
        CheckBox box = new CheckBox(s.toUpperCase(Locale.ROOT));
        box.setSelected(true);
        String id = s + ".load";
        Reading m = new Reading(id, s + "Load", "%", null, "", null);
        this.chosen.add(m);
        box.setOnAction(
            e -> {
              if (box.isSelected()) {
                this.chosen.add(m);
              } else {
                this.chosen.remove(m);
              }

              this.redraw();
            });
        Circle dot = Ui.dot(s);
        box.setGraphic(dot);
        legend.getChildren().add(box);
      }

      this.getChildren().add(legend);
    }

    this.getChildren().add(this.plot);
    if (!overview) {
      this.getChildren()
          .addAll(this.stats, Ui.label(Text.t(archived ? "historyHint" : "drag"), "muted small"));
    }

    this.plot.navigate(
        step -> {
          this.index = Math.clamp(this.index + step, 0, 4);
          this.redraw();
        },
        this::pan);
  }

  private long duration() {
    return MINUTES[this.index] * 60000L;
  }

  private void pause() {
    this.frozen = !this.frozen;
    this.pause.setGraphic(Ui.icon(this.frozen ? "resume" : "pause", 17));
    this.pause.setAccessibleText(Text.t(this.frozen ? "resume" : "pause"));
    if (!this.frozen) {
      this.end = this.latest;
    }

    this.redraw();
  }

  private void pan(long delta) {
    this.end = Math.max(this.duration(), Math.min(this.latest, this.end + delta));
    if (this.end < this.latest && !this.frozen) {
      this.pause();
    } else {
      this.redraw();
    }
  }

  public void select(Reading m) {
    this.chosen.clear();
    if (m != null) {
      this.chosen.add(m);
    }

    this.redraw();
  }

  public void tick(Snapshot s) {
    this.latest = s.time();
    if (!this.frozen) {
      this.end = this.latest;
      this.redraw();
    }
  }

  private void redraw() {
    for (int i = 0; i < 5; i++) {
      Node n = this.ranges.getChildren().get(i);
      n.getStyleClass().remove("active");
      if (i == this.index) {
        n.getStyleClass().add("active");
      }
    }

    long from = this.end - this.duration();
    long to = this.end;
    boolean useDb = this.archived || this.index > 1 || this.frozen && to < this.latest - 60000L;
    String key =
        this.index
            + ":"
            + useDb
            + ":"
            + this.cleared
            + ":"
            + this.chosen.stream().map(Reading::id).toList();
    if (!key.equals(this.selection)
        || this.frozen && (this.cachedTo != to || this.cachedFrom != from)
        || to < this.cachedTo) {
      this.selection = key;
      this.revision++;
      this.cache.clear();
      this.querying.clear();
      this.lastFetch = 0L;
    }

    if (to > 0L && !this.chosen.isEmpty()) {
      if (useDb
          && this.querying.isEmpty()
          && (this.lastFetch == 0L
              || to - this.lastFetch
                  >= Math.min(5000L, this.settings.number("record", 10, 1, 300) * 1000L))) {
        this.lastFetch = to;
        this.cachedFrom = from;
        this.cachedTo = to;
        long token = this.revision;

        for (Reading item : this.chosen) {
          String id = item.id();
          this.querying.add(id);
          this.repo
              .trace(id, Math.max(from, this.cleared), to)
              .whenComplete(
                  (data, error) ->
                      Platform.runLater(
                          () -> {
                            if (token == this.revision) {
                              this.querying.remove(id);
                              if (error == null) {
                                this.cache.put(id, data);
                              } else {
                                this.lastFetch = 0L;
                              }

                              if (this.querying.isEmpty() && !this.chosen.isEmpty()) {
                                this.renderRange();
                              }
                            }
                          }));
        }
      }

      this.renderRange();
    } else {
      this.plot.data(List.of(), 0L, 1L, "", 0.0);
      this.stats.setText("");
    }
  }

  private void renderRange() {
    long from = this.end - this.duration();
    long to = this.end;
    Reading m = this.chosen.getFirst();
    double limit = m.unit().equals("°C") ? this.settings.limit(m.group()) : 0.0;
    Map<String, Plot.Line> lines = new LinkedHashMap<>();

    for (Reading item : this.chosen) {
      List<History.Point> live =
          this.archived
              ? List.of()
              : this.history.points(item.id()).stream()
                  .filter(pt -> pt.time() >= Math.max(from, this.cleared) && pt.time() <= to)
                  .toList();
      long cutoff = live.isEmpty() ? Long.MAX_VALUE : live.getFirst().time();
      List<History.Point> merged = new ArrayList<>();

      for (History.Point point : this.cache.getOrDefault(item.id(), List.of())) {
        if (point.time() >= Math.max(from, this.cleared)
            && point.time() <= to
            && point.time() < cutoff) {
          merged.add(point);
        }
      }

      merged.addAll(live);
      lines.put(item.id(), new Plot.Line(item.name(), item.group(), merged));
    }

    this.show(lines, from, to, m, limit);
  }

  private void show(Map<String, Plot.Line> lines, long from, long to, Reading m, double limit) {
    long interval = this.settings.pollMillis();
    if (this.archived || this.index > 1 || this.frozen && to < this.latest - 60000L) {
      interval =
          Math.max(
              interval,
              Math.max(this.settings.number("record", 10, 1, 300) * 1000L, (to - from) / 1500L));
    }

    this.plot.cadence(interval);
    this.plot.data(List.copyOf(lines.values()), from, to, m.unit(), limit);
    DoubleSummaryStatistics s =
        lines.values().iterator().next().data().stream()
            .mapToDouble(History.Point::value)
            .summaryStatistics();
    this.stats.setText(
        Text.time(from, "dd.MM HH:mm:ss")
            + "  –  "
            + Text.time(to, "dd.MM HH:mm:ss")
            + "     "
            + (s.getCount() == 0L
                ? Text.t("na")
                : Text.t("min")
                    + "  "
                    + Text.num(s.getMin())
                    + "     "
                    + Text.t("avg")
                    + "  "
                    + Text.num(s.getAverage())
                    + "     "
                    + Text.t("max")
                    + "  "
                    + Text.num(s.getMax())
                    + "  "
                    + m.unit()));
  }
}
