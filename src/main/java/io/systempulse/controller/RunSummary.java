package io.systempulse.controller;

import io.systempulse.report.BriefReport;
import io.systempulse.stress.TestResult;
import io.systempulse.util.Text;
import io.systempulse.view.Ui;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

final class RunSummary {
  private RunSummary() {}

  private static Label line(String text, String style) {
    Label label = Ui.label(text, style);
    label.setWrapText(true);
    label.setMinHeight(Double.NEGATIVE_INFINITY);
    return label;
  }

  private static Label cell(String text, String style, double size) {
    Label l = line(text, style);
    l.setAlignment(Pos.CENTER_RIGHT);
    l.setPrefWidth(size);
    l.setMinWidth(size);
    l.setMaxWidth(size);
    return l;
  }

  private static VBox temperatures(BriefReport brief) {
    VBox grid = Ui.style(new VBox(), "thermalTable");
    grid.setId("reportTemperatures");
    grid.getChildren()
        .add(
            Ui.style(
                Ui.row(
                    8.0,
                    Ui.grow(Ui.label(Text.t("briefComponent"), "muted small")),
                    cell(Text.t("briefPeak"), "muted small", 88.0),
                    cell(Text.t("briefLimit"), "muted small", 88.0),
                    cell(Text.t("briefState"), "muted small", 162.0)),
                "thermalHeader"));

    for (BriefReport.Temperature temp : brief.temperatures()) {
      StackPane icon =
          Ui.style(new StackPane(Ui.icon(temp.group(), 16)), "thermalIcon " + temp.group());
      String tint = temp.tone().equals("neutral") ? "muted" : temp.tone();
      Label label = Ui.grow(line(temp.name(), "h3"));
      HBox row =
          Ui.row(
              8.0,
              Ui.grow(Ui.row(9.0, icon, label)),
              cell(temp.value(), "h3 " + tint, 88.0),
              cell(temp.limit(), "", 88.0),
              cell(temp.status(), "small " + tint, 162.0));
      grid.getChildren().add(Ui.style(row, "thermalRow"));
    }

    return grid;
  }

  static String reason(String id) {
    return Text.t(
        switch (id) {
          case "heat" -> "briefExceeded";
          case "manual", "closing" -> "briefStopped";
          case "passed" -> "briefFinished";
          case "workerTimeout" -> "briefWorker";
          case "timeout", "lost" -> "briefSensor";
          default -> id;
        });
  }

  static VBox card(TestResult run, Runnable reports) {
    BriefReport brief = BriefReport.test(run);
    HBox top =
        Ui.row(
            11.0,
            Ui.grow(line(brief.headline(), "h2 " + brief.tone())),
            Ui.label(Text.t(run.plan().kind().name()), "pill " + brief.tone()));
    if (reports == null) {
      top.getChildren().add(Ui.label(brief.date(), "muted small"));
    }

    if (reports != null) {
      top.getChildren().add(Ui.button(Text.t("reports"), "next", "action", reports));
    }

    VBox panel =
        Ui.style(
            Ui.panel(top, line(brief.advice(), ""), temperatures(brief)),
            "runSummary " + brief.tone());
    panel.setSpacing(8.0);
    panel.setId("miniReport");

    for (BriefReport.Item d : brief.details()) {
      if (reports == null || d.name().equals(Text.t("briefDuration"))) {
        Label key = line(d.name(), "muted small");
        key.setMinWidth(165.0);
        key.setPrefWidth(165.0);
        panel.getChildren().add(Ui.row(10.0, key, Ui.grow(line(d.value(), "small"))));
      }
    }

    return panel;
  }
}
