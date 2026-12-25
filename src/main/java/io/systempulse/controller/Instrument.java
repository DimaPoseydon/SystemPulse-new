package io.systempulse.controller;

import io.systempulse.view.Ui;
import javafx.geometry.VPos;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.scene.text.TextAlignment;

class Instrument extends Region {
  final Canvas canvas = new Canvas();

  Instrument(double width, double height) {
    this.getChildren().add(this.canvas);
    this.setMinSize(0.0, height);
    this.setPrefSize(width, height);
    this.setMaxSize(Double.MAX_VALUE, Double.MAX_VALUE);
  }

  @Override
  protected void layoutChildren() {
    double w = this.getWidth();
    double h = this.getHeight();
    this.canvas.setWidth(w);
    this.canvas.setHeight(h);
    GraphicsContext g = this.canvas.getGraphicsContext2D();
    g.clearRect(0.0, 0.0, w, h);
    g.save();
    if (w > 0.0 && h > 0.0) {
      this.paint(g, w, h);
    }

    g.restore();
  }

  void paint(GraphicsContext g, double w, double h) {}

  Color color(String key) {
    return Color.web(key.startsWith("#") ? key : Ui.palette.color(key));
  }

  void text(GraphicsContext g, String s, double size, Color ink, double x, double y, double max) {
    g.setFill(ink);
    g.setTextAlign(TextAlignment.CENTER);
    g.setTextBaseline(VPos.CENTER);
    g.setFont(Font.font("System", FontWeight.BOLD, size));
    g.fillText(s, x, y, max);
  }
}
