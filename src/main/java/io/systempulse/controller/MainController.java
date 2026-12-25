package io.systempulse.controller;

import io.systempulse.config.Settings;
import io.systempulse.dto.Snapshot;
import io.systempulse.notification.Notifier;
import io.systempulse.repository.Repository;
import io.systempulse.security.Windows;
import io.systempulse.service.PulseService;
import io.systempulse.util.Text;
import io.systempulse.view.Palette;
import io.systempulse.view.Plot;
import io.systempulse.view.Ui;
import java.awt.PopupMenu;
import java.awt.SystemTray;
import java.awt.Toolkit;
import java.awt.TrayIcon;
import java.awt.event.ActionListener;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import javafx.animation.FadeTransition;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.collections.ObservableList;
import javafx.fxml.FXML;
import javafx.geometry.Insets;
import javafx.geometry.Rectangle2D;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.control.Alert;
import javafx.scene.control.Alert.AlertType;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar.ButtonData;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.DialogPane;
import javafx.scene.control.Label;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Tooltip;
import javafx.scene.image.ImageView;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.Screen;
import javafx.stage.Stage;
import javafx.stage.WindowEvent;
import javafx.util.Duration;

public final class MainController {
  @FXML BorderPane root;
  @FXML VBox rail;
  @FXML VBox main;
  @FXML VBox navigation;
  @FXML VBox foot;
  @FXML VBox content;
  @FXML ScrollPane scroll;
  @FXML HBox tools;
  @FXML HBox banner;
  @FXML Label title;
  final Stage stage;
  final ProcessIcons icons = new ProcessIcons();
  final PulseService app;
  final Settings cfg;
  private Timeline clock;
  private final Map<String, Button> links = new LinkedHashMap<>();
  private long unread;
  private int noticePriority;
  private String current = "dashboard";
  private long shown;
  private long until;
  private Button emergency;
  private Button bell;
  private Consumer<Snapshot> render;
  private TrayIcon tray;
  private double w;
  private double h;
  private double x;
  private double y;
  private boolean maximized;
  private final List<String> components =
      List.of("cpu", "gpu", "ram", "disk", "board", "net", "battery");
  private final List<String> actions = List.of("processes", "sensors", "stress", "history");
  private final List<String> sections =
      List.of(
          "dashboard",
          "devices",
          "cpu",
          "gpu",
          "ram",
          "disk",
          "board",
          "net",
          "battery",
          "processes",
          "sensors",
          "stress",
          "history",
          "reports",
          "events",
          "settings",
          "about");
  private HBox headerPane;
  private HBox bar;
  private Label barTitle;
  private ImageView mast;
  private boolean mini;
  private double largeWidth;
  private double largeHeight;
  private boolean largeMax;
  private long lastDashboard;
  private boolean inTray;
  private boolean exiting;

  public MainController(Stage stage, PulseService app) {
    this.stage = stage;
    this.app = app;
    this.cfg = app.settings;
  }

