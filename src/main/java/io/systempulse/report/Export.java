package io.systempulse.report;

import com.google.gson.GsonBuilder;
import io.systempulse.dto.Snapshot;
import io.systempulse.stress.TestResult;
import io.systempulse.util.Text;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

public final class Export {
  public enum Detail {
    BRIEF,
    FULL
  }

  private final BriefReport brief;
  private final FullReport full;

  private Export(BriefReport brief, FullReport full) {
    this.brief = brief;
    this.full = full;
  }

  public static Export system(Snapshot s) {
    return system(s, Detail.BRIEF);
  }

  public static Export system(Snapshot s, Detail detail) {
    return detail == Detail.FULL
        ? new Export(BriefReport.system(s, Text.t("reportFull")), FullReport.system(s))
        : new Export(BriefReport.system(s), null);
  }

  public static Export test(TestResult result) {
    return test(result, Detail.BRIEF);
  }

  public static Export test(TestResult result, Detail detail) {
    return new Export(
        BriefReport.test(result), detail == Detail.FULL ? FullReport.test(result) : null);
  }

  public void write(Path path, Export.Format type) throws IOException {
    Path tmp =
        Files.createTempFile(path.toAbsolutePath().getParent(), ".SystemPulse-export-", ".tmp");

    try {
      switch (type) {
        case PDF:
          ReportPdf.write(this.brief, full, tmp);
          break;
        case CSV:
          this.csv(tmp);
          break;
        case JSON:
          Files.writeString(
              tmp,
              new GsonBuilder()
                  .serializeNulls()
                  .setPrettyPrinting()
                  .create()
                  .toJson(full == null ? brief : this));
          break;
        case HTML:
          this.html(tmp);
      }

      Files.move(tmp, path);
    } finally {
      Files.deleteIfExists(tmp);
    }
  }

  private static String quote(String text) {
    if (text.stripLeading().matches("(?s)^[=+@\\-].*")) {
      text = "'" + text;
    }

    return "\"" + text.replace("\"", "\"\"") + "\"";
  }

  private static void row(Writer out, String group, String metric, String value)
      throws IOException {
    out.write(quote(group) + "," + quote(metric) + "," + quote(value) + "\r\n");
  }

  private void csv(Path path) throws IOException {
    try (BufferedWriter out = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
      out.write(65279);
      row(out, Text.t("reportSection"), Text.t("reportMetric"), Text.t("reportValue"));
      row(out, this.brief.title(), Text.t("briefResult"), this.brief.headline());
      row(out, this.brief.title(), Text.t("briefWhy"), this.brief.advice());

      for (BriefReport.Temperature temp : this.brief.temperatures()) {
        row(
            out,
            this.brief.test() ? Text.t("peakLimit") : Text.t("briefNow"),
            temp.name(),
            temp.comparison()
                + (this.brief.test() && temp.peakC() != null ? " · " + temp.status() : ""));
      }

      row(
          out,
          this.brief.title(),
          Text.t(this.brief.test() ? "startTime" : "time"),
          this.brief.date());

      for (BriefReport.Item item : this.brief.details()) {
        row(out, Text.t("briefSummary"), item.name(), item.value());
      }
      if (full != null) {
        for (var item : full.rows()) row(out, item.group(), item.name(), item.value());
        if (full.test() != null) {
          for (var sample : full.test().samples()) {
            String at = Text.time(sample.time(), "dd.MM.yyyy HH:mm:ss.SSS");
            for (var entry : sample.values().entrySet()) {
              if (entry.getValue() != null)
                row(
                    out,
                    at,
                    ReportMetric.of(entry.getKey()).title(),
                    Double.toString(entry.getValue()));
            }
          }
        }
      }
    }
  }

  private static String esc(String s) {
    return s.replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&#39;");
  }

