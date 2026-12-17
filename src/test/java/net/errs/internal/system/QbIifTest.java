package net.errs.internal.system;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.errs.engine.ErrsException;
import org.junit.jupiter.api.Test;

/**
 * frmImportFromQB (kb/15) — the QbIif.read parser contract: the reader
 * must round-trip the QbIif.write output field-for-field, decode via
 * the file's own header field map, and reject imbalanced or malformed
 * files with a precise error (line number + reason). Never partial:
 * read() either returns the full transaction list or throws.
 */
class QbIifTest {

    private static BigDecimal d(String v) { return new BigDecimal(v); }

    private static Map<String, String> labels() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("ar", "Accounts Receivable");
        m.put("checking", "Checking");
        m.put("labor", "Labor Income");
        m.put("parts", "Parts Income");
        m.put("sublet", "Sublet Income");
        m.put("shop", "Shop Income");
        m.put("tax", "Sales Tax Payable");
        m.put("discount", "Discounts");
        m.put("other", "Other Income");
        return m;
    }

    private static InterchangeExportService.ExportTx tx(
            long id, String wo, String customer, String plate, String total,
            String drSlot, String labor, String parts, String sublet,
            String shop, String tax, String discount) {
        return new InterchangeExportService.ExportTx(id, wo,
                LocalDate.of(2026, 12, 1), customer, plate, d(total),
                drSlot, d(labor), d(parts), d(sublet), d(shop), d(tax),
                d(discount));
    }

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    /** Full writer-shaped fixture: one debit-AR transaction with a
     *  discount and taxable parts, one debit-checking labor-only
     *  transaction with an embedded quote in the customer name. */
    private static final List<InterchangeExportService.ExportTx> FIXTURE =
            List.of(
                tx(1, "QBX-1", "Alice Auto", "ABC-1234", "153.63", "ar",
                        "100.00", "50.00", "0", "0", "13.63", "10.00"),
                tx(2, "QBX-2", "Bob's \"Garage\"", "XYZ-9", "81.00",
                        "checking", "81.00", "0", "0", "0", "0", "0"));

    // ---- round trip ---------------------------------------------------

    @Test
    void roundTripWriteReadPreservesEveryField() {
        String body = QbIif.write(FIXTURE, labels(),
                LocalDate.of(2026, 12, 17));
        List<QbIif.Tx> parsed = QbIif.read(bytes(body));

        assertEquals(2, parsed.size());
        QbIif.Tx t1 = parsed.getFirst();
        assertEquals(1, t1.trnsId());
        assertEquals("TRNS", t1.trns().keyword());
        assertEquals(LocalDate.of(2026, 12, 17), t1.trns().date());
        assertEquals("GENERAL JOURNAL", t1.trns().trnsType());
        assertEquals("Accounts Receivable", t1.trns().account());
        assertEquals("Alice Auto", t1.trns().name());
        assertEquals(0, d("153.63").compareTo(t1.trns().amount()));
        assertEquals("QBX-1", t1.trns().docNum());
        assertEquals("WO # QBX-1  Alice Auto  ABC-1234", t1.trns().memo());

        // SPL order per the writer: parts, labor, sublet, shop, tax,
        // then the positive discount balancing row.
        assertEquals(List.of("Parts Income", "Labor Income",
                "Sublet Income", "Shop Income", "Sales Tax Payable",
                "Discounts"),
                t1.splits().stream().map(QbIif.Row::account).toList());
        assertEquals(0, d("-50.00").compareTo(t1.splits().get(0).amount()));
        assertEquals(0, d("-100.00").compareTo(t1.splits().get(1).amount()));
        assertEquals(0, d("0.00").compareTo(t1.splits().get(2).amount()),
                "unused group rows are written at 0.00");
        assertEquals(0, d("-13.63").compareTo(t1.splits().get(4).amount()));
        assertEquals(0, d("10.00").compareTo(t1.splits().get(5).amount()),
                "the discount balancing SPL row stays positive");
        assertEquals(InterchangeExportService.TAX_LINE_NAME,
                t1.splits().get(4).name(), "legacy tax line name");

        QbIif.Tx t2 = parsed.get(1);
        assertEquals(2, t2.trnsId());
        assertEquals("Checking", t2.trns().account());
        assertEquals("Bob's \"Garage\"", t2.trns().name(),
                "doubled quotes round-trip");
        assertEquals(0, d("81.00").compareTo(t2.trns().amount()));
        assertEquals(5, t2.splits().size(), "no discount row at 0.00");
        assertEquals(0, d("-81.00").compareTo(t2.splits().get(1).amount()));

        // The per-transaction zero-sum invariant survives the round trip.
        for (QbIif.Tx t : parsed) {
            assertEquals(0, BigDecimal.ZERO.compareTo(t.total()),
                    "transaction " + t.trnsId() + " must sum to zero");
        }
    }

    @Test
    void headerOnlyFileParsesToNoTransactions() {
        String body = QbIif.write(List.of(), labels(),
                LocalDate.of(2026, 12, 17));
        assertTrue(QbIif.read(bytes(body)).isEmpty(),
                "the writer's empty export is structurally valid");
    }

    @Test
    void reorderedAndMinimalHeaderMapDecodes() {
        // Real QuickBooks files may reorder the field map; the reader
        // decodes by the file's OWN header, not by fixed positions.
        String body = String.join("\r\n",
                "!TRNS\tTRNSID\tAMOUNT\tDATE\tACCNT\tDOCNUM",
                "!SPL\tSPLID\tACCNT\tAMOUNT\tDATE",
                "!ENDTRNS",
                "TRNS\t1\t100.00\t12/01/26\tAccounts Receivable\tQBX-9",
                "SPL\t1\tLabor Income\t-100.00\t12/01/26",
                "ENDTRNS",
                "") + "\r\n";
        List<QbIif.Tx> parsed = QbIif.read(bytes(body));
        assertEquals(1, parsed.size());
        QbIif.Tx t = parsed.getFirst();
        assertEquals(0, d("100.00").compareTo(t.trns().amount()));
        assertEquals(LocalDate.of(2026, 12, 1), t.trns().date());
        assertEquals("Accounts Receivable", t.trns().account());
        assertEquals("QBX-9", t.trns().docNum());
        assertEquals("", t.trns().name(), "absent fields decode empty");
        assertEquals("", t.trns().memo());
        assertEquals(0, d("-100.00").compareTo(t.splits().getFirst().amount()));
        assertEquals(0, BigDecimal.ZERO.compareTo(t.total()));
    }

    @Test
    void lineEndingAndBlankTolerances() {
        String crlf = QbIif.write(FIXTURE, labels(),
                LocalDate.of(2026, 12, 17));
        String lf = crlf.replace("\r\n", "\n") + "\n\n";
        assertEquals(QbIif.read(bytes(crlf)).size(),
                QbIif.read(bytes(lf)).size(),
                "LF-only files and trailing blank lines parse too");
        String bom = "\uFEFF" + crlf;
        assertEquals(2, QbIif.read(bytes(bom)).size(), "BOM is stripped");
    }

    @Test
    void quotedTabsSurviveTheRoundTrip() {
        String body = String.join("\r\n",
                "!TRNS\tTRNSID\tTRNSTYPE\tDATE\tACCNT\tNAME\tCLASS\t"
                        + "AMOUNT\tDOCNUM\tMEMO\tCLEAR\tTOPRINT\t"
                        + "NAMEISTAXABLE\tADDR1\tADDR2\tADDR3\tADDR4\t"
                        + "ADDR5\tDUEDATE\tTERMS\tOTHER1\tOTHER2\tPAID",
                "!SPL\tSPLID\tTRNSTYPE\tDATE\tACCNT\tNAME\tCLASS\t"
                        + "AMOUNT\tDOCNUM\tMEMO\tCLEAR\tTOPRINT\t"
                        + "NAMEISTAXABLE\tADDR1\tADDR2\tADDR3\tADDR4\t"
                        + "ADDR5\tDUEDATE\tTERMS\tOTHER1\tOTHER2\tPAID",
                "!ENDTRNS",
                "TRNS\t1\t\"GENERAL JOURNAL\"\t\"12/01/26\"\t"
                        + "\"Accounts Receivable\"\t\"\"\t\"\"\t"
                        + "100.00\t\"QBX-T\"\t\"\"\t\"\"\t\"\"\t\"\"\t"
                        + "\"\"\t\"\"\t\"\"\t\"\"\t\"\"\t\"\"\t\"\"\t"
                        + "\"\"\t\"\"\t\"\"",
                "SPL\t1\t\"GENERAL JOURNAL\"\t\"12/01/26\"\t"
                        + "\"Lab\tor Income\"\t\"\"\t\"\"\t"
                        + "-100.00\t\"QBX-T\"\t\"\"\t\"\"\t\"\"\t\"\"\t"
                        + "\"\"\t\"\"\t\"\"\t\"\"\t\"\"\t\"\"\t\"\"\t"
                        + "\"\"\t\"\"\t\"\"",
                "ENDTRNS",
                "") + "\r\n";
        List<QbIif.Tx> parsed = QbIif.read(bytes(body));
        assertEquals(1, parsed.size());
        assertEquals("Lab\tor Income",
                parsed.getFirst().splits().getFirst().account(),
                "a tab inside a quoted field is data, not a boundary");
    }

    // ---- malformed rejection (line number + reason) --------------------

    private void assertBad(String body, String... expected) {
        ErrsException.Validation e = assertThrows(
                ErrsException.Validation.class, () -> QbIif.read(bytes(body)));
        for (String part : expected) {
            assertTrue(e.getMessage().contains(part),
                    "error must mention '" + part + "': " + e.getMessage());
        }
    }

    private static final String HEADERS = String.join("\r\n",
            "!TRNS\tTRNSID\tTRNSTYPE\tDATE\tACCNT\tNAME\tCLASS\tAMOUNT\t"
                    + "DOCNUM\tMEMO\tCLEAR\tTOPRINT\tNAMEISTAXABLE\tADDR1\t"
                    + "ADDR2\tADDR3\tADDR4\tADDR5\tDUEDATE\tTERMS\tOTHER1\t"
                    + "OTHER2\tPAID",
            "!SPL\tSPLID\tTRNSTYPE\tDATE\tACCNT\tNAME\tCLASS\tAMOUNT\t"
                    + "DOCNUM\tMEMO\tCLEAR\tTOPRINT\tNAMEISTAXABLE\tADDR1\t"
                    + "ADDR2\tADDR3\tADDR4\tADDR5\tDUEDATE\tTERMS\tOTHER1\t"
                    + "OTHER2\tPAID",
            "!ENDTRNS");

    /** A full 23-column row helper for the malformed fixtures. */
    private static String row(String keyword, String id, String type,
                              String date, String acct, String name,
                              String amount, String docnum, String memo) {
        return String.join("\t", keyword, q(id), q(type), q(date), q(acct),
                q(name), q(""), amount, q(docnum), q(memo), q(""), q(""),
                q(""), q(""), q(""), q(""), q(""), q(""), q(""), q(""),
                q(""), q(""), q(""));
    }

    private static String q(String v) { return '"' + v + '"'; }

    @Test
    void dataRowBeforeAnyHeaderIsRejected() {
        assertBad(row("TRNS", "1", "GENERAL JOURNAL", "12/01/26",
                "Accounts Receivable", "", "100.00", "QBX-1", ""),
                "!TRNS", "line 1");
    }

    @Test
    void splRowOutsideATransactionIsRejected() {
        assertBad(HEADERS + "\r\n" + row("SPL", "1", "GENERAL JOURNAL",
                        "12/01/26", "Labor Income", "", "-100.00", "QBX-1", ""),
                "line 4", "SPL");
    }

    @Test
    void unterminatedTransactionIsRejected() {
        assertBad(HEADERS + "\r\n" + row("TRNS", "1", "GENERAL JOURNAL",
                        "12/01/26", "Accounts Receivable", "", "100.00",
                        "QBX-1", "") + "\r\n"
                        + row("SPL", "1", "GENERAL JOURNAL", "12/01/26",
                        "Labor Income", "", "-100.00", "QBX-1", ""),
                "unterminated", "line 4");
    }

    @Test
    void secondTrnsBeforeEndTrnsIsRejected() {
        String trns = row("TRNS", "1", "GENERAL JOURNAL", "12/01/26",
                "Accounts Receivable", "", "100.00", "QBX-1", "");
        assertBad(HEADERS + "\r\n" + trns + "\r\n" + trns,
                "ENDTRNS", "line 5");
    }

    @Test
    void endTrnsWithoutTrnsIsRejected() {
        assertBad(HEADERS + "\r\nENDTRNS", "ENDTRNS", "line 4");
    }

    @Test
    void unknownRowKeywordIsRejected() {
        assertBad(HEADERS + "\r\n" + row("MEMO", "1", "x", "12/01/26",
                "a", "", "0.00", "", ""), "unknown", "line 4");
    }

    @Test
    void wrongColumnCountIsRejected() {
        String shortRow = "TRNS\t1\t\"GENERAL JOURNAL\"\t\"12/01/26\"";
        assertBad(HEADERS + "\r\n" + shortRow, "columns", "line 4");
    }

    @Test
    void unterminatedQuoteIsRejected() {
        // A quoted field that never closes before the end of the line.
        String broken = HEADERS + "\r\n"
                + "TRNS\t1\t\"GENERAL JOURNAL\t\"12/01/26\t"
                + "\"Accounts Receivable\t\"\"";
        assertBad(broken, "unterminated", "line 4");
    }

    @Test
    void textAfterClosingQuoteIsRejected() {
        String broken = HEADERS + "\r\nTRNS\t1\t\"abc\"def\t\"12/01/26\"\t"
                + "\"A\"\t\"\"\t1.00\t\"\"\t\"\"\t\"\"\t\"\"\t\"\"\t\"\"\t"
                + "\"\"\t\"\"\t\"\"\t\"\"\t\"\"\t\"\"\t\"\"\t\"\"\t\"\"\t"
                + "\"\"\t\"\"";
        assertBad(broken, "line 4");
    }

    @Test
    void invalidAmountIsRejected() {
        assertBad(HEADERS + "\r\n" + row("TRNS", "1", "GENERAL JOURNAL",
                        "12/01/26", "Accounts Receivable", "", "abc",
                        "QBX-1", ""),
                "AMOUNT", "line 4");
    }

    @Test
    void amountBeyondMoneyScaleIsRejected() {
        assertBad(HEADERS + "\r\n" + row("TRNS", "1", "GENERAL JOURNAL",
                        "12/01/26", "Accounts Receivable", "", "10.005",
                        "QBX-1", ""),
                "decimal", "line 4");
    }

    @Test
    void invalidDateIsRejected() {
        assertBad(HEADERS + "\r\n" + row("TRNS", "1", "GENERAL JOURNAL",
                        "13/45/26", "Accounts Receivable", "", "1.00",
                        "QBX-1", ""),
                "DATE", "line 4");
    }

    @Test
    void imbalancedTransactionIsRejectedWithLineAndSum() {
        String body = HEADERS + "\r\n"
                + row("TRNS", "1", "GENERAL JOURNAL", "12/01/26",
                        "Accounts Receivable", "", "100.00", "QBX-1", "")
                + "\r\n"
                + row("SPL", "1", "GENERAL JOURNAL", "12/01/26",
                        "Labor Income", "", "-90.00", "QBX-1", "")
                + "\r\nENDTRNS";
        assertBad(body, "unbalanced", "line 4", "10.00");
    }

    @Test
    void allZeroTransactionIsRejected() {
        String body = HEADERS + "\r\n"
                + row("TRNS", "1", "GENERAL JOURNAL", "12/01/26",
                        "Accounts Receivable", "", "0.00", "QBX-1", "")
                + "\r\n"
                + row("SPL", "1", "GENERAL JOURNAL", "12/01/26",
                        "Labor Income", "", "0.00", "QBX-1", "")
                + "\r\nENDTRNS";
        assertBad(body, "non-zero", "line 4");
    }

    @Test
    void missingRequiredHeaderFieldIsRejected() {
        // No ACCNT column anywhere: the map cannot locate accounts.
        assertBad(String.join("\r\n",
                "!TRNS\tTRNSID\tTRNSTYPE\tDATE\tAMOUNT",
                "!SPL\tSPLID\tTRNSTYPE\tDATE\tAMOUNT",
                "!ENDTRNS",
                "TRNS\t1\t\"GENERAL JOURNAL\"\t\"12/01/26\"\t1.00",
                "SPL\t1\t\"GENERAL JOURNAL\"\t\"12/01/26\"\t-1.00",
                "ENDTRNS"),
                "ACCNT", "!TRNS");
    }
}