package net.errs.internal.system;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.errs.engine.ErrsException;
import net.errs.internal.system.InterchangeExportService.ExportTx;

/**
 * QuickBooks Integ (.iif) writer for the frmQBExport equivalent
 * (kb/07-vm-lab.md:1035-1060, live-verified QBExport.iif):
 *
 * <pre>
 * !TRNS    TRNSID TRNSTYPE DATE ACCNT NAME CLASS AMOUNT DOCNUM MEMO
 *          CLEAR TOPRINT NAMEISTAXABLE ADDR1..ADDR5 DUEDATE TERMS
 *          OTHER1 OTHER2 PAID
 * !SPL     SPLID  TRNSTYPE DATE ACCNT NAME CLASS AMOUNT DOCNUM MEMO
 *          ...same tail...
 * !ENDTRNS
 * TRNS     &lt;22 values&gt;   one GENERAL JOURNAL transaction per WO
 * SPL      &lt;22 values&gt;
 * ENDTRNS
 * </pre>
 *
 * <p>Header rows carry the kb/07 field map verbatim; data rows start
 * with the row-type keyword followed by one value per header field
 * (TRNSID/SPLID are sequential). TRNS line: AMOUNT = +WOTotal (the Dr
 * side), DOCNUM = WO#, MEMO = "WO # &lt;WO&gt;  &lt;Customer&gt;  &lt;Lic#&gt;",
 * NAME = customer, DATE = export date (legacy: "DATE = today"). SPL
 * lines: the close-out GL credit side grouped for QB — parts (margin +
 * cost combined = the parts revenue line), labor, sublet, shop — and
 * the tax line NAME "State Board of Equalization" (0.00 for
 * tax-exempt WOs). COGS/inventory cancel inside the combined parts
 * line (legacy shape). A discount (debit-side contra) is a positive
 * balancing SPL row, so every transaction sums to zero.</p>
 *
 * <p>Text fields are double-quoted (internal quotes doubled); numbers
 * plain; CRLF line endings (classic Integ). The legacy file itself is
 * not in the corpus (the exfiltrated copy is lost), so the byte
 * layout follows the kb/07 field map; the balanced per-transaction
 * invariant is proven by InterchangeExportTest.</p>
 */
final class QbIif {

    private static final DateTimeFormatter DATE =
            DateTimeFormatter.ofPattern("MM/dd/yy", Locale.US);

    /** The kb/07 field map (TRNSID/SPLID first, per row type). */
    private static final String[] TAIL_FIELDS = {
            "TRNSTYPE", "DATE", "ACCNT", "NAME", "CLASS", "AMOUNT",
            "DOCNUM", "MEMO", "CLEAR", "TOPRINT", "NAMEISTAXABLE",
            "ADDR1", "ADDR2", "ADDR3", "ADDR4", "ADDR5", "DUEDATE",
            "TERMS", "OTHER1", "OTHER2", "PAID"};

    private QbIif() {}

    /** One parsed transaction: the TRNS row, its SPL rows and the
     *  zero-sum total (the TRNS amount plus every SPL amount). */
    record Tx(long trnsId, Row trns, List<Row> splits, BigDecimal total) {}

    /** One decoded data row. Fields are resolved through the file's
     *  OWN header field map, so reordered or minimal headers decode
     *  by field name; absent fields decode empty. */
    record Row(String keyword, String trnsType, LocalDate date,
               String account, String name, BigDecimal amount,
               String docNum, String memo) {}

