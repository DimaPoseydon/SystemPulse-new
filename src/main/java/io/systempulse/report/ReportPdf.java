package io.systempulse.report;

import io.systempulse.util.Text;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType0Font;

final class ReportPdf {
  private final PDDocument doc;
  private final PDFont font;
  private final BriefReport brief;
  private PDPageContentStream stream;
  private static final int TEXT = 1518403;
  private static final int MUTED = 5268603;
  private static final int LINE = 14739439;
  private float y;

  private ReportPdf(PDDocument doc, PDFont font, BriefReport r) {
    this.doc = doc;
    this.font = font;
    this.brief = r;
  }

  static void write(BriefReport r, FullReport full, Path path) throws IOException {
    try (PDDocument d = new PDDocument();
        InputStream in = ReportPdf.class.getResourceAsStream("/ui/DejaVuSans.ttf"); ) {
      ReportPdf w = new ReportPdf(d, PDType0Font.load(d, Objects.requireNonNull(in)), r);
      d.getDocumentInformation().setTitle("SystemPulse · " + r.headline());

      try {
        w.draw();
        if (full != null) w.append(full);
      } finally {
        if (w.stream != null) {
          w.stream.close();
        }
      }

      d.save(path.toFile());
    }
  }

  private int ink(String tone) {
    return switch (tone) {
      case "bad" -> 11281975;
      case "warn" -> 9851648;
      case "positive" -> 484679;
      default -> 5268603;
    };
  }

  private void color(int c) throws IOException {
    this.stream.setNonStrokingColor(
        (c >> 16) / 255.0F, (c >> 8 & 0xFF) / 255.0F, (c & 0xFF) / 255.0F);
  }

  private void box(float x, float top, float width, float height, int c) throws IOException {
    this.color(c);
    this.stream.addRect(x, top - height, width, height);
    this.stream.fill();
  }

  private String safe(String value) throws IOException {
    StringBuilder s = new StringBuilder();

    for (int cp : value.codePoints().toArray()) {
      String ch = Character.isISOControl(cp) ? " " : Character.toString(cp);

      try {
        this.font.getStringWidth(ch);
        s.append(ch);
      } catch (IllegalArgumentException ex) {
        s.append('?');
      }
    }

    return s.toString();
  }

  private float width(String s, float size) throws IOException {
    return this.font.getStringWidth(s) * size / 1000.0F;
  }

  private void put(String s, float x, float base, float size, int c, boolean right)
      throws IOException {
    this.color(c);
    this.stream.beginText();
    this.stream.setFont(this.font, size);
    this.stream.newLineAtOffset(right ? x - this.width(s, size) : x, base);
    this.stream.showText(s);
    this.stream.endText();
  }

  private List<String> wrap(String str, float size, float max) throws IOException {
    List<String> lines = new ArrayList<>();
    StringBuilder part = new StringBuilder();
    float n = 0.0F;

    for (int cp : this.safe(str).codePoints().toArray()) {
      String ch = Character.toString(cp);
      float add = this.width(ch, size);
      if (n + add > max) {
        int space = part.lastIndexOf(" ");
        if (space <= 0) {
          space = part.length();
        }

        lines.add(part.substring(0, space).stripTrailing());
        part = new StringBuilder(part.substring(space).stripLeading());
        n = this.width(part.toString(), size);
      }

      part.append(ch);
      n += add;
    }

    if (!part.isEmpty()) {
      lines.add(part.toString().strip());
    }

    return lines;
  }

  private void page() throws IOException {
    if (this.stream != null) {
      this.stream.close();
    }

    PDPage page = new PDPage(PDRectangle.A4);
    this.doc.addPage(page);
    this.stream = new PDPageContentStream(this.doc, page);
    this.put("SystemPulse", 38.0F, 792.0F, 14.0F, 2182524, false);
    this.put(this.brief.title(), 152.0F, 792.0F, 11.0F, 1518403, false);
    this.put(this.brief.date(), 557.0F, 792.0F, 10.0F, 5268603, true);
    this.box(38.0F, 779.0F, 519.0F, 1.0F, 14739439);
    this.y = 760.0F;
  }

  private void header() throws IOException {
    this.box(38.0F, this.y, 519.0F, 29.0F, 15791353);
    this.put(Text.t("briefComponent"), 48.0F, this.y - 18.0F, 10.0F, 5268603, false);
    if (this.brief.test()) {
      this.put(Text.t("briefPeak"), 310.0F, this.y - 18.0F, 10.0F, 5268603, true);
      this.put(Text.t("briefLimit"), 395.0F, this.y - 18.0F, 10.0F, 5268603, true);
      this.put(Text.t("briefState"), 547.0F, this.y - 18.0F, 10.0F, 5268603, true);
    } else {
      this.put(Text.t("briefNow"), 547.0F, this.y - 18.0F, 10.0F, 5268603, true);
    }

    this.y -= 29.0F;
  }

