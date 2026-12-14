package net.errs.internal.workorder.closed;

import net.errs.common.engine.EngineHolder;
import net.errs.common.web.ListGrid;
import net.errs.common.web.ShopContext;
import net.errs.engine.EngineDb;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class ClosedWorkOrderService {

    private final EngineHolder engines;
    private final ShopContext shop;

    public ClosedWorkOrderService(EngineHolder engines, ShopContext shop) {
        this.engines = engines;
        this.shop = shop;
    }

    /** List-contract search: q matches the WO number or the customer
     *  name; page is 1-based and size clamps to 1-500 (ListGrid). */
    public List<ClosedWorkOrderDto> list(String q, int page, int size) {
        int s = ListGrid.size(size);
        int p = Math.max(1, page);
        long offset = ((long) p - 1) * s;
        String like = "%" + (q == null ? "" : q.trim()) + "%";

        // Shop-scoped; "closed" = the finished-jobs status set (the
        // schema has no literal 'closed' status on legacy data).
        // Totals come from the engine (displayTotals — the same source
        // the work order pages and invoices use), never from SQL money
        // math: fee, discount and tax lines are part of the WO total,
        // so the list must agree with the invoice to the penny.
        String sql = """
                SELECT
                    work_orders.work_order_id,
                    work_orders.work_order_number,
                    customers.company_name,
                    work_orders.received_at,
                    assets.unit_number,
                    work_orders.odometer_in,
                    work_orders.status,
                    work_orders.recommendations,
                    work_orders.complaint
                FROM work_orders
                LEFT JOIN customers
                    ON work_orders.customer_id = customers.customer_id
                LEFT JOIN assets
                    ON work_orders.asset_id = assets.asset_id
                WHERE work_orders.shop_id = ?
                  AND work_orders.status IN ('completed', 'invoiced',
                                             'closed')
                  AND work_orders.deleted_at IS NULL
                  AND (work_orders.work_order_number LIKE ?
                       OR customers.company_name LIKE ?)
                ORDER BY work_orders.work_order_id DESC
                LIMIT ? OFFSET ?
                """;

        return engines.engine().readTx(conn -> {
            List<ClosedWorkOrderDto> rows = EngineDb.queryList(conn, sql,
                    rs -> new ClosedWorkOrderDto(
                            rs.getLong("work_order_id"),
                            rs.getString("work_order_number"),
                            rs.getString("company_name"),
                            rs.getTimestamp("received_at") == null
                                    ? null
                                    : rs.getTimestamp("received_at")
                                            .toLocalDateTime(),
                            rs.getString("unit_number"),
                            rs.getObject("odometer_in", Long.class),
                            rs.getString("status"),
                            rs.getString("recommendations"),
                            rs.getString("complaint"),
                            null),
                    shop.shopId(), like, like, s, offset);
            List<ClosedWorkOrderDto> out = new java.util.ArrayList<>();
            for (ClosedWorkOrderDto r : rows) {
                var totals = engines.engine().workOrders()
                        .displayTotals(conn, r.workOrderId());
                out.add(new ClosedWorkOrderDto(
                        r.workOrderId(), r.workOrderNumber(),
                        r.customerName(), r.receivedAt(), r.unitNumber(),
                        r.odometerIn(), r.status(), r.recommendations(),
                        r.complaint(), totals.grandTotal()));
            }
            return out;
        });
    }
}
