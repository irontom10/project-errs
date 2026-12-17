package net.errs.internal.system;

import java.time.format.DateTimeFormatter;
import java.util.List;
import net.errs.internal.system.InterchangeExportService.ExportTx;

/**
 * Peachtree (PAW) interchange writer for the frmPeachExport /
 * frmPAWExport / frmPAWDisconnect equivalent.
 *
 * <p>Legacy transport: the export APPENDED rows into the external
 * PAWData.mdb (qryPAWAppendExport / qryPAWUpdateSent; tblPAWTables) —
 * a Sage/Peachtree-style company file that is a DIFFERENT product's
 * data (kb/07-vm-lab.md:186; corpus 79428 "The system could not find
 * the Peachtree data at"). The query bodies are not recoverable from
 * the corpus, so the PAW row layout is ERRS-defined: one tab-delimited
 * row per exported WO carrying exactly the tblTempQBTotals /
 * rptSentToPeach columns (WorkorderID, DateFinished, Customer,
 * LaborSell, PartsSell, SubletSell, SSSell) plus the WO total, with a
 * header row. The live PAWData.mdb write stays BLOCKED with that
 * evidence; the download + SentToPeach marking + "Data Sent to
 * Peachtree" listing are the local equivalent.</p>
 */
final class PeachtreeTsv {

    private static final DateTimeFormatter DATE =
            DateTimeFormatter.ISO_LOCAL_DATE;

    private PeachtreeTsv() {}

    static String write(List<ExportTx> txs) {
        StringBuilder sb = new StringBuilder();
        sb.append("WorkorderID\tDateFinished\tCustomer\tLaborSell"
                + "\tPartsSell\tSubletSell\tSSSell\tTotal\r\n");
        for (ExportTx tx : txs) {
            sb.append(tx.woNumber())
                    .append('\t').append(DATE.format(tx.completedDate()))
                    .append('\t').append(
                            InterchangeExportService.text(tx.customerName()))
                    .append('\t').append(
                            InterchangeExportService.money(tx.labor()))
                    .append('\t').append(
                            InterchangeExportService.money(tx.parts()))
                    .append('\t').append(
                            InterchangeExportService.money(tx.sublet()))
                    .append('\t').append(
                            InterchangeExportService.money(tx.shopSupplies()))
                    .append('\t').append(
                            InterchangeExportService.money(tx.total()))
                    .append("\r\n");
        }
        return sb.toString();
    }
}