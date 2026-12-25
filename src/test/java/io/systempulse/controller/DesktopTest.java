package io.systempulse.controller;

import static org.junit.jupiter.api.Assertions.*;

import io.systempulse.service.PulseService;
import io.systempulse.util.Text;
import java.awt.image.BufferedImage;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import javafx.application.Platform;
import javafx.fxml.FXMLLoader;
import javafx.scene.*;
import javafx.scene.control.*;
import javafx.stage.Stage;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

@EnabledIfSystemProperty(named = "pulse.ui", matches = "true")
class DesktopTest {
  @TempDir Path home;
  MainController main;
  PulseService service;
  Stage stage;

  static void fx(Runnable task) throws Exception {
    FutureTask<Void> invocation = new FutureTask<>(task, null);
    Platform.runLater(invocation);
    invocation.get(15, TimeUnit.SECONDS);
  }

  void assertHeader() {
    assertEquals(3, main.tools.getChildren().size());
    for (var n : main.tools.getChildren()) {
      assertTrue(n instanceof Button);
      assertFalse("В реальном времени".equals(((Button) n).getText()));
      assertFalse("Компактный режим".equals(n.getAccessibleText()));
    }
  }

  void capture(String name) {
    if (!Boolean.getBoolean("pulse.capture")) return;
    try {
      var im = stage.getScene().snapshot(null);
      int w = (int) im.getWidth(), h = (int) im.getHeight();
      var buf = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
      var pixels = im.getPixelReader();
      for (int y = 0; y < h; y++)
        for (int x = 0; x < w; x++) buf.setRGB(x, y, pixels.getArgb(x, y));
      javax.imageio.ImageIO.write(buf, "png", Path.of("target", name + ".png").toFile());
    } catch (Exception e) {
      throw new AssertionError(e);
    }
  }

  @SuppressWarnings("unchecked")
  private void changeLanguage(String id) {
    ComboBox<String> box = (ComboBox<String>) main.content.lookup("#language");
    box.getSelectionModel().select(id);
    main.root.applyCss();
    main.root.layout();
    assertEquals(id, service.settings.get("language", ""));
  }