  public void open() {
    Rectangle2D screen = Screen.getPrimary().getVisualBounds();
    this.stage.setMinWidth(990.0);
    this.stage.setMinHeight(660.0);
    this.w = Math.min(screen.getWidth(), this.cfg.number("width", 1390, 990, 5000));
    this.h = Math.min(screen.getHeight(), this.cfg.number("height", 920, 660, 4000));
    this.stage.setWidth(this.w);
    this.stage.setHeight(this.h);
    this.x = this.cfg.number("x", (int) ((screen.getWidth() - this.w) / 2.0), -10000, 10000);
    this.y = this.cfg.number("y", (int) ((screen.getHeight() - this.h) / 2.0), -10000, 10000);
    if (!Screen.getScreensForRectangle(this.x, this.y, 150.0, 45.0).isEmpty()) {
      this.stage.setX(this.x);
      this.stage.setY(this.y);
    }

    this.stage.setMaximized(this.cfg.flag("max", false));
    this.stage.setAlwaysOnTop(this.cfg.flag("pin", false));
    this.stage.setOnCloseRequest(
        e -> {
          if (this.app.busy() && !this.confirm("exitTest")) {
            e.consume();
          } else {
            this.exiting = true;
            Platform.runLater(Platform::exit);
          }
        });
    this.stage
        .iconifiedProperty()
        .addListener(
            (o, old, iconified) -> {
              if (iconified && this.tray != null && this.cfg.flag("minimizeTray", false)) {
                Platform.runLater(
                    () -> {
                      if (!this.exiting
                          && this.stage.isShowing()
                          && this.stage.isIconified()
                          && this.tray != null
                          && this.cfg.flag("minimizeTray", false)) {
                        this.inTray = true;
                        this.stage.hide();
                      }
                    });
              } else if (!iconified && this.stage.isShowing() && !this.exiting) {
                this.shown = -1L;
                this.app.monitor.refresh();
              }
            });
    this.stage.widthProperty().addListener((o, a, b) -> this.resizeNavigation());
    this.stage.heightProperty().addListener((o, a, b) -> this.resizeNavigation());
    this.root.setStyle("-fx-font-family:'" + (Windows.HOST ? "Segoe UI" : "DejaVu Sans") + "';");
    this.reload();
    this.clock = new Timeline(new KeyFrame(Duration.millis(160.0), e -> this.tick()));
    this.clock.setCycleCount(-1);
    this.clock.play();
  }

  void reload() {
    Text.language(this.cfg.get("language", "ru"));
    this.until = 0L;
    this.visible(this.banner, false);
    this.theme();
    this.installTray();
    this.header();
    this.layoutNavigation();
    this.go(this.current);
  }

  private String labelKey(String id) {
    if (Ui.palette == Palette.ARCADE) {
      return switch (id) {
        case "dashboard" -> "homeRetro";
        case "ram" -> "memory";
        default -> id;
      };
    } else if (this.stage.getWidth() < 1310.0) {
      return switch (id) {
        case "dashboard" -> "overviewShort";
        case "devices" -> "deviceShort";
        default -> id;
      };
    } else {
      return id;
    }
  }

  private Button link(String key, String css, boolean icon) {
    Button b = Ui.button("", icon ? key : null, "nav " + css, () -> this.go(key));
    b.setAccessibleText(Text.t(key));
    b.setId("nav-" + key);
    Ui.tip(b, Text.t(key));
    b.setMaxWidth(Double.MAX_VALUE);
    b.setMinWidth(0.0);
    this.links.put(key, b);
    return b;
  }

  private MenuButton menu(String name, List<String> items) {
    MenuButton m = Ui.style(new MenuButton(Text.t(name)), "sectionMenu");
    m.setGraphic(
        Ui.icon(
            name.equals("tools") ? "processes" : (name.equals("watch") ? "sensors" : "events"),
            17));

    for (String id : items) {
      MenuItem i = new MenuItem(Text.t(id), Ui.icon(id, 16));
      i.setId("jump-" + id);
      i.setOnAction(e -> this.go(id));
      m.getItems().add(i);
    }

    m.setUserData(items);
    return m;
  }

