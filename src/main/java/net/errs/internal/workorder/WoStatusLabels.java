package net.errs.internal.workorder;

import net.errs.engine.workorder.WorkOrderService;

/** Single display formatter for `work_orders.status`: maps the stored
 *  status tokens to the legacy Autos2000 Status wording so every WO
 *  grid renders what the legacy grids rendered. Legacy stored human
 *  text ("In Work", "On Hold", "Completed", "Invoice", ... — the
 *  frmWorkOrderSub cboStatus value list, corpus 32572) and its grids
 *  passed that text through verbatim (vm/shots/
 *  open-wo-status-vocabulary.png); ERRS stores machine tokens, so the
 *  wording has to be applied at render time (fx-wo-status-parity).
 *
 *  The label source of truth stays the engine status set
 *  ({@link WorkOrderService#statusOptions()}); this class only
 *  resolves it, so no grid re-implements the mapping. Tokens outside
 *  the stored set render as-is, matching the legacy grid's raw-text
 *  behaviour. API/JSON payloads keep the raw token. */
public final class WoStatusLabels {
    private WoStatusLabels() {}

    /** Legacy wording for a stored status token; "" for null/empty. */
    public static String label(String status) {
        if (status == null || status.isEmpty()) return "";
        for (WorkOrderService.StatusOption option
                : WorkOrderService.statusOptions()) {
            if (option.value().equals(status)) return option.label();
        }
        return status;
    }

    /** SQL projection of a stored status token onto the legacy wording,
     *  for grid filter/sort parity with the rendered cell: the legacy
     *  grid's "Search Status" box (vm/shots/
     *  open-wo-status-vocabulary.png) filtered the stored human text,
     *  so the ERRS Status column filter and sort must match the wording
     *  the cell shows, not the token. `ref` is a SQL status reference
     *  such as `w.status`; every literal comes from the engine status
     *  set (StatusOption), never from HTTP parameters. */
    public static String sqlExpr(String ref) {
        StringBuilder sql = new StringBuilder("CASE ");
        for (WorkOrderService.StatusOption option
                : WorkOrderService.statusOptions()) {
            sql.append("WHEN ").append(ref).append(" = '")
                    .append(option.value()).append("' THEN '")
                    .append(option.label()).append("' ");
        }
        return sql.append("ELSE ").append(ref).append(" END").toString();
    }
}