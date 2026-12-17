package net.errs.internal.system;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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