  private void layoutNavigation() {
    Palette p = Ui.palette;
    if (this.headerPane == null) {
      this.headerPane = (HBox) this.main.getChildren().getFirst();
    }

    if (this.tools.getParent() instanceof HBox h) {
      h.getChildren().remove(this.tools);
    }

    this.navigation.getChildren().clear();
    this.foot.getChildren().clear();
    this.links.clear();
    this.root.setTop(null);
    this.bar = null;
    this.mast = null;
    boolean dark = p == Palette.DARK;
    boolean arcade = p == Palette.ARCADE;
    this.visible(this.rail, dark || arcade);
    this.visible(this.rail.getChildren().getFirst(), dark);
    this.visible(((HBox) this.rail.getChildren().getFirst()).getChildren().get(1), false);
    this.visible(this.foot, dark);
    if (dark) {
      this.headerPane.getChildren().add(this.tools);

      for (String id : this.sections) {
        boolean bottom = id.equals("settings") || id.equals("about");
        Button b = this.link(id, "side", true);
        b.setGraphic(Ui.icon(id, 20));
        (bottom ? this.foot : this.navigation).getChildren().add(b);
      }
    } else {
      this.bar = Ui.style(Ui.row(8, Ui.gap()), "topBar");
      this.barTitle = null;
      if (!arcade) {
        ImageView logo =
            new ImageView(this.getClass().getResource("/ui/mark32.png").toExternalForm());
        logo.setFitWidth(26);
        logo.setFitHeight(26);
        this.barTitle = Ui.label("SystemPulse", "wordmark");
        this.bar.getChildren().addAll(0, List.of(logo, this.barTitle));
      }
      if (p == Palette.LIGHT) {
        this.bar
            .getChildren()
            .addAll(
                this.link("dashboard", "horizontal", true),
                this.link("devices", "horizontal", true),
                this.menu("watch", this.components),
                this.menu("tools", this.actions),
                this.link("reports", "horizontal", true),
                this.link("events", "horizontal", true),
                Ui.gap(),
                this.link("settings", "quick", true),
                this.link("about", "quick", true));
      } else {
        if (arcade) {
          int n = 0;

          for (String id :
              List.of("dashboard", "processes", "sensors", "ram", "net", "stress", "settings")) {
            Button b = this.link(id, "foil f" + n++, false);
            this.navigation.getChildren().add(b);
          }

          Button quit =
              Ui.button(
                  Text.t("exit").toUpperCase(Locale.ROOT),
                  null,
                  "nav foil f7",
                  () ->
                      this.stage.fireEvent(
                          new WindowEvent(this.stage, WindowEvent.WINDOW_CLOSE_REQUEST)));
          quit.setMaxWidth(Double.MAX_VALUE);
          this.navigation.getChildren().add(quit);
        } else {
          this.bar
              .getChildren()
              .addAll(
                  this.link("dashboard", "quick", true),
                  this.link("stress", "quick", true),
                  this.link("settings", "quick", true));
        }

        this.bar.getChildren().add(this.menu("navMenu", this.sections));
      }

      this.bar.getChildren().add(this.tools);
      this.root.setTop(this.bar);
    }

    this.resizeNavigation();
    this.refreshNav();
  }

  private void resizeNavigation() {
    if (this.headerPane != null) {
      for (String css : List.of("narrow", "low")) {
        boolean needed =
            css.equals("narrow") ? this.stage.getWidth() < 1180.0 : this.stage.getHeight() < 780.0;
        if (needed != this.root.getStyleClass().contains(css)) {
          if (needed) {
            this.root.getStyleClass().add(css);
          } else {
            this.root.getStyleClass().remove(css);
          }
        }
      }

      double width = this.stage.getWidth();
      double height = this.stage.getHeight();
      boolean dark = Ui.palette == Palette.DARK;
      boolean arcade = Ui.palette == Palette.ARCADE;
      this.rail.setPrefWidth(dark ? 74.0 : Math.clamp(width * 0.215, 198.0, 350.0));
      if (this.bar != null) {
        if (barTitle != null)
          this.visible(barTitle, width >= (Ui.palette == Palette.LIGHT ? 1210 : 650));
        this.bar.setSpacing(width < 1140.0 ? 3.0 : 9.0);
      }

      this.links.forEach(
          (key, b) -> {
            ObservableList<String> classes = b.getStyleClass();
            String label = Text.t(this.labelKey(key));
            if (dark) {
              b.setStyle(
                  "-fx-pref-height:" + Math.clamp((height - 144.0) / 17.0, 26.0, 47.0) + "px;");
            } else if (arcade) {
              b.setText(label.toUpperCase(Locale.ROOT));
            } else if (classes.contains("horizontal")) {
              b.setText(
                  !(width < 1210.0) || !key.equals("events") && !key.equals("reports")
                      ? label
                      : "");
            } else if (Ui.palette == Palette.COMPACT) {
              this.visible(b, width > 730.0 || key.equals("dashboard"));
            }
          });
      if (arcade) {
        for (Node n : this.navigation.getChildren()) {
          double h =
              Math.clamp(
                  Math.floor(
                      (height
                              - (this.mast == null
                                  ? 160.0
                                  : Math.clamp(height * 0.2, 108.0, 235.0) + 196.0))
                          / 8.0),
                  33.0,
                  100.0);
          double fs =
              Math.min(
                  h * 0.58,
                  this.rail.getPrefWidth() * (n == this.links.get("stress") ? 0.085 : 0.106));
          n.setStyle("-fx-pref-height:" + h + "px;-fx-font-size:" + Math.floor(fs) + "px;");
        }

        if (this.mast != null) {
          this.mast.setFitWidth(Math.max(width - 12.0, 1.0));
          this.mast.setFitHeight(Math.clamp(height * 0.2, 108.0, 235.0));
        }
      }
    }
  }