  private void append(FullReport full) throws IOException {
    page();
    put(Text.t("reportFull"), 38, y - 16, 15, TEXT, false);
    y -= 32;
    String group = null;
    for (var item : full.rows()) {
      var names = wrap(item.name(), 9.5f, 178);
      var values = wrap(item.value(), 10, 303);
      int count = Math.max(1, Math.max(names.size(), values.size()));
      boolean newGroup = !item.group().equals(group);
      if (y < 60 + (newGroup ? 30 : 0) + Math.min(620, count * 14)) {
        page();
        newGroup = true;
      }
      if (newGroup) {
        group = item.group();
        box(38, y, 519, 26, 0xf2f5fa);
        put(safe(group), 48, y - 17, 10.5f, 0x21447c, false);
        y -= 28;
      }
      for (int i = 0; i < count; i++) {
        if (y < 60) page();
        if (i < names.size()) put(names.get(i), 48, y - 14, 9.5f, MUTED, false);
        if (i < values.size()) put(values.get(i), 240, y - 14, 10, TEXT, false);
        y -= 14;
      }
      y -= 8;
      box(38, y, 519, 0.6f, LINE);
    }
    for (var chart : full.charts()) {
      if (y < 202) page();
      put(safe(chart.caption()), 38, y - 23, 10.5f, TEXT, false);
      y -= 35;
      box(38, y, 519, 102, 0xf2f5fa);
      box(38, y - 51, 519, 0.7f, LINE);
      box(38, y - 102, 519, 0.7f, LINE);
      stream.setStrokingColor(0.13f, 0.37f, 0.6f);
      stream.setLineWidth(1.25f);
      boolean first = true;
      for (var point : chart.points()) {
        float x = 40 + (float) (515 * chart.x(point));
        float v = y - 100 + (float) (98 * chart.y(point));
        if (chart.points().size() == 1) box(x - 2, v + 2, 4, 4, 0x215f99);
        else if (first) stream.moveTo(x, v);
        else stream.lineTo(x, v);
        first = false;
      }
      if (chart.points().size() > 1) stream.stroke();
      y -= 115;
    }
  }

  private void draw() throws IOException {
    this.page();
    List<String> lines = this.wrap(this.brief.advice(), 10.5F, 477.0F);
    float h = 53 + 15 * lines.size();

    this.box(
        38.0F,
        this.y,
        519.0F,
        h,
        switch (this.brief.tone()) {
          case "bad" -> 16773104;
          case "warn" -> 16774885;
          case "positive" -> 15399153;
          default -> 15725818;
        });
    int accent = this.ink(this.brief.tone());
    this.box(38.0F, this.y, 4.0F, h, accent);
    float size = 18.0F;

    while (size > 12.0F && this.width(this.brief.headline(), size) > 480.0F) {
      size -= 0.5F;
    }

    this.put(this.brief.headline(), 55.0F, this.y - 27.0F, size, accent, false);
    float dy = 48.0F;

    for (String line : lines) {
      this.put(line, 55.0F, this.y - dy, 10.5F, 1518403, false);
      dy += 15.0F;
    }

    this.y -= h + 21.0F;
    this.header();

    for (BriefReport.Temperature temp : this.brief.temperatures()) {
      if (this.y < 90.0F) {
        this.page();
        this.header();
      }

      this.put(temp.name(), 48.0F, this.y - 21.0F, 10.5F, 1518403, false);
      this.put(
          !this.brief.test() && temp.peakC() == null ? Text.t("briefNone") : temp.value(),
          this.brief.test() ? 310.0F : 547.0F,
          this.y - 21.0F,
          11.0F,
          1518403,
          true);
      if (this.brief.test()) {
        this.put(temp.limit(), 395.0F, this.y - 21.0F, 10.5F, 5268603, true);
        this.put(temp.status(), 547.0F, this.y - 21.0F, 10.0F, this.ink(temp.tone()), true);
      }

      this.y -= 34.0F;
      this.box(38.0F, this.y, 519.0F, 0.65F, 14739439);
    }

    this.y -= 22.0F;

    for (BriefReport.Item item : this.brief.details()) {
      List<String> parts = this.wrap(item.value(), 10.5F, 345.0F);
      if (this.y < 80 + Math.min(600, parts.size() * 15)) {
        this.page();
      }

      this.put(item.name(), 48.0F, this.y - 19.0F, 10.0F, 5268603, false);

      for (String part : parts) {
        if (this.y < 65.0F) {
          this.page();
        }

        this.put(part, 202.0F, this.y - 19.0F, 10.5F, 1518403, false);
        this.y -= 15.0F;
      }

      this.y -= 16.0F;
      this.box(38.0F, this.y, 519.0F, 0.65F, 14739439);
    }

    if (this.brief.test() && this.y > 65.0F) {
      this.put(Text.t("briefLimitsNote"), 38.0F, this.y - 26.0F, 9.0F, 5268603, false);
    }
  }
}