  @Test
  void allSectionsAndUiHeartbeat() throws Exception {
    var errors = new CopyOnWriteArrayList<Throwable>();
    Platform.startup(
        () -> {
          Thread.currentThread().setUncaughtExceptionHandler((t, e) -> errors.add(e));
          Platform.setImplicitExit(false);
        });
    service = new PulseService(home);
    service.settings.put("theme", "arcade");
    try {
      service.db.result(io.systempulse.report.ReportMetricTest.example()).get(5, TimeUnit.SECONDS);
      fx(
          () -> {
            try {
              stage = new Stage();
              main = new MainController(stage, service);
              var loader = new FXMLLoader(getClass().getResource("/ui/shell.fxml"));
              loader.setController(main);
              Parent root = loader.load();
              stage.setScene(new Scene(root));
              main.open();
              stage.show();
              service.monitor.start();
            } catch (Exception e) {
              throw new AssertionError(e);
            }
          });
      Thread.sleep(900);
      fx(
          () -> {
            assertTrue(main.root.lookup(".retroHead") != null);
            assertNoDuplicateLogo();
            capture("retro");
            main.go("reports");
          });
      Thread.sleep(700);
      fx(
          () -> {
            assertNoDuplicateLogo();
            assertReportOptions();
            capture("full");
            stage.setWidth(990);
            stage.setHeight(660);
          });
      Thread.sleep(450);
      fx(
          () -> {
            capture("narrowRetro");
            var last = main.content.lookup("#exportTest");
            assertTrue(
                last.localToScene(last.getBoundsInLocal()).getMaxX()
                    <= stage.getScene().getWidth());
            assertFalse(((Button) last).isDisabled());
            main.go("settings");
          });
      Thread.sleep(250);
      fx(
          () -> {
            var field = (TextField) main.content.lookup("#setting-days");
            field.setText("45");
            assertEquals(4, main.content.lookupAll(".themeChoice").size());
            for (String theme : List.of("pulse", "compact", "balance", "arcade")) {
              ((Button) main.content.lookup("#theme-" + theme)).fire();
              main.root.applyCss();
              main.root.layout();
              assertSame(field, main.content.lookup("#setting-days"));
              assertEquals(theme, service.settings.get("theme", ""));
              assertEquals(1, main.content.lookupAll(".themeChoice.active").size());
              if (theme.equals("arcade")) assertNoDuplicateLogo();
              if (theme.equals("compact") || theme.equals("balance"))
                assertTrue(
                    ((javafx.scene.layout.HBox) main.root.lookup(".topBar"))
                        .getChildren().stream()
                            .anyMatch(javafx.scene.image.ImageView.class::isInstance));
            }
            changeLanguage("en");
            assertEquals("45", ((TextField) main.content.lookup("#setting-days")).getText());
            main.go("reports");
          });
      Thread.sleep(650);
      fx(
          () -> {
            assertReportOptions();
            capture("reportsEnglish");
            stage.setWidth(1320);
            stage.setHeight(900);
          });
      for (String page :
          List.of(
              "dashboard",
              "devices",
              "cpu",
              "gpu",
              "ram",
              "disk",
              "board",
              "net",
              "netDetails",
              "battery",
              "processes",
              "sensors",
              "stress",
              "history",
              "reports",
              "events",
              "settings",
              "about")) {
        fx(
            () -> {
              main.go(page);
              main.root.applyCss();
              main.root.layout();
              assertFalse(main.content.getChildren().isEmpty(), page);
              assertHeader();
              assertNoDuplicateLogo();
              if (page.equals("about")) assertTrue(main.content.lookupAll(".pill").isEmpty());
            });
        Thread.sleep(200);
      }
      for (String design : List.of("pulse", "balance", "compact", "arcade")) {
        fx(
            () -> {
              main.go("settings");
              ((Button) main.content.lookup("#theme-" + design)).fire();
              main.go("dashboard");
              main.root.applyCss();
              main.root.layout();
              if (design.equals("compact")) {
                main.toggleMini();
                assertTrue(main.isMini());
              }
            });
        Thread.sleep(320);
        fx(
            () -> {
              main.go("reports");
              assertFalse(main.isMini());
            });
        Thread.sleep(450);
        fx(
            () -> {
              assertReportOptions();
              capture("report-" + design);
            });
      }
      assertTrue(errors.isEmpty(), errors.toString());
    } finally {
      fx(
          () -> {
            if (main != null) main.dispose();
            if (stage != null) stage.hide();
          });
      service.close();
      Platform.exit();
    }
  }

  private void assertNoDuplicateLogo() {
    var bar = (javafx.scene.layout.HBox) main.root.lookup(".topBar");
    assertNotNull(bar);
    assertTrue(
        bar.getChildren().stream().noneMatch(javafx.scene.image.ImageView.class::isInstance));
  }

  @SuppressWarnings("unchecked")
  private void assertReportOptions() {
    var level =
        (ComboBox<io.systempulse.report.Export.Detail>) main.content.lookup("#reportDetail");
    assertEquals(io.systempulse.report.Export.Detail.BRIEF, level.getValue());
    var format =
        (ComboBox<io.systempulse.report.Export.Format>) main.content.lookup("#reportFormat");
    assertEquals(4, format.getItems().size());
    assertEquals(Text.t("reportShort"), level.getConverter().toString(level.getValue()));
    assertNotNull(main.content.lookup("#reportTemperatures"));
    assertNotNull(main.content.lookup("#exportSystem"));
    level.getSelectionModel().select(io.systempulse.report.Export.Detail.FULL);
    assertEquals(Text.t("reportFull"), level.getConverter().toString(level.getValue()));
    assertEquals(Text.t("reportFullHint"), ((Label) main.content.lookup("#reportHint")).getText());
    main.root.applyCss();
    main.root.layout();
  }
}
