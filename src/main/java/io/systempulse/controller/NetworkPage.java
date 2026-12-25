package io.systempulse.controller;

import io.systempulse.dto.Snapshot;
import io.systempulse.model.Fact;
import io.systempulse.util.Text;
import io.systempulse.view.Ui;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.shape.Circle;

final class NetworkPage {
  private final MainController c;
  private static final List<String> BACKGROUND =
      List.of(
          "wan miniport",
          "минипорт wan",
          "мини-порт wan",
          "miniport wan",
          "виртуальн",
          "virtual",
          "loopback",
          "teredo",
          "isatap",
          "tunnel adapter",
          "6to4 adapter",
          "kernel debug",
          "отладки ядра",
          "wi-fi direct",
          "wifi direct",
          "host-only",
          "hyper-v",
          "vmware",
          "vethernet",
          "virtualbox",
          "packet scheduler",
          "планировщик пакетов",
          "ndis capture",
          "ndis filter",
          "lightweight filter",
          "wfp ",
          "npcap",
          "bluetooth device (personal area network)",
          "bluetooth device (rfcomm",
          "bluetooth enumerator",
          "перечислитель bluetooth",
          "microsoft bluetooth le enumerator",
          "microsoft network adapter multiplexor",
          "tap-windows",
          "wireguard",
          "wintun",
          "vpn adapter",
          "tailscale",
          "zerotier",
          "openvpn",
          "ras async",
          "root enumerator");

  static boolean auxiliary(String name) {
    String folded = name.toLowerCase(Locale.ROOT).replace('‑', '-').replace('–', '-');
    return BACKGROUND.stream().anyMatch(folded::contains);
  }

  static List<NetworkPage.Link> active(List<Fact> input) {
    LinkedHashMap<String, NetworkPage.Link> physical = new LinkedHashMap<>();
    LinkedHashMap<String, NetworkPage.Link> other = new LinkedHashMap<>();
    String name = "";
    String speed = "";
    boolean up = false;

    for (int i = 0; i <= input.size(); i++) {
      Fact f = i == input.size() ? null : input.get(i);
      if (f == null || f.group().equals("net")) {
        if (f != null && !f.label().startsWith("adapter#")) {
          if (f.label().equals("status")) {
            up = f.value().equals("@up");
          } else if (f.label().equals("link") && DeviceSummary.useful(f.value())) {
            speed = f.value().strip();
          }
        } else {
          if (up && DeviceSummary.useful(name)) {
            LinkedHashMap<String, NetworkPage.Link> target = auxiliary(name) ? other : physical;
            String key = name.toLowerCase(Locale.ROOT);
            NetworkPage.Link prior = target.get(key);
            if (prior == null || prior.speed().isEmpty()) {
              target.put(key, new NetworkPage.Link(name, speed));
            }
          }

          if (f == null) {
            break;
          }

          name = f.value().strip().replaceAll("\\s+", " ");
          speed = "";
          up = false;
        }
      }
    }

    return (physical.isEmpty() ? other : physical).values().stream().limit(2L).toList();
  }

  NetworkPage(MainController c) {
    this.c = c;
  }

  static String speed(Double mib) {
    return mib != null && Double.isFinite(mib) && !(mib < 0.0)
        ? Text.num(mib * 8.388608) + " " + Text.t("netMb")
        : "—";
  }

  private VBox rate(boolean inbound, Label value) {
    Circle dot = new Circle(5.0, Color.web(Ui.palette.color(inbound ? "accent" : "teal")));
    HBox title =
        Ui.row(
            9.0,
            dot,
            Ui.label(Text.t(inbound ? "download" : "upload"), "h2"),
            Ui.gap(),
            Ui.icon(inbound ? "in" : "out", 20));
    return Ui.style(Ui.panel(title, value), "netRate");
  }

  Consumer<Snapshot> build() {
    Label down = Ui.label("—", "big");
    Label up = Ui.label("—", "big");
    down.setId("netDown");
    up.setId("netUp");
    HBox metrics = Ui.row(14.0, Ui.equal(this.rate(true, down)), Ui.equal(this.rate(false, up)));
    LivePlot chart =
        new LivePlot(this.c, LivePlot.Mode.AXES, 154, "net.in", "accent")
            .compare("net.out", "teal");
    chart.prefHeightProperty().bind(this.c.scroll.heightProperty().subtract(405));
    VBox plot =
        Ui.style(
            Ui.panel(
                Ui.row(
                    8.0,
                    Ui.grow(Ui.label(Text.t("netGraph"), "h2")),
                    Dashboard.periods(chart, true)),
                chart),
            "netGraph");
    VBox adapters = new VBox(10.0);
    adapters.setId("netLinks");
    Button details =
        Ui.button(Text.t("netDetails"), "next", "action", () -> this.c.go("netDetails"));
    details.setId("netDetails");
    HBox heading =
        Ui.row(
            10.0,
            Ui.icon("net", 21),
            Ui.grow(Ui.label(Text.t("netActive"), "h2")),
            details,
            Ui.tool("copy", "copy", () -> this.c.copy("net")));
    VBox links = Ui.style(Ui.panel(heading, Ui.rule(), adapters), "netLinksCard");
    this.c.content.getChildren().addAll(metrics, plot, links);
    ArrayList<NetworkPage.Link> shown = new ArrayList<>();
    return s -> {
      down.setText(speed(s.value("net.in")));
      up.setText(speed(s.value("net.out")));
      chart.update(s);
      List<NetworkPage.Link> next = active(s.facts());
      if (next.isEmpty()) {
        String hint = Text.t(s.time() == 0L ? "wait" : "netNoLink");
        if (adapters.getChildren().size() != 1
            || !(adapters.getChildren().getFirst() instanceof Label l
                && hint.equals(l.getText()))) {
          adapters.getChildren().setAll(Ui.label(hint, "muted"));
        }

        shown.clear();
      } else if (!shown.equals(next)) {
        shown.clear();
        shown.addAll(next);
        adapters.getChildren().clear();

        for (NetworkPage.Link link : next) {
          Label name = Ui.tip(Ui.grow(Ui.label(link.name(), "h3")), link.name());
          Label speed = Ui.label(link.speed().replace("Mbps", Text.t("netMb")), "muted");
          speed.setMinWidth(Double.NEGATIVE_INFINITY);
          adapters.getChildren().add(Ui.row(14.0, name, speed, Ui.label(Text.t("up"), "pill")));
        }
      }
    };
  }

  Consumer<Snapshot> details() {
    this.c
        .content
        .getChildren()
        .add(Ui.button(Text.t("net"), "back", "action", () -> this.c.go("net")));
    return new DataPages(this.c).device("net");
  }

  record Link(String name, String speed) {
    String caption() {
      return this.speed.isEmpty() ? this.name : this.name + "  ·  " + this.speed;
    }
  }
}