    static String write(List<ExportTx> txs, Map<String, String> labels,
                        LocalDate exportDate) {
        StringBuilder sb = new StringBuilder();
        sb.append(header("!TRNS", "TRNSID", TAIL_FIELDS)).append("\r\n");
        sb.append(header("!SPL", "SPLID", TAIL_FIELDS)).append("\r\n");
        sb.append("!ENDTRNS\r\n");
        String date = DATE.format(exportDate);
        long trnsId = 0;
        for (ExportTx tx : txs) {
            trnsId++;
            // TRNS: the debit side (+WO total), legacy NAME=customer.
            line(sb, "TRNS", String.valueOf(trnsId), date,
                    labels.getOrDefault(tx.drSlot(), tx.drSlot()),
                    tx.customerName(),
                    InterchangeExportService.money(tx.total()),
                    tx.woNumber(), memo(tx));
            // SPL: the credit side grouped for QB (negative credits).
            long splId = 0;
            splId = split(sb, ++splId, "parts", tx.parts(), tx, labels,
                    date, "");
            splId = split(sb, ++splId, "labor", tx.labor(), tx, labels,
                    date, "");
            splId = split(sb, ++splId, "sublet", tx.sublet(), tx, labels,
                    date, "");
            splId = split(sb, ++splId, "shop", tx.shopSupplies(), tx,
                    labels, date, "");
            // Tax: always emitted, 0.00 for tax-exempt WOs (legacy).
            split(sb, ++splId, "tax", tx.tax(), tx, labels, date,
                    InterchangeExportService.TAX_LINE_NAME);
            // Discount: debit-side contra in the engine journal, so
            // the balancing SPL row stays POSITIVE (a negated row
            // would break the per-transaction zero sum).
            if (tx.discount().signum() != 0) {
                line(sb, "SPL", String.valueOf(++splId), date,
                        labels.getOrDefault("discount", "discount"), "",
                        InterchangeExportService.money(tx.discount()),
                        tx.woNumber(), "");
            }
            sb.append("ENDTRNS\r\n");
        }
        return sb.toString();
    }

