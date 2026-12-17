package net.errs.internal.reports;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Map;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.springframework.stereotype.Service;

/**
 * Report PDF generation: renders a {@link ReportService.ReportResult} as a
 * letter-size PDF with title, parameter line, header row, data rows and a
 * totals row. Uses the already-present PDFBox dependency (no new deps).
 *
 * <p>Layout: portrait for narrow reports (up to 8 columns, the legacy
 * directory width), landscape when there are more than 8. Header row
 * repeats on every page. Money columns are right-aligned; text columns
 * left-aligned.</p>
 */
@Service
public class ReportPdfService {

    private static final float MARGIN = 36f;
    private static final float TITLE_SIZE = 14f;
    private static final float META_SIZE = 9f;
    private static final float CELL_SIZE = 8f;
    private static final float ROW_HEIGHT = 14f;
    private static final float LINE_WIDTH = 0.5f;

    private final PDFont font =
            new PDType1Font(Standard14Fonts.FontName.HELVETICA);
    private final PDFont fontBold =
            new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD);
    private final PDFont fontItalic =
            new PDType1Font(Standard14Fonts.FontName.HELVETICA_OBLIQUE);

    /**
     * Render the result to PDF bytes (single copy).
     *
     * @param reportName display title
     * @param paramsLine parameter/date-range line shown under the title
     * @param result     the report result (rows + totals)
     * @param columns    column definitions (order defines column order)
     * @return PDF file bytes
     */
    public byte[] render(String reportName, String paramsLine,
                         ReportService.ReportResult result,
                         List<ReportService.Column> columns) {
        return render(reportName, paramsLine, result, columns, 1);
    }

    /**
     * Render the result to PDF bytes with N copies (legacy
     * frmCopysToPrint). Each copy re-renders the SAME result in the
     * same order — one execute() call, N render passes — and starts on
     * a fresh page, matching the browser print path (N report blocks
     * with page breaks). Copies beyond the first get a new PDF page;
     * within a copy the existing pagination (header repeat on page
     * breaks) is unchanged.
     *
     * @param copies number of copies (caller clamps via
     *               {@link ReportService#clampCopies}); &lt;1 treated as 1
     */
    public byte[] render(String reportName, String paramsLine,
                         ReportService.ReportResult result,
                         List<ReportService.Column> columns, int copies) {
        return render(reportName, paramsLine, result, columns, copies,
                null);
    }

    /** Same, with the legacy footer date (kb/16: date left,
     *  "Page X of Y" right); null omits the date side. */
    public byte[] render(String reportName, String paramsLine,
                         ReportService.ReportResult result,
                         List<ReportService.Column> columns, int copies,
                         String printedOn) {
        try (PDDocument doc = new PDDocument()) {
            // Legacy directories (e.g. rptCustomersSub, 8 narrow
            // columns) print portrait; wider lists go landscape.
            boolean landscape = columns.size() > 8;
            PDRectangle page = landscape
                    ? new PDRectangle(PDRectangle.LETTER.getHeight(),
                            PDRectangle.LETTER.getWidth())
                    : PDRectangle.LETTER;

            List<String> headers = columns.stream()
                    .map(ReportService.Column::label).toList();
            List<String> keys = columns.stream()
                    .map(ReportService.Column::key).toList();
            boolean[] money = new boolean[columns.size()];
            for (int i = 0; i < columns.size(); i++) {
                money[i] = "money".equals(columns.get(i).type());
            }

            float[] widths = measureColumns(result, keys, headers);
            float tableWidth = 0;
            for (float w : widths) {
                tableWidth += w;
            }
            float maxWidth = page.getWidth() - 2 * MARGIN;
            if (tableWidth > maxWidth && tableWidth > 0) {
                float scale = maxWidth / tableWidth;
                for (int i = 0; i < widths.length; i++) {
                    widths[i] *= scale;
                }
                tableWidth = maxWidth;
            }

            PageState state = new PageState(doc, page, headers, keys, money,
                    widths, tableWidth);
            int n = Math.min(5, Math.max(1, copies));
            for (int copy = 0; copy < n; copy++) {
                if (copy > 0) {
                    // copy boundary: fresh page, title again (no header
                    // repeat until writeTitle draws it)
                    state.cs.close();
                    state.cs = state.openPage();
                    state.y = page.getHeight() - MARGIN;
                }
                state.writeTitle(reportName, paramsLine);

                for (Map<String, Object> row : result.rows()) {
                    if (state.y < MARGIN + ROW_HEIGHT) {
                        state.newPage();
                    }
                    state.writeRow(row);
                }

                if (result.totals() != null && !result.totals().isEmpty()) {
                    if (state.y < MARGIN + 2 * ROW_HEIGHT) {
                        state.newPage();
                    }
                    state.writeTotals(result.totals(), keys, money);
                }
            }

            state.close();
            addFooters(doc, printedOn);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException("PDF generation failed", e);
        }
    }

    /**
     * Single-record legacy document (kb/16 rep_inv_print /
     * rep_est_print / rep_mechsheet): title with shop identity, right
     * doc meta, customer/vehicle info boxes, section grids with
     * italic underlined column headers, right totals block, signature
     * line and the dated footer — the PDF twin of the browser
     * document in print.html. Always portrait; every copy starts on a
     * fresh page like the browser's {@code .copy} blocks.
     */
    @SuppressWarnings("unchecked")
    public byte[] renderDocument(Map<String, Object> document,
                                 String printedOn, int copies) {
        try (PDDocument doc = new PDDocument()) {
            PDRectangle page = PDRectangle.LETTER;
            int n = Math.min(5, Math.max(1, copies));
            for (int copy = 0; copy < n; copy++) {
                PDPage cp = new PDPage(page);
                doc.addPage(cp);
                PDPageContentStream cs = new PDPageContentStream(doc, cp);
                float y = page.getHeight() - MARGIN;
                y = writeDocHead(cs, document, y, page.getWidth());
                y = writeDocInfo(cs, document, y, page.getWidth());
                for (Map<String, Object> sec
                        : (List<Map<String, Object>>) document
                                .get("sections")) {
                    List<Map<String, Object>> rows =
                            (List<Map<String, Object>>) sec.get("rows");
                    if (rows == null || rows.isEmpty()) {
                        continue;
                    }
                    if (y < MARGIN + 4 * ROW_HEIGHT) {
                        cs.close();
                        PDPage np = new PDPage(page);
                        doc.addPage(np);
                        cs = new PDPageContentStream(doc, np);
                        y = page.getHeight() - MARGIN;
                    }
                    y = writeDocSection(cs, sec, y, page.getWidth());
                }
                if (y < MARGIN + 4 * ROW_HEIGHT) {
                    cs.close();
                    PDPage np = new PDPage(page);
                    doc.addPage(np);
                    cs = new PDPageContentStream(doc, np);
                    y = page.getHeight() - MARGIN;
                }
                y = writeDocTotals(cs, document, y, page.getWidth());
                writeDocSignature(cs, document, y, page.getWidth());
                cs.close();
            }
            addFooters(doc, printedOn);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException("PDF generation failed", e);
        }
    }

    // -- document primitives (mirror print.html + errs-paper.css) ----

    @SuppressWarnings("unchecked")
    private float writeDocHead(PDPageContentStream cs,
                               Map<String, Object> document, float y,
                               float width) throws IOException {
        String title = str(document.get("title"));
        float titleSize = 16f;
        cs.beginText();
        cs.setFont(fontBold, titleSize);
        cs.newLineAtOffset(MARGIN, y - titleSize);
        cs.showText(escape(title));
        cs.endText();
        y -= titleSize + 4;
        Map<String, Object> shop =
                (Map<String, Object>) document.get("shop");
        if (shop != null) {
            y = docLine(cs, fontBold, META_SIZE,
                    str(shop.get("name")), MARGIN, y);
            y = docLine(cs, font, META_SIZE, shopAddr(shop, "address1"),
                    MARGIN, y);
            y = docLine(cs, font, META_SIZE, shopAddr(shop, "address2"),
                    MARGIN, y);
            y = docLine(cs, font, META_SIZE,
                    str(shop.get("city")) + " " + str(shop.get("region"))
                    + " " + str(shop.get("postal")), MARGIN, y);
            y = docLine(cs, font, META_SIZE, shopAddr(shop, "phone"),
                    MARGIN, y);
        }
        // right-hand doc meta: bold label + value
        y = docMetaLine(cs, str(document.get("docLabel")) + " "
                + str(document.get("docNumber")), width, y);
        y = docMetaLine(cs, str(document.get("docDateLabel")) + " "
                + str(document.get("docDate")), width, y);
        y = docMetaLine(cs, "Status: " + str(document.get("status")),
                width, y);
        // 2px rule under the header band (.doc-head border-bottom)
        y -= 4;
        cs.setLineWidth(LINE_WIDTH * 2);
        cs.moveTo(MARGIN, y);
        cs.lineTo(width - MARGIN, y);
        cs.stroke();
        cs.setLineWidth(LINE_WIDTH);
        return y - 8;
    }

    private static String shopAddr(Map<String, Object> shop,
                                   String key) {
        String v = str(shop.get(key));
        return v.isEmpty() ? null : v;
    }

    private float docLine(PDPageContentStream cs, PDFont font,
                          float size, String text, float x, float y)
            throws IOException {
        if (text == null || text.isBlank()) {
            return y;
        }
        cs.beginText();
        cs.setFont(font, size);
        cs.newLineAtOffset(x, y - size);
        cs.showText(escape(text));
        cs.endText();
        return y - size - 3;
    }

    private float docMetaLine(PDPageContentStream cs, String text,
                              float width, float y) throws IOException {
        if (text == null || text.isBlank()) {
            return y;
        }
        float tx = width - MARGIN - textWidth(font, text, META_SIZE);
        cs.beginText();
        cs.setFont(font, META_SIZE);
        cs.newLineAtOffset(tx, y - META_SIZE);
        cs.showText(escape(text));
        cs.endText();
        return y - META_SIZE - 3;
    }

    @SuppressWarnings("unchecked")
    private float writeDocInfo(PDPageContentStream cs,
                               Map<String, Object> document, float y,
                               float width) throws IOException {
        float gap = 0f;
        float boxW = (width - 2 * MARGIN - gap) / 2;
        float innerH = META_SIZE + 4;
        float lines = 1 + (isBlank(document.get("customerAddress"))
                ? 0 : 1);
        float boxH = Math.max(48f, (lines + 1) * innerH + 8);
        cs.setLineWidth(LINE_WIDTH);
        cs.addRect(MARGIN, y - boxH, boxW, boxH);
        cs.stroke();
        cs.addRect(MARGIN + boxW + gap, y - boxH, boxW, boxH);
        cs.stroke();
        float ly = y - 6 - META_SIZE;
        cs.beginText();
        cs.setFont(fontBold, META_SIZE);
        cs.newLineAtOffset(MARGIN + 6, ly);
        cs.showText("Customer");
        cs.endText();
        ly = docLine(cs, font, META_SIZE,
                str(document.get("customer")), MARGIN + 6, ly + 2);
        docLine(cs, font, META_SIZE,
                str(document.get("customerAddress")), MARGIN + 6, ly);
        cs.beginText();
        cs.setFont(fontBold, META_SIZE);
        cs.newLineAtOffset(MARGIN + boxW + gap + 6, y - 6 - META_SIZE);
        cs.showText("Vehicle");
        cs.endText();
        docLine(cs, font, META_SIZE, str(document.get("vehicle")),
                MARGIN + boxW + gap + 6, y - 6 - META_SIZE + 2);
        return y - boxH - 8;
    }

    @SuppressWarnings("unchecked")
    private float writeDocSection(PDPageContentStream cs,
                                  Map<String, Object> sec, float y,
                                  float width) throws IOException {
        List<Map<String, Object>> cols =
                (List<Map<String, Object>>) sec.get("columns");
        List<Map<String, Object>> rows =
                (List<Map<String, Object>>) sec.get("rows");
        float tableW = width - 2 * MARGIN;
        // measure columns like the list renderer (cap 220, scale down)
        float[] widths = new float[cols.size()];
        for (int c = 0; c < cols.size(); c++) {
            String key = str(cols.get(c).get("key"));
            float w = textWidth(fontItalic,
                    str(cols.get(c).get("label")), CELL_SIZE) + 8;
            for (Map<String, Object> row : rows) {
                float cw = textWidth(font,
                        str(row.get(key)), CELL_SIZE) + 8;
                if (cw > w) {
                    w = cw;
                }
            }
            widths[c] = Math.min(w, 220f);
        }
        float sum = 0;
        for (float w : widths) {
            sum += w;
        }
        if (sum > tableW && sum > 0) {
            float scale = tableW / sum;
            for (int c = 0; c < widths.length; c++) {
                widths[c] *= scale;
            }
            sum = tableW;
        }
        // band: shaded, bordered, bold (.doc-band)
        float bandH = META_SIZE + 8;
        cs.setNonStrokingColor(0.89f, 0.89f, 0.89f);
        cs.addRect(MARGIN, y - bandH, sum, bandH);
        cs.fill();
        cs.setNonStrokingColor(0f, 0f, 0f);
        cs.addRect(MARGIN, y - bandH, sum, bandH);
        cs.stroke();
        cs.beginText();
        cs.setFont(fontBold, META_SIZE + 1);
        cs.newLineAtOffset(MARGIN + 5, y - bandH + 3);
        cs.showText(escape(str(sec.get("title"))));
        cs.endText();
        y -= bandH;
        // header row: italic underlined (.doc-table th)
        cs.setLineWidth(LINE_WIDTH);
        cs.moveTo(MARGIN, y);
        cs.lineTo(MARGIN + sum, y);
        cs.stroke();
        float x = MARGIN;
        for (int c = 0; c < cols.size(); c++) {
            boolean num = Boolean.TRUE.equals(cols.get(c).get("num"));
            String label = str(cols.get(c).get("label"));
            float tx = num
                    ? x + widths[c] - 4 - textWidth(fontItalic, label,
                        CELL_SIZE)
                    : x + 4;
            cs.beginText();
            cs.setFont(fontItalic, CELL_SIZE);
            cs.newLineAtOffset(tx, y - CELL_SIZE - 4);
            cs.showText(escape(label));
            cs.endText();
            x += widths[c];
        }
        y -= CELL_SIZE + 8;
        cs.moveTo(MARGIN, y);
        cs.lineTo(MARGIN + sum, y);
        cs.stroke();
        // data rows
        for (Map<String, Object> row : rows) {
            if (y < MARGIN + 30) {
                break; // page guard: caller starts a fresh page
            }
            x = MARGIN;
            for (int c = 0; c < cols.size(); c++) {
                String key = str(cols.get(c).get("key"));
                boolean num =
                        Boolean.TRUE.equals(cols.get(c).get("num"));
                String text = str(row.get(key));
                float tx = num
                        ? x + widths[c] - 4
                                - textWidth(font, text, CELL_SIZE)
                        : x + 4;
                cs.beginText();
                cs.setFont(font, CELL_SIZE);
                cs.newLineAtOffset(tx, y - CELL_SIZE - 2);
                cs.showText(escape(text));
                cs.endText();
                x += widths[c];
            }
            y -= ROW_HEIGHT;
            cs.setStrokingColor(0.87f, 0.87f, 0.87f);
            cs.moveTo(MARGIN, y);
            cs.lineTo(MARGIN + sum, y);
            cs.stroke();
            cs.setStrokingColor(0f, 0f, 0f);
        }
        return y - 6;
    }

    @SuppressWarnings("unchecked")
    private float writeDocTotals(PDPageContentStream cs,
                                 Map<String, Object> document, float y,
                                 float width) throws IOException {
        List<Map<String, Object>> totals =
                (List<Map<String, Object>>) document.get("totals");
        if (totals == null || totals.isEmpty()) {
            return y;
        }
        // right-side block, 44% wide (.doc-total)
        float blockW = (width - 2 * MARGIN) * 0.44f;
        float x0 = width - MARGIN - blockW;
        for (int i = 0; i < totals.size(); i++) {
            Map<String, Object> t = totals.get(i);
            boolean last = i == totals.size() - 1;
            PDFont f = last ? fontBold : font;
            String label = str(t.get("label"));
            String value = str(t.get("value"));
            if (last) {
                cs.setLineWidth(LINE_WIDTH * 2);
                cs.moveTo(x0, y + 4);
                cs.lineTo(x0 + blockW, y + 4);
                cs.stroke();
                cs.setLineWidth(LINE_WIDTH);
            }
            cs.beginText();
            cs.setFont(f, CELL_SIZE);
            cs.newLineAtOffset(x0 + 6, y - CELL_SIZE);
            cs.showText(escape(label));
            cs.endText();
            cs.beginText();
            cs.setFont(f, CELL_SIZE);
            cs.newLineAtOffset(x0 + blockW - 6
                    - textWidth(f, value, CELL_SIZE), y - CELL_SIZE);
            cs.showText(escape(value));
            cs.endText();
            y -= CELL_SIZE + 6;
        }
        return y - 8;
    }

    private float writeDocSignature(PDPageContentStream cs,
                                    Map<String, Object> document,
                                    float y, float width)
            throws IOException {
        if (!Boolean.TRUE.equals(document.get("signature"))) {
            return y;
        }
        y -= 18;
        cs.beginText();
        cs.setFont(font, META_SIZE);
        cs.newLineAtOffset(MARGIN, y - META_SIZE);
        cs.showText("Signature:");
        cs.endText();
        float lineX = MARGIN + textWidth(font, "Signature:", META_SIZE)
                + 6;
        cs.moveTo(lineX, y);
        cs.lineTo(width - MARGIN, y);
        cs.stroke();
        return y;
    }

    private static boolean isBlank(Object v) {
        return v == null || v.toString().isBlank();
    }

    private static String str(Object v) {
        return v == null ? "" : v.toString();
    }

    private float[] measureColumns(ReportService.ReportResult result,
                                   List<String> keys, List<String> headers) {
        float[] widths = new float[keys.size()];
        for (int c = 0; c < keys.size(); c++) {
            float w = textWidth(fontBold, headers.get(c), CELL_SIZE) + 8;
            for (Map<String, Object> row : result.rows()) {
                Object v = row.get(keys.get(c));
                float cw = textWidth(font, v == null ? "" : v.toString(),
                        CELL_SIZE) + 8;
                if (cw > w) {
                    w = cw;
                }
            }
            widths[c] = Math.min(w, 220);
        }
        return widths;
    }

    private static float textWidth(PDFont font, String text, float size) {
        try {
            return font.getStringWidth(escape(text)) / 1000f * size;
        } catch (IOException e) {
            return text.length() * size * 0.5f;
        }
    }

    /** PDFBox escapes literal PDF syntax itself. Normalize control
     * characters that the single-line table renderer cannot display. */
    private static String escape(String text) {
        return text.replaceAll("[\\p{Cntrl}]", " ");
    }

    private void addFooters(PDDocument doc) throws IOException {
        addFooters(doc, null);
    }

    /** Footer rule with the legacy pair (kb/16): date left (italic,
     *  when given) and "Page X of Y" right. */
    private void addFooters(PDDocument doc, String leftLabel)
            throws IOException {
        int total = doc.getNumberOfPages();
        for (int i = 0; i < total; i++) {
            PDPage p = doc.getPage(i);
            String label = "Page " + (i + 1) + " of " + total;
            try (PDPageContentStream footer = new PDPageContentStream(doc, p,
                    PDPageContentStream.AppendMode.APPEND, true, true)) {
                float width = p.getMediaBox().getWidth();
                footer.setLineWidth(LINE_WIDTH);
                footer.moveTo(MARGIN, 27);
                footer.lineTo(width - MARGIN, 27);
                footer.stroke();
                footer.beginText();
                footer.setFont(font, META_SIZE);
                footer.newLineAtOffset(width - MARGIN
                        - textWidth(font, label, META_SIZE), 16);
                footer.showText(label);
                footer.endText();
                if (leftLabel != null && !leftLabel.isBlank()) {
                    footer.beginText();
                    footer.setFont(fontItalic, META_SIZE);
                    footer.newLineAtOffset(MARGIN, 16);
                    footer.showText(escape(leftLabel));
                    footer.endText();
                }
            }
        }
    }

    /** Mutable page/content-stream state for one PDF render. */
    private final class PageState {
        final PDDocument doc;
        final PDRectangle page;
        final List<String> headers;
        final List<String> keys;
        final boolean[] money;
        final float[] widths;
        final float tableWidth;
        PDPageContentStream cs;
        float y;

        PageState(PDDocument doc, PDRectangle page, List<String> headers,
                  List<String> keys, boolean[] money, float[] widths,
                  float tableWidth) throws IOException {
            this.doc = doc;
            this.page = page;
            this.headers = headers;
            this.keys = keys;
            this.money = money;
            this.widths = widths;
            this.tableWidth = tableWidth;
            this.cs = openPage();
            this.y = page.getHeight() - MARGIN;
        }

        PDPageContentStream openPage() throws IOException {
            PDPage p = new PDPage(page);
            doc.addPage(p);
            return new PDPageContentStream(doc, p);
        }

        void writeTitle(String reportName, String paramsLine)
                throws IOException {
            cs.beginText();
            cs.setFont(fontBold, TITLE_SIZE);
            cs.newLineAtOffset(MARGIN, y - TITLE_SIZE);
            cs.showText(escape(reportName));
            cs.endText();
            y -= TITLE_SIZE + 6;
            if (paramsLine != null && !paramsLine.isBlank()) {
                cs.beginText();
                cs.setFont(font, META_SIZE);
                cs.newLineAtOffset(MARGIN, y - META_SIZE);
                cs.showText(escape(paramsLine));
                cs.endText();
                y -= META_SIZE + 8;
            }
            drawHeaderRow();
            y -= ROW_HEIGHT;
        }

        void drawHeaderRow() throws IOException {
            float x = MARGIN;
            cs.setNonStrokingColor(0.85f, 0.85f, 0.85f);
            cs.addRect(MARGIN, y - ROW_HEIGHT + 3, tableWidth, ROW_HEIGHT);
            cs.fill();
            cs.setNonStrokingColor(0f, 0f, 0f);
            cs.setLineWidth(LINE_WIDTH);
            cs.addRect(MARGIN, y - ROW_HEIGHT + 3, tableWidth, ROW_HEIGHT);
            cs.stroke();
            for (int c = 0; c < headers.size(); c++) {
                cs.beginText();
                cs.setFont(fontBold, CELL_SIZE);
                cs.newLineAtOffset(x + 4, y - ROW_HEIGHT + 6);
                cs.showText(escape(headers.get(c)));
                cs.endText();
                x += widths[c];
            }
        }

        void writeRow(Map<String, Object> row) throws IOException {
            float x = MARGIN;
            for (int c = 0; c < keys.size(); c++) {
                Object v = row.get(keys.get(c));
                String text = v == null ? "" : v.toString();
                float tx = money[c]
                        ? x + widths[c] - 4
                                - textWidth(font, text, CELL_SIZE)
                        : x + 4;
                cs.beginText();
                cs.setFont(font, CELL_SIZE);
                cs.newLineAtOffset(tx, y - ROW_HEIGHT + 6);
                cs.showText(escape(text));
                cs.endText();
                x += widths[c];
            }
            y -= ROW_HEIGHT;
        }

        void writeTotals(Map<String, Object> totals, List<String> keys2,
                         boolean[] moneyCols) throws IOException {
            float x = MARGIN;
            cs.setLineWidth(LINE_WIDTH);
            cs.moveTo(MARGIN, y + 3);
            cs.lineTo(MARGIN + tableWidth, y + 3);
            cs.stroke();
            for (int c = 0; c < keys2.size(); c++) {
                Object v = totals.get(keys2.get(c));
                if (v == null) {
                    x += widths[c];
                    continue;
                }
                String text = v.toString();
                float tx = moneyCols[c]
                        ? x + widths[c] - 4
                                - textWidth(fontBold, text, CELL_SIZE)
                        : x + 4;
                cs.beginText();
                cs.setFont(fontBold, CELL_SIZE);
                cs.newLineAtOffset(tx, y - ROW_HEIGHT + 6);
                cs.showText(escape(text));
                cs.endText();
                x += widths[c];
            }
            y -= ROW_HEIGHT;
        }

        void newPage() throws IOException {
            cs.close();
            cs = openPage();
            y = page.getHeight() - MARGIN;
            drawHeaderRow();
            y -= ROW_HEIGHT;
        }

        void close() throws IOException {
            cs.close();
        }
    }
}