  private void refreshNav() {
    boolean home = "dashboard".equals(this.current);
    if (this.mini && (!home || Ui.palette != Palette.COMPACT)) {
      this.toggleMini();
    }

    boolean small = Ui.palette == Palette.COMPACT && home;
    this.stage.setMinWidth(small ? 510.0 : 990.0);
    this.stage.setMinHeight(small ? 405.0 : 660.0);
    if (!small && !this.stage.isMaximized()) {
      if (this.stage.getWidth() < 990.0) {
        this.stage.setWidth(990.0);
      }

      if (this.stage.getHeight() < 660.0) {
        this.stage.setHeight(660.0);
      }
    }

    if (Ui.palette == Palette.ARCADE) {
      if (this.bar.getParent() instanceof VBox top) {
        top.getChildren().remove(this.bar);
      }

      this.root.setTop(null);
      if (home) {
        this.mast = new ImageView(RetroArt.logo());
        this.mast.setSmooth(true);
        StackPane head = Ui.style(new StackPane(this.mast), "retroHead");
        this.root.setTop(new VBox(this.bar, RetroArt.strip(false), head, RetroArt.strip(false)));
      } else {
        this.mast = null;
        this.root.setTop(this.bar);
      }

      this.root.setBottom(home ? RetroArt.strip(true) : null);
    } else {
      this.root.setBottom(null);
    }

    this.visible(
        this.headerPane, !home || Ui.palette != Palette.ARCADE && Ui.palette != Palette.COMPACT);
    this.content.getStyleClass().remove("home");
    if (home) {
      this.content.getStyleClass().add("home");
    }

    this.scroll.setFitToHeight(home);
    if (this.bar != null) {
      for (Node node : this.bar.getChildren()) {
        if (node instanceof MenuButton m) {
          m.getStyleClass().remove("active");
          if (m.getUserData() instanceof List<?> ids
              && ids.contains(this.current)
              && !this.links.containsKey(this.current)) {
            m.getStyleClass().add("active");
          }
        }
      }
    }

    this.links.forEach(
        (id, b) -> {
          b.getStyleClass().remove("active");
          if (id.equals(this.current)) {
            b.getStyleClass().add("active");
          }
        });
    this.resizeNavigation();
  }

  boolean isMini() {
    return this.mini;
  }

  void toggleMini() {
    if (!this.mini) {
      this.largeWidth = this.stage.getWidth();
      this.largeHeight = this.stage.getHeight();
      this.largeMax = this.stage.isMaximized();
      this.stage.setMaximized(false);
      this.mini = true;
      this.stage.setWidth(580.0);
      this.stage.setHeight(460.0);
    } else {
      this.mini = false;
      this.stage.setWidth(this.largeWidth);
      this.stage.setHeight(this.largeHeight);
      this.stage.setMaximized(this.largeMax);
    }
  }

  private void theme() {
    Ui.palette = Palette.resolve(this.cfg.get("theme", "pulse"));
    this.root.getStyleClass().removeAll("pulse", "balance", "arcade", "compact");
    this.root.getStyleClass().add(Ui.palette.id());
    this.root
        .getStylesheets()
        .setAll(this.url(Ui.palette.id() + ".css"), this.url("base.css"), this.url("design.css"));
    this.root
        .lookupAll(".plot")
        .forEach(
            n -> {
              if (n instanceof Plot plot) {
                plot.repaint();
              }
            });
  }

