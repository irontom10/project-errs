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
            addFooters(doc);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException("PDF generation failed", e);
        }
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