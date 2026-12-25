package io.systempulse.model;

import io.systempulse.util.Text;

public record Reading(
    String id, String label, String unit, Double value, String source, String reason) {
  public Reading {
    if (value != null && !Double.isFinite(value)) {
      throw new IllegalArgumentException(id);
    }
  }

  public String group() {
    int dot = this.id.indexOf('.');
    return dot < 0 ? this.id : this.id.substring(0, dot);
  }

  public String name() {
    return Text.t(this.label);
  }

  public String display() {
    return this.value == null ? Text.t("na") : Text.num(this.value) + " " + this.unit;
  }

  public String hint() {
    return this.source + (this.reason == null ? "" : " · " + Text.t(this.reason));
  }
}