  private void showThemes() {
    Dialog<ButtonType> dialog = new Dialog<>();
    dialog.initOwner(this.stage);
    dialog.setTitle(Text.t("theme"));
    DialogPane pane = dialog.getDialogPane();
    pane.getStylesheets().setAll(this.root.getStylesheets());
    pane.setContent(this.themePanel(dialog));
    pane.setPrefWidth(Math.min(this.stage.getWidth() - 28.0, 660.0));
    pane.getButtonTypes().add(new ButtonType(Text.t("close"), ButtonData.CANCEL_CLOSE));
    dialog.showAndWait();
  }

  private void selection(Parent group) {
    String active = Ui.palette.id();

    for (Node node : group.lookupAll(".themeChoice")) {
      boolean selected = node.getId().equals("theme-" + active);
      node.getStyleClass().remove("active");
      if (selected) {
        node.getStyleClass().add("active");
      }

      ((Button) node).getGraphic().lookup(".tick").setVisible(selected);
      node.setAccessibleHelp(selected ? Text.t("selectedTheme") : "");
    }
  }

  VBox themePanel() {
    return this.themePanel(null);
  }

  private VBox themePanel(Dialog<?> dialog) {
    HBox first = Ui.row(10.0);
    HBox second = Ui.row(10.0);
    VBox group =
        Ui.panel(
            Ui.row(
                10.0,
                Ui.label(Text.t("theme"), "h2"),
                Ui.gap(),
                Ui.label(Text.t("instantTheme"), "muted small")),
            first,
            second);

    for (Palette p : Palette.values()) {
      String id = p.id();
      HBox palette = Ui.row(0.0);

      for (String token : List.of("bg", "accent", "teal", "purple", "orange")) {
        Region swatch = Ui.equal(new Region());
        swatch.setPrefHeight(12.0);
        swatch.setStyle("-fx-background-color:" + p.color(token) + ";");
        palette.getChildren().add(swatch);
      }

      Node tick = Ui.style(Ui.icon("ok", 15), "tick");
      VBox preview =
          new VBox(
              6.0,
              palette,
              Ui.row(4.0, Ui.grow(Ui.label(Text.t(id), "h2")), tick),
              Ui.label(Text.t(id + "Hint"), "muted small"));
      Button choice = Ui.equal(Ui.style(new Button(), "themeChoice"));
      choice.setId("theme-" + id);
      choice.setAccessibleText(Text.t(id));
      choice.setGraphic(preview);
      preview.prefWidthProperty().bind(choice.widthProperty().subtract(30));
      choice.setOnAction(
          e -> {
            if (Ui.palette != p) {
              this.cfg.put("theme", id);
              this.persist();
              this.theme();
              this.layoutNavigation();
              if ("dashboard".equals(this.current)) {
                this.go(this.current);
              }

              this.selection(this.root);
              if (dialog != null) {
                dialog.getDialogPane().getStylesheets().setAll(this.root.getStylesheets());
              }
            }

            if (dialog != null) {
              dialog.close();
            }
          });
      (first.getChildren().size() < 2 ? first : second).getChildren().add(choice);
    }

    this.selection(group);
    return group;
  }

  private String url(String name) {
    return this.getClass().getResource("/ui/" + name).toExternalForm();
  }

  private void header() {
    this.emergency = Ui.button("STOP", null, "danger", this.app::stop);
    this.visible(this.emergency, this.app.busy());
    this.bell =
        Ui.tool(
            "bell",
            "notifications",
            () -> {
              this.unread = 0L;
              this.bell.setText("");
              this.bell.setTooltip(new Tooltip(Text.t("notifications")));
              this.go("events");
            });
    if (this.unread > 0L) {
      this.bell.setText(this.unread > 99L ? "99+" : Long.toString(this.unread));
    }

    this.tools
        .getChildren()
        .setAll(
            this.emergency,
            Ui.button(Text.t("theme"), "palette", "tool designButton", this::showThemes),
            this.bell);
  }

  private void visible(Node n, boolean value) {
    n.setManaged(value);
    n.setVisible(value);
  }

