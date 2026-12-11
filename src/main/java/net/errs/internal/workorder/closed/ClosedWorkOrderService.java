package net.errs.internal.workorder.closed;

import net.errs.common.web.ShopContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class ClosedWorkOrderService {

    private final JdbcTemplate jdbc;
    private final ShopContext shop;

    public ClosedWorkOrderService(JdbcTemplate jdbc, ShopContext shop) {
        this.jdbc = jdbc;
        this.shop = shop;
    }

    public List<ClosedWorkOrderDto> list(int page, int limit) {
        long offset = ((long) page - 1) * limit;

        // Shop-scoped; "closed" = the finished-jobs status set (the
        // schema has no literal 'closed' status on legacy data). Amount
        // math mirrors WoReportSupport.woAmounts: per-line ROUND, so the
        // endpoint agrees with the finished-jobs report family to the
        // penny.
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
                    work_orders.complaint,
                    (SELECT COALESCE(SUM(ROUND(wp.quantity * wp.unit_price, 2)
                         + wp.core_charge + wp.hazardous_charge
                         + wp.federal_excise_tax), 0)
                       FROM work_order_parts wp
                      WHERE wp.work_order_id = work_orders.work_order_id)
                      + (SELECT COALESCE(SUM(ROUND(
                            COALESCE(wl.estimated_hours, 0) * wl.hourly_rate,
                            2)), 0)
                           FROM work_order_labor wl
                          WHERE wl.work_order_id = work_orders.work_order_id)
                      + (SELECT COALESCE(SUM(ROUND(ws.sale_price, 2)), 0)
                           FROM work_order_sublets ws
                          WHERE ws.work_order_id = work_orders.work_order_id)
                      AS work_order_total
                FROM work_orders
                LEFT JOIN customers
                    ON work_orders.customer_id = customers.customer_id
                LEFT JOIN assets
                    ON work_orders.asset_id = assets.asset_id
                WHERE work_orders.shop_id = ?
                  AND work_orders.status IN ('completed', 'invoiced',
                                             'closed')
                  AND work_orders.deleted_at IS NULL
                ORDER BY work_orders.work_order_id DESC
                LIMIT ? OFFSET ?
                """;

        return jdbc.query(sql, (rs, rowNum) -> new ClosedWorkOrderDto(
                rs.getLong("work_order_id"),
                rs.getString("work_order_number"),
                rs.getString("company_name"),
                rs.getTimestamp("received_at") == null
                        ? null : rs.getTimestamp("received_at").toLocalDateTime(),
                rs.getString("unit_number"),
                rs.getObject("odometer_in", Long.class),
                rs.getString("status"),
                rs.getString("recommendations"),
                rs.getString("complaint"),
                rs.getBigDecimal("work_order_total")
        ), shop.shopId(), limit, offset);
    }
}