    /**
     * Parse an .iif file — the frmImportFromQB (kb/15) counterpart of
     * {@link #write}. Every row decodes through the file's OWN header
     * field map (reordered/minimal headers work); quoted fields keep
     * tabs and doubled quotes. Enforces the writer's per-transaction
     * invariant: TRNS + SPL amounts sum to zero (non-zero), so a file
     * either parses completely or throws ErrsException.Validation
     * carrying "line N" plus the reason — never a partial list.
     */
    static List<Tx> read(byte[] bytes) {
        String text = new String(bytes, StandardCharsets.UTF_8);
        if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
            text = text.substring(1);
        }
        String[] lines = text.split("\r\n|\n|\r", -1);
        Map<String, Integer> trnsMap = null;
        Map<String, Integer> splMap = null;
        int trnsHeaderLine = 0;
        int splHeaderLine = 0;
        boolean endtrnsHeader = false;
        List<Tx> txs = new ArrayList<>();
        Row openTrns = null;
        int openTrnsLine = 0;
        long openTrnsId = 0;
        List<Row> openSplits = new ArrayList<>();
        long seq = 0;

        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            int lineNo = i + 1;
            if (line.isBlank()) {
                continue;
            }
            if (line.charAt(0) == '!') {
                if (openTrns != null) {
                    throw bad(lineNo, "header row inside an unterminated "
                            + "transaction (expected ENDTRNS first)");
                }
                String[] h = line.split("\t", -1);
                String kw = h[0].toUpperCase(Locale.US);
                if ("!TRNS".equals(kw)) {
                    if (trnsMap != null) {
                        throw bad(lineNo, "duplicate !TRNS header");
                    }
                    trnsMap = fieldMap(h, lineNo);
                    trnsHeaderLine = lineNo;
                } else if ("!SPL".equals(kw)) {
                    if (splMap != null) {
                        throw bad(lineNo, "duplicate !SPL header");
                    }
                    splMap = fieldMap(h, lineNo);
                    splHeaderLine = lineNo;
                } else if ("!ENDTRNS".equals(kw)) {
                    if (trnsMap == null || splMap == null) {
                        throw bad(lineNo, "!ENDTRNS header before the "
                                + "!TRNS/!SPL headers");
                    }
                    requireFields(trnsMap, "!TRNS", trnsHeaderLine);
                    requireFields(splMap, "!SPL", splHeaderLine);
                    endtrnsHeader = true;
                } else {
                    throw bad(lineNo, "unknown header '" + h[0] + "'");
                }
                continue;
            }
            if (trnsMap == null || splMap == null || !endtrnsHeader) {
                throw bad(lineNo, "data row before the complete "
                        + "!TRNS/!SPL/!ENDTRNS header block");
            }
            List<String> f = splitFields(line, lineNo);
            String kw = f.get(0).toUpperCase(Locale.US);
            if ("TRNS".equals(kw)) {
                requireColumns(f, trnsMap.size() + 1, lineNo, "TRNS");
                if (openTrns != null) {
                    throw bad(lineNo, "expected ENDTRNS before the next TRNS");
                }
                openTrns = decode(f, trnsMap, "TRNS", lineNo);
                openTrnsLine = lineNo;
                openTrnsId = idOf(f, trnsMap, lineNo, ++seq);
                openSplits = new ArrayList<>();
            } else if ("SPL".equals(kw)) {
                requireColumns(f, splMap.size() + 1, lineNo, "SPL");
                if (openTrns == null) {
                    throw bad(lineNo, "SPL row outside a transaction "
                            + "(no open TRNS row)");
                }
                openSplits.add(decode(f, splMap, "SPL", lineNo));
            } else if ("ENDTRNS".equals(kw)) {
                if (openTrns == null) {
                    throw bad(lineNo, "ENDTRNS without a TRNS row");
                }
                txs.add(close(openTrns, openTrnsLine, openTrnsId, openSplits));
                openTrns = null;
                openSplits = new ArrayList<>();
            } else {
                throw bad(lineNo, "unknown row keyword '" + f.get(0) + "'");
            }
        }
        if (openTrns != null) {
            throw bad(openTrnsLine, "unterminated transaction: the TRNS row "
                    + "was never closed by ENDTRNS");
        }
        if (trnsMap == null || splMap == null) {
            throw bad(1, "empty IIF file: no !TRNS/!SPL header rows");
        }
        if (!endtrnsHeader) {
            throw bad(1, "missing !ENDTRNS header row");
        }
        return txs;
    }

    /** Header row: field name (uppercased) -> column index. */
    private static Map<String, Integer> fieldMap(String[] h, int lineNo) {
        Map<String, Integer> m = new HashMap<>();
        for (int i = 1; i < h.length; i++) {
            String name = h[i].trim().toUpperCase(Locale.US);
            if (name.isEmpty()) {
                throw bad(lineNo, "empty header field name");
            }
            if (m.put(name, i) != null) {
                throw bad(lineNo, "duplicate header field " + name);
            }
        }
        return m;
    }

    /** The map must be able to locate the account, date and amount. */
    private static void requireFields(Map<String, Integer> map,
                                      String header, int lineNo) {
        for (String field : new String[] {"ACCNT", "DATE", "AMOUNT"}) {
            if (!map.containsKey(field)) {
                throw bad(lineNo, header + " header is missing required "
                        + "field " + field);
            }
        }
    }

    private static void requireColumns(List<String> f, int expected,
                                       int lineNo, String keyword) {
        if (f.size() != expected) {
            throw bad(lineNo, keyword + " row has " + f.size()
                    + " columns; expected " + expected);
        }
    }

    private static Row decode(List<String> f, Map<String, Integer> map,
                              String keyword, int lineNo) {
        return new Row(keyword,
                field(f, map, "TRNSTYPE"),
                parseDate(field(f, map, "DATE"), lineNo),
                field(f, map, "ACCNT"),
                field(f, map, "NAME"),
                parseAmount(field(f, map, "AMOUNT"), lineNo),
                field(f, map, "DOCNUM"),
                field(f, map, "MEMO"));
    }

    private static String field(List<String> f, Map<String, Integer> map,
                                String name) {
        Integer idx = map.get(name);
        if (idx == null || idx >= f.size()) {
            return "";
        }
        return f.get(idx);
    }

    private static long idOf(List<String> f, Map<String, Integer> map,
                             int lineNo, long fallback) {
        Integer idx = map.get("TRNSID");
        if (idx == null || idx >= f.size()) {
            return fallback;
        }
        String raw = f.get(idx).trim();
        if (raw.isEmpty()) {
            return fallback;
        }
        try {
            return Long.parseLong(raw);
        } catch (NumberFormatException e) {
            throw bad(lineNo, "invalid TRNSID '" + raw + "'");
        }
    }

    private static LocalDate parseDate(String raw, int lineNo) {
        try {
            return LocalDate.parse(raw, DATE);
        } catch (DateTimeParseException e) {
            throw bad(lineNo, "invalid DATE '" + raw
                    + "' (expected MM/dd/yy)");
        }
    }

    private static BigDecimal parseAmount(String raw, int lineNo) {
        BigDecimal amount;
        try {
            amount = new BigDecimal(raw.trim());
        } catch (NumberFormatException e) {
            throw bad(lineNo, "invalid AMOUNT '" + raw + "'");
        }
        if (amount.scale() > 2) {
            throw bad(lineNo, "AMOUNT '" + raw + "' has more than 2 "
                    + "decimal places");
        }
        return amount;
    }

    /** Close one transaction: enforce the writer's zero-sum invariant. */
    private static Tx close(Row trns, int trnsLine, long trnsId,
                            List<Row> splits) {
        BigDecimal total = trns.amount();
        boolean anyNonZero = trns.amount().signum() != 0;
        for (Row s : splits) {
            total = total.add(s.amount());
            if (s.amount().signum() != 0) {
                anyNonZero = true;
            }
        }
        if (total.signum() != 0) {
            throw bad(trnsLine, "unbalanced transaction " + trnsId
                    + ": residual " + total.setScale(2).toPlainString());
        }
        if (!anyNonZero) {
            throw bad(trnsLine, "transaction " + trnsId + " is all-zero; "
                    + "amounts must be non-zero");
        }
        return new Tx(trnsId, trns, List.copyOf(splits), total);
    }

    /**
     * Tab-split one data row. A field opens with a quote at its start;
     * inside, "" is a literal quote and the closing quote must sit
     * immediately before a tab or end of line — so tabs inside quoted
     * fields are data. A field that never closes is an error.
     */
    private static List<String> splitFields(String line, int lineNo) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean quoted = false;
        int i = 0;
        while (i < line.length()) {
            char c = line.charAt(i);
            if (quoted) {
                if (c == '"') {
                    if (i + 1 < line.length() && line.charAt(i + 1) == '"') {
                        cur.append('"');
                        i += 2;
                    } else if (i + 1 == line.length()
                            || line.charAt(i + 1) == '\t') {
                        quoted = false;
                        i++;
                    } else {
                        cur.append(c);
                        i++;
                    }
                } else {
                    cur.append(c);
                    i++;
                }
                continue;
            }
            if (c == '"' && cur.length() == 0) {
                quoted = true;
                i++;
            } else if (c == '\t') {
                out.add(cur.toString());
                cur.setLength(0);
                i++;
            } else {
                cur.append(c);
                i++;
            }
        }
        if (quoted) {
            throw bad(lineNo, "unterminated quoted field");
        }
        out.add(cur.toString());
        return out;
    }

    private static ErrsException.Validation bad(int lineNo, String msg) {
        return new ErrsException.Validation(
                "IIF line " + lineNo + ": " + msg);
    }

    private static String header(String keyword, String idField,
                                 String[] tail) {
        StringBuilder sb = new StringBuilder(keyword).append('\t')
                .append(idField);
        for (String f : tail) sb.append('\t').append(f);
        return sb.toString();
    }

    /** One keyword row: id + the 21 tail fields ("" when unused). */
    private static long split(StringBuilder sb, long id, String slot,
                              java.math.BigDecimal amount, ExportTx tx,
                              Map<String, String> labels, String date,
                              String name) {
        line(sb, "SPL", String.valueOf(id), date,
                labels.getOrDefault(slot, slot),
                name.isEmpty() ? "" : name,
                InterchangeExportService.money(amount.negate()),
                tx.woNumber(), "");
        return id;
    }

    private static void line(StringBuilder sb, String keyword, String id,
                             String date, String account, String name,
                             String amount, String docNum, String memo) {
        sb.append(keyword)
                .append('\t').append(q(id))
                .append('\t').append(q("GENERAL JOURNAL"))
                .append('\t').append(q(date))
                .append('\t').append(q(account))
                .append('\t').append(q(name))
                .append('\t').append(q(""))          // CLASS
                .append('\t').append(amount)
                .append('\t').append(q(docNum))
                .append('\t').append(q(memo))
                .append('\t').append(q("")).append('\t').append(q(""))  // CLEAR, TOPRINT
                .append('\t').append(q("")).append('\t').append(q(""))  // NAMEISTAXABLE, ADDR1
                .append('\t').append(q("")).append('\t').append(q(""))  // ADDR2, ADDR3
                .append('\t').append(q("")).append('\t').append(q(""))  // ADDR4, ADDR5
                .append('\t').append(q("")).append('\t').append(q(""))  // DUEDATE, TERMS
                .append('\t').append(q("")).append('\t').append(q(""))  // OTHER1, OTHER2
                .append('\t').append(q(""))          // PAID
                .append("\r\n");
    }

    /** Legacy MEMO shape: "WO # <WO>  <Customer>  <Lic#>". */
    static String memo(ExportTx tx) {
        StringBuilder sb = new StringBuilder("WO # ")
                .append(tx.woNumber());
        String customer = InterchangeExportService.text(tx.customerName());
        if (!customer.isEmpty()) sb.append("  ").append(customer);
        String lic = InterchangeExportService.text(tx.licensePlate());
        if (!lic.isEmpty()) sb.append("  ").append(lic);
        return sb.toString();
    }

    private static String q(String s) {
        return '"' + InterchangeExportService.text(s)
                .replace("\"", "\"\"") + '"';
    }
}