  void go(String key) {
    this.current = key;
    this.app.monitor.stressView("stress".equals(key));
    this.app.monitor.processView("processes".equals(key));
    this.refreshNav();
    this.title.setText(Text.t(key));
    this.content.getChildren().clear();
    this.scroll.setVvalue(0.0);

    this.render =
        switch (key) {
          case "devices" -> new Devices(this).build();
          case "dashboard" -> new Dashboard(this).build();
          case "net" -> new NetworkPage(this).build();
          case "netDetails" -> new NetworkPage(this).details();
          case "processes" -> new Processes(this).build();
          case "sensors", "history", "events" -> new DataPages(this).open(key);
          case "settings", "reports", "about", "stress" -> new Actions(this).open(key);
          default -> new DataPages(this).device(key);
        };
    this.shown = -1L;
    this.tick();
    FadeTransition fade = new FadeTransition(Duration.millis(145.0), this.content);
    fade.setFromValue(0.5);
    fade.setToValue(1.0);
    fade.play();
  }

  private void tick() {
    if (!this.inTray && !this.stage.isIconified()) {
      Snapshot s = this.app.monitor.latest();
      long now = System.currentTimeMillis();
      this.visible(this.emergency, this.app.busy());
      if (s.time() != this.shown
          || this.current.equals("dashboard") && now - this.lastDashboard > 1000L
          || this.current.equals("stress")
          || this.current.equals("reports")) {
        this.shown = s.time();
        this.lastDashboard = now;
        if (this.render != null) {
          this.render.accept(s);
        }
      }

      Notifier.Inbox.Batch batch = this.app.notice.take();
      if (batch != null) {
        Repository.Event ev = batch.event();
        this.unread = this.unread + batch.count();
        this.bell.setText(this.unread > 99L ? "99+" : Long.toString(this.unread));
        this.bell.setTooltip(
            new Tooltip(Text.t("notifications") + " · " + this.unread + "\n" + ev.message()));
        if (!this.banner.isVisible()
            || now > this.until
            || batch.priority() >= this.noticePriority) {
          this.toast(ev.message(), ev.level());
          this.noticePriority = batch.priority();
        }
      }

      this.bell.setStyle(this.unread > 0L ? "-fx-border-color:-accent;" : "");
      if (now > this.until) {
        this.visible(this.banner, false);
      }
    }
  }

  void persist() {
    this.app
        .save()
        .whenComplete(
            (ok, error) -> {
              if (error != null) {
                Platform.runLater(() -> this.toast(Text.t("settingsFailed"), "ERROR"));
              }
            });
  }

  void toast(String message, String level) {
    this.noticePriority = level.equals("ERROR") ? 3 : 0;
    Label text = Ui.grow(Ui.label(message, level.equals("ERROR") ? "bad" : "link"));
    text.setWrapText(true);
    this.banner
        .getChildren()
        .setAll(text, Ui.button("", "close", "bare", () -> this.visible(this.banner, false)));
    VBox.setMargin(this.banner, new Insets(0.0, 28.0, 14.0, 28.0));
    this.until = System.currentTimeMillis() + 5200L;
    this.visible(this.banner, true);
  }

  boolean confirm(String key) {
    return this.confirmText(Text.t(key));
  }

  boolean confirmText(String text) {
    Alert d = new Alert(AlertType.WARNING, text, ButtonType.OK, ButtonType.CANCEL);
    d.initOwner(this.stage);
    d.setTitle("SystemPulse");
    d.setHeaderText(Text.t("warning"));
    d.getDialogPane().getStylesheets().setAll(this.root.getStylesheets());
    d.getDialogPane().setPrefWidth(490.0);
    ((Button) d.getDialogPane().lookupButton(ButtonType.CANCEL)).setText(Text.t("cancel"));
    ((Button) d.getDialogPane().lookupButton(ButtonType.OK)).setDefaultButton(false);
    ((Button) d.getDialogPane().lookupButton(ButtonType.CANCEL)).setDefaultButton(true);
    return d.showAndWait().orElse(ButtonType.CANCEL) == ButtonType.OK;
  }

