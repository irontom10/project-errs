package net.errs.internal.estimate;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import net.errs.engine.EngineHolder;
import net.errs.engine.EngineDb;
import net.errs.common.web.ListGrid;
import net.errs.internal.workorder.OpenTickets;
import net.errs.engine.ErrsException;
import net.errs.engine.workorder.WoCalculator;
import org.springframework.stereotype.Service;

/** Read-side views for Quick Estimates pages. Mutations go through the
 *  engine EstimateService; totals use the engine WoCalculator. */
@Service
public class EstimateViewService {

    private final DataSource ds;
    private final EngineHolder engines;

    public EstimateViewService(DataSource ds, EngineHolder engines) {
        this.ds = ds;
        this.engines = engines;
    }

    public List<Map<String, Object>> list(String q, int limit) {
        String like = "%" + (q == null ? "" : q.trim()) + "%";
        return engines.engine().readTx(conn -> {
            List<Map<String, Object>> rows = EngineDb.queryList(conn,
                    "SELECT e.estimate_id, e.estimate_number, e.status,"
                    + " TRIM(CONCAT(COALESCE(c.company_name, ''), ' ',"
                    + " COALESCE(c.first_name, ''), ' ',"
                    + " COALESCE(c.last_name, ''))), COALESCE(e.problem, ''),"
                    + " COALESCE(CONCAT('', e.valid_until), '') FROM estimates e"
                    + " JOIN customers c ON c.customer_id = e.customer_id"
                    + " WHERE e.shop_id = ?"
                    + " AND e.status IN ('draft', 'sent')"
                    + " AND (e.estimate_number LIKE ? OR c.company_name LIKE ?)"
                    + " ORDER BY e.estimate_id DESC LIMIT ?",
                    rs -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("id", rs.getLong(1));
                        m.put("number", rs.getString(2));
                        m.put("status", rs.getString(3));
                        m.put("customer", rs.getString(4).trim());
                        m.put("problem", rs.getString(5));
                        m.put("validUntil", rs.getString(6));
                        return m;
                    }, engines.engine().config().shopId(),
                    like, like, limit);
            for (Map<String, Object> r : rows) {
                r.put("total", estimateTotal(conn, (Long) r.get("id")));
            }
            return rows;
        });
    }

    public ListGrid.Page<OpenTickets.Row> tickets(String q,int page,int size,Map<String,String> form) {
        var columns=OpenTickets.columns("estimates");
        var filters=ListGrid.filters(form,columns);
        var order=ListGrid.orderBy(columns,OpenTickets.sort(form,"estimates"),"e.estimate_id DESC");
        String like="%"+(q==null?"":q.trim())+"%";
        String from=" FROM estimates e JOIN customers c ON c.customer_id=e.customer_id"
                + " LEFT JOIN assets a ON a.asset_id=e.asset_id WHERE e.shop_id=?"
                + " AND e.status IN ('draft','sent') AND (e.estimate_number LIKE ? OR "
                + OpenTickets.CUSTOMER + " LIKE ? OR COALESCE(a.model,'') LIKE ?)" + filters.sql();
        var args=new java.util.ArrayList<Object>(List.of(engines.engine().config().shopId(),like,like,like));
        args.addAll(filters.args());
        int limit=ListGrid.size(size);
        return engines.engine().readTx(conn->{
            Long n=EngineDb.querySingle(conn,"SELECT COUNT(*)"+from,rs->rs.getLong(1),args.toArray());
            long total=n==null?0:n;int actual=ListGrid.page(page,total,limit);
            var params=new java.util.ArrayList<>(args);params.add(limit);params.add((long)(actual-1)*limit);
            var rows=EngineDb.queryList(conn,"SELECT e.estimate_id,e.customer_id,e.estimate_number,"
                    + OpenTickets.CUSTOMER + "," + OpenTickets.COMPANY
                    + ",COALESCE(DATE_FORMAT(e.created_at,'%c/%e/%Y'),''),COALESCE(a.model,''),e.status,"
                    + OpenTickets.VEHICLE + from + " ORDER BY "+order+" LIMIT ? OFFSET ?",
                    rs->new OpenTickets.Row(rs.getLong(1),rs.getLong(2),rs.getString(3),
                            rs.getString(4),rs.getString(5),rs.getString(6),rs.getString(7),
                            rs.getString(8),rs.getString(9),"",""),params.toArray());
            return new ListGrid.Page<>(rows,total,actual,limit);
        });
    }

    public Map<String, Object> detail(long estimateId) {
        return engines.engine().readTx(conn -> {
            Map<String, Object> head = EngineDb.querySingle(conn,
                    "SELECT e.estimate_id, e.estimate_number, e.status,"
                    + " TRIM(CONCAT(COALESCE(c.company_name, ''), ' ',"
                    + " COALESCE(c.first_name, ''), ' ',"
                    + " COALESCE(c.last_name, ''))), COALESCE(e.problem, ''),"
                    + " COALESCE(CONCAT('', e.valid_until), '')"
                    + " , COALESCE(NULLIF(a.unit_number, ''),"
                    + " a.manufacturer, a.vin, '')"
                    + " , e.asset_id FROM estimates e"
                    + " JOIN customers c ON c.customer_id = e.customer_id"
                    + " LEFT JOIN assets a ON a.asset_id = e.asset_id"
                    + " WHERE e.estimate_id = ? AND e.shop_id = ?",
                    rs -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("id", rs.getLong(1));
                        m.put("number", rs.getString(2));
                        m.put("status", rs.getString(3));
                        m.put("customer", rs.getString(4).trim());
                        m.put("problem", rs.getString(5));
                        m.put("validUntil", rs.getString(6));
                        m.put("vehicle", rs.getString(7));
                        m.put("assetId", rs.getObject(8));
                        return m;
                    }, estimateId, engines.engine().config().shopId());
            if (head == null) {
                throw new ErrsException.NotFound(
                        "estimate not found: " + estimateId);
            }
            head.put("lines", EngineDb.queryList(conn,
                    "SELECT line_number, line_kind, description, quantity,"
                    + " unit_price, taxable FROM estimate_lines"
                    + " WHERE estimate_id = ? ORDER BY line_number",
                    rs -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("line", rs.getInt(1));
                        m.put("kind", rs.getString(2));
                        m.put("description", rs.getString(3));
                        m.put("qty", rs.getBigDecimal(4));
                        m.put("price", rs.getBigDecimal(5));
                        m.put("taxable", rs.getBoolean(6));
                        m.put("amount", net.errs.engine.Money.product(
                                rs.getBigDecimal(4), rs.getBigDecimal(5)));
                        return m;
                    }, estimateId));
            WoCalculator.Totals totals = estimateTotals(conn, estimateId);
            head.put("total", totals.grandTotal());
            head.put("estimateTotals", totals);
            return head;
        });
    }

    /** Estimate money total: engine WoCalculator over the line set. */
    public java.math.BigDecimal estimateTotal(Connection conn,
                                              long estimateId) {
        return estimateTotals(conn, estimateId).grandTotal();
    }

    private WoCalculator.Totals estimateTotals(Connection conn, long estimateId) {
        try {
            List<WoCalculator.Line> lines = new java.util.ArrayList<>();
            for (Map<String, Object> l : EngineDb.queryList(conn,
                    "SELECT line_kind, description, quantity, unit_price,"
                    + " taxable FROM estimate_lines"
                    + " WHERE estimate_id = ? ORDER BY line_number",
                    rs -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("kind", rs.getString(1));
                        m.put("desc", rs.getString(2));
                        m.put("qty", rs.getBigDecimal(3));
                        m.put("price", rs.getBigDecimal(4));
                        m.put("taxable", rs.getBoolean(5));
                        return m;
                    }, estimateId)) {
                String kind = (String) l.get("kind");
                if ("labor".equals(kind)) {
                    lines.add(new WoCalculator.LaborLine(
                            (java.math.BigDecimal) l.get("qty"),
                            (java.math.BigDecimal) l.get("price"),
                            (Boolean) l.get("taxable")));
                } else {
                    lines.add(new WoCalculator.PartLine(
                            (java.math.BigDecimal) l.get("qty"),
                            (java.math.BigDecimal) l.get("price"),
                            null, null, null, null,
                            (Boolean) l.get("taxable")));
                }
            }
            // Display path: legacy estimate rows the strict calculator
            // refuses sum as stored (same tolerance shape as
            // WorkOrderService.displayTotals).
            return WoCalculator.computeTolerant(lines, null,
                    engines.engine().config().taxPolicy());
        } catch (SQLException e) {
            throw new ErrsException.Invariant("estimate total failed", e);
        }
    }

    public String nextEstimateNumber() {
        return engines.engine().readTx(conn -> {
            var max = EngineDb.querySingle(conn,
                    "SELECT COALESCE(MAX(CAST(estimate_number AS DECIMAL(50,0))), 0)"
                    + " FROM estimates WHERE shop_id = ? AND estimate_number REGEXP '^[0-9]+$'",
                    rs -> rs.getBigDecimal(1),
                    engines.engine().config().shopId());
            return max.add(java.math.BigDecimal.ONE).toPlainString();
        });
    }
}