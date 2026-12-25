package io.systempulse.report;

import static io.systempulse.util.Text.*;
import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonParser;
import io.systempulse.dto.Snapshot;
import io.systempulse.model.*;
import io.systempulse.stress.TestResult;
import java.nio.file.*;
import java.util.*;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ExportDetailTest {
  @TempDir Path temp;

  private String render(Export report, Export.Format type) throws Exception {
    var file = temp.resolve(UUID.randomUUID() + "." + type);
    report.write(file, type);
    if (type != Export.Format.PDF) return Files.readString(file);
    try (var document = Loader.loadPDF(file.toFile())) {
      return new PDFTextStripper().getText(document);
    }
  }

  @Test
  void bothLevelsAndSourcesInEachFormat() throws Exception {
    var example = ReportMetricTest.example();
    var facts =
        List.of(new Fact("cpu", "cpuModel", "TestCPU"), new Fact("net", "IP", "192.0.2.77"));
    var snap =
        new Snapshot(
            example.start(),
            Map.of("cpu.load", new Reading("cpu.load", "cpuLoad", "%", 21.0, "TestProvider", null)),
            facts,
            List.of());
    var test =
        new TestResult(
            example.plan(),
            example.start(),
            example.finish(),
            "manual",
            List.of("DiagnosticMessage"),
            facts,
            example.samples(),
            example.temperatures());
    try {
      for (String lang : List.of("ru", "en")) {
        language(lang);
        for (var format : Export.Format.values()) {
          String briefTest = render(Export.test(test, Export.Detail.BRIEF), format);
          String fullTest = render(Export.test(test, Export.Detail.FULL), format);
          String briefSystem = render(Export.system(snap), format);
          String fullSystem = render(Export.system(snap, Export.Detail.FULL), format);
          for (String file : List.of(briefTest, fullTest, briefSystem, fullSystem)) {
            assertTrue(file.contains("TestCPU"), format.name());
            assertFalse(file.matches("(?s).*SystemPulse [0-9]+\\.[0-9]+.*"));
          }
          for (String file : List.of(briefTest, briefSystem)) {
            assertFalse(file.contains("192.0.2.77"));
            assertFalse(file.contains("DiagnosticMessage"));
            assertFalse(file.contains("TestProvider"));
            assertFalse(file.contains("samples"));
            assertFalse(file.contains("<svg"));
          }
          assertTrue(briefTest.contains(t("briefInterrupted")));
          assertTrue(fullTest.contains(t("briefInterrupted")));
          assertTrue(fullTest.contains("DiagnosticMessage"));
          assertTrue(fullTest.contains("192.0.2.77"));
          assertTrue(fullTest.contains(t("logSeconds")));
          assertTrue(fullSystem.contains("192.0.2.77"));
          assertTrue(fullSystem.contains("TestProvider"));
          if (format == Export.Format.HTML) assertTrue(fullTest.contains("<svg"));
          if (format == Export.Format.JSON) {
            var json = JsonParser.parseString(fullTest).getAsJsonObject();
            assertEquals(
                2,
                json.getAsJsonObject("full")
                    .getAsJsonObject("test")
                    .getAsJsonArray("samples")
                    .size());
            assertTrue(JsonParser.parseString(briefTest).getAsJsonObject().has("headline"));
            assertFalse(fullSystem.contains("processes"));
          }
          if (format == Export.Format.CSV) assertTrue(fullTest.contains("405.0"));
        }
      }
    } finally {
      language("ru");
    }
  }

  @Test
  void noOverwriteOrTemporaryFileLeak() throws Exception {
    var file = temp.resolve("keep.csv");
    Files.writeString(file, "original");
    assertThrows(
        FileAlreadyExistsException.class,
        () -> Export.system(Snapshot.empty(), Export.Detail.FULL).write(file, Export.Format.CSV));
    assertEquals("original", Files.readString(file));
    try (var files = Files.list(temp)) {
      assertEquals(1, files.count());
    }
  }

  @Test
  void heatAndMissingSamplesKeepTheSameVerdict() throws Exception {
    var r = ReportMetricTest.example();
    var hot =
        new TestResult(
            r.plan(),
            r.start(),
            r.finish(),
            "heat",
            List.of(),
            List.of(),
            List.of(),
            Map.of("cpu.temp", new TestResult.Summary(40, 70, 89)));
    for (var level : Export.Detail.values()) {
      String text = render(Export.test(hot, level), Export.Format.PDF);
      assertTrue(text.contains(t("briefHotCpu")));
      assertTrue(text.contains("89 °C"));
    }
  }
}