  void copy(String group) {
    Snapshot s = this.app.monitor.latest();
    StringBuilder text = new StringBuilder("SystemPulse · " + Text.date(s.time()) + "\n");
    DeviceSummary.cards(s, "").values().stream()
        .flatMap(Collection::stream)
        .filter(f -> (group == null || group.equals(f.group())) && !f.label().equals("temperature"))
        .forEach(f -> text.append(Text.t(f.label())).append("  ").append(f.display()).append("\n"));
    s.readings().values().stream()
        .filter(r -> (group == null || group.equals(r.group())) && DeviceSummary.important(r))
        .filter(
            r ->
                !r.group().equals("net")
                    || this.current.equals("netDetails")
                    || r.id().equals("net.in")
                    || r.id().equals("net.out"))
        .forEach(r -> text.append(r.name()).append("  ").append(r.display()).append("\n"));
    this.clipboard(text.toString());
  }

  void clipboard(String text) {
    ClipboardContent data = new ClipboardContent();
    data.putString(text);
    if (Clipboard.getSystemClipboard().setContent(data)) {
      this.toast(Text.t("copied"), "INFO");
    }
  }

  private void remember() {
    if (this.mini) {
      this.w = this.largeWidth;
      this.h = this.largeHeight;
      this.maximized = this.largeMax;
    } else {
      this.maximized = this.stage.isMaximized();
      if (!this.inTray
          && !this.maximized
          && !this.stage.isIconified()
          && this.stage.getWidth() >= 500.0
          && this.stage.getHeight() >= 350.0) {
        this.x = this.stage.getX();
        this.y = this.stage.getY();
        this.w = this.stage.getWidth();
        this.h = this.stage.getHeight();
      }
    }
  }

  boolean trayAvailable() {
    return this.tray != null;
  }

  void restoreWindow() {
    if (!this.exiting) {
      this.inTray = false;
      this.stage.setIconified(false);
      if (!this.stage.isShowing()) {
        this.stage.show();
      }

      Platform.runLater(
          () -> {
            if (!this.exiting && this.stage.isShowing()) {
              this.stage.setIconified(false);
              if (Screen.getScreensForRectangle(this.stage.getX(), this.stage.getY(), 150.0, 45.0)
                  .isEmpty()) {
                this.stage.centerOnScreen();
              }

              this.stage.toFront();
              this.stage.requestFocus();
              this.shown = -1L;
              this.app.monitor.refresh();
              this.tick();
            }
          });
    }
  }

  private void installTray() {
    try {
      if (!SystemTray.isSupported()) {
        return;
      }

      SystemTray system = SystemTray.getSystemTray();
      if (this.tray != null) {
        system.remove(this.tray);
      }

      PopupMenu menu = new PopupMenu();
      java.awt.MenuItem open = new java.awt.MenuItem(Text.t("open"));
      java.awt.MenuItem exit = new java.awt.MenuItem(Text.t("exit"));
      menu.add(open);
      menu.add(exit);
      TrayIcon icon =
          new TrayIcon(
              Toolkit.getDefaultToolkit()
                  .createImage(this.getClass().getResource("/ui/mark16.png")),
              "SystemPulse",
              menu);
      icon.setImageAutoSize(true);
      ActionListener show = e -> Platform.runLater(this::restoreWindow);
      open.addActionListener(show);
      icon.addActionListener(show);
      icon.addMouseListener(
          new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
              if (e.getButton() == 1 && e.getClickCount() == 1) {
                Platform.runLater(MainController.this::restoreWindow);
              }
            }
          });
      exit.addActionListener(
          e ->
              Platform.runLater(
                  () -> {
                    if (this.app.busy()) {
                      this.restoreWindow();
                      if (!this.confirm("exitTest")) {
                        return;
                      }
                    }

                    this.exiting = true;
                    Platform.exit();
                  }));
      system.add(icon);
      this.tray = icon;
      Platform.setImplicitExit(false);
    } catch (LinkageError | Exception ignored) {
      this.tray = null;
    }
  }

  public void dispose() {
    this.icons.close();
    this.exiting = true;
    if (this.clock != null) {
      this.clock.stop();
    }

    this.remember();
    this.cfg.put("width", (int) this.w);
    this.cfg.put("height", (int) this.h);
    this.cfg.put("x", (int) this.x);
    this.cfg.put("y", (int) this.y);
    this.cfg.put("max", this.maximized);
    if (this.tray != null) {
      SystemTray.getSystemTray().remove(this.tray);
    }
  }
}