  private void html(Path file) throws IOException {
    StringBuilder h =
        new StringBuilder(
            "<!doctype html><html lang=\""
                + (Text.t("cpu").equals("Processor") ? "en" : "ru")
                + "\"><meta charset=utf-8><meta name=viewport"
                + " content=\"width=device-width,initial-scale=1\"><title>SystemPulse · "
                + esc(this.brief.headline())
                + "</title>");
    h.append(
        "<style>\n"
            + "*{box-sizing:border-box}body{margin:0;color:#182a42;background:#f3f6fa;font:15px/1.45"
            + " 'Segoe UI',system-ui,sans-serif}\n"
            + "main{max-width:820px;margin:3vw"
            + " auto;padding:clamp(14px,4vw,36px);background:white;border:1px solid"
            + " #dfe5ec;border-radius:16px}\n"
            + "header,footer{display:flex;justify-content:space-between;flex-wrap:wrap;gap:6px;color:#51627a;font-size:13px}\n"
            + "header b{color:#1e426e}section{margin:22px"
            + " 0;border-radius:8px;background:var(--pale);border-left:4px solid"
            + " var(--ink);padding:16px 18px}\n"
            + ".positive{--ink:#076547;--pale:#eaf8f1}.bad{--ink:#ac2534;--pale:#fff0f1}.warn{--ink:#955500;--pale:#fff6e2}.neutral{--ink:#415674;--pale:#eff4fa}\n"
            + "h1{font-size:clamp(19px,3vw,26px);margin:0 0"
            + " 4px;color:var(--ink)}table{width:100%;border-spacing:0;border-collapse:collapse;table-layout:fixed;margin:14px"
            + " 0 24px}\n"
            + "th,td{font-weight:400;text-align:left;border-bottom:1px solid #e4e9ef;padding:11px"
            + " 8px;overflow-wrap:anywhere}\n"
            + "thead th{background:#f2f5fa;color:#4d5e75;font-size:.9em}\n"
            + ".temps :is(td,th):not(:first-child){text-align:right}.temps"
            + " td:last-child{color:var(--ink);font-weight:600}\n"
            + ".temps th:first-child{width:38%}.temps th:nth-child(4){width:27%}\n"
            + ".data th{width:30%;color:#52657e}.data td{font-weight:500;white-space:pre-wrap}\n"
            + "@media(max-width:540px){main{margin:0;border:none;border-radius:0}body{font-size:12px}th,td{padding:9px"
            + " 3px}.temps th:first-child{width:32%}.temps th:nth-child(4){width:30%}}\n"
            + "@media"
            + " print{body{background:white}main{border:none;margin:0;padding:0;max-width:none}tr,section{break-inside:avoid}}\n"
            + "</style><main><header><b>SystemPulse</b>\n");
    h.append("<span>")
        .append(esc(this.brief.title()))
        .append("</span><time>")
        .append(esc(this.brief.date()))
        .append("</time></header><section class='")
        .append(this.brief.tone())
        .append("'><h1>")
        .append(esc(this.brief.headline()))
        .append("</h1>")
        .append(esc(this.brief.advice()))
        .append("</section>");
    h.append("<table class=temps><thead><tr><th>")
        .append(Text.t("briefComponent"))
        .append("</th><th>")
        .append(Text.t(this.brief.test() ? "briefPeak" : "briefNow"))
        .append("</th>");
    if (this.brief.test()) {
      h.append("<th>")
          .append(Text.t("briefLimit"))
          .append("</th><th>")
          .append(Text.t("briefState"))
          .append("</th>");
    }

    h.append("</tr></thead><tbody>");

    for (BriefReport.Temperature temp : this.brief.temperatures()) {
      h.append("<tr class='")
          .append(temp.tone())
          .append("'><th scope=row>")
          .append(esc(temp.name()))
          .append("</th><td>")
          .append(temp.peakC() == null && !this.brief.test() ? Text.t("briefNone") : temp.value())
          .append("</td>");
      if (this.brief.test()) {
        h.append("<td>")
            .append(temp.limit())
            .append("</td><td>")
            .append(esc(temp.status()))
            .append("</td>");
      }

      h.append("</tr>");
    }

    h.append("</tbody></table><table class=data>");

    for (BriefReport.Item item : this.brief.details()) {
      h.append("<tr><th scope=row>")
          .append(esc(item.name()))
          .append("</th><td>")
          .append(esc(item.value()))
          .append("</td></tr>");
    }

    h.append("</table>");
    if (this.brief.test()) {
      h.append("<footer>").append(esc(Text.t("briefLimitsNote"))).append("</footer>");
    }

    if (full != null) {
      h.append("<h2>").append(Text.t("reportFull")).append("</h2>");
      String group = null;
      for (var row : full.rows()) {
        if (!row.group().equals(group)) {
          if (group != null) h.append("</table>");
          group = row.group();
          h.append("<h3>").append(esc(group)).append("</h3><table class=data>");
        }
        h.append("<tr><th scope=row>")
            .append(esc(row.name()))
            .append("</th><td>")
            .append(esc(row.value()))
            .append("</td></tr>");
      }
      if (group != null) h.append("</table>");
      for (var chart : full.charts()) {
        h.append("<figure style='margin:24px 0;break-inside:avoid'><figcaption>")
            .append(esc(chart.caption()))
            .append("</figcaption>")
            .append("<svg width='100%' viewBox='-4 -4 728 128' style='background:#f2f5fa'>")
            .append("<path d='M0 60H720 M0 120H720' stroke='#d7e1ed'/>")
            .append(
                "<polyline fill='none' stroke='#215f99' stroke-width='2' stroke-linecap='round'"
                    + " points='");
        for (var pt : chart.points()) {
          h.append(Math.round(720 * chart.x(pt)))
              .append(',')
              .append(Math.round(120 * (1 - chart.y(pt))))
              .append(' ');
        }
        h.append("'/>");
        if (chart.points().size() == 1)
          h.append("<circle cx='0' cy='")
              .append(Math.round(120 * (1 - chart.y(chart.points().getFirst()))))
              .append("' r='3'  fill='#215f99'/>");
        h.append("</svg></figure>");
      }
    }
    Files.writeString(file, h.append("</main></html>").toString());
  }

  public enum Format {
    PDF,
    CSV,
    JSON,
    HTML;
  }
}
