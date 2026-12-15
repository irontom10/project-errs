package net.errs.internal.parts;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import net.errs.common.web.ListGrid;
import net.errs.common.web.ShopContext;
import net.errs.engine.EngineDb;
import org.springframework.stereotype.Service;

/**
 * Parts catalog usage (legacy tblPartsCatUsage -> part_usage, migration
 * 009): applicability of parts to vehicle make/model/year ranges.
 * Legacy frmPartsUsageSub (Parts module) cascades cboMake -> cboModel
 * over the usage rows themselves (free-text make/model — 56 distinct
 * legacy values incl. 'TUG'/'WASP' not in the vehicle catalogs), then
 * lists Early Year / Late Year / Comments lines. Import resolves
 * PartNumber -> part_id where the legacy part exists (1301 of 1361);
 * unresolved numbers stay free text, as legacy tolerated.
 */
@Service
public class PartUsageService {

    /** One applicability line (viewer grid row). */
    public record UsageRow(long usageId, String partNumber,
                           String partDescription, String earlyYear,
                           String lateYear, String make, String model,
                           String comments) {}

    private final EngineDb db;
    private final long shopId;

    public PartUsageService(DataSource dataSource, ShopContext shop) {
        this.db = new EngineDb(dataSource);
        this.shopId = shop.shopId();
    }

    /** Distinct makes present in the usage data (cboMake source). */
    public List<String> makes() {
        return db.inTx(conn -> EngineDb.queryList(conn,
                "SELECT DISTINCT make FROM part_usage"
                + " WHERE shop_id = ? AND make <> '' ORDER BY make",
                rs -> rs.getString(1), shopId));
    }

    /** Models for one make (cboModel source, cascaded on make). */
    public List<String> models(String make) {
        return db.inTx(conn -> EngineDb.queryList(conn,
                "SELECT DISTINCT model FROM part_usage"
                + " WHERE shop_id = ? AND make = ? AND model <> ''"
                + " ORDER BY model",
                rs -> rs.getString(1), shopId, make == null ? "" : make));
    }

    /** Applicability lines for a make/model pair (empty = no filter). */
    public List<UsageRow> lines(String make, String model) {
        return db.inTx(conn -> EngineDb.queryList(conn,
                "SELECT u.usage_id, u.part_number, p.description,"
                + " u.early_year, u.late_year, u.make, u.model,"
                + " u.comments FROM part_usage u"
                + " LEFT JOIN parts p ON p.part_id = u.part_id"
                + " WHERE u.shop_id = ? AND u.make = ? AND u.model = ?"
                + " ORDER BY u.part_number, u.early_year",
                rs -> new UsageRow(rs.getLong(1), rs.getString(2),
                        rs.getString(3), rs.getString(4),
                        rs.getString(5), rs.getString(6),
                        rs.getString(7), rs.getString(8)),
                shopId, make == null ? "" : make,
                model == null ? "" : model));
    }

    /** Grid columns for the Parts Usage viewer: the legacy display
     *  surface (make/model stay filter selects, not columns). */
    public static List<ListGrid.Column> usageColumns() {
        return List.of(
                new ListGrid.Column("partNumber", "Part", "text",
                        "COALESCE(u.part_number, '')"),
                new ListGrid.Column("partDescription", "Description", "text",
                        "COALESCE(p.description, '')"),
                new ListGrid.Column("earlyYear", "Early Year", "text",
                        "COALESCE(u.early_year, '')"),
                new ListGrid.Column("lateYear", "Late Year", "text",
                        "COALESCE(u.late_year, '')"),
                new ListGrid.Column("comments", "Comments", "text",
                        "COALESCE(u.comments, '')"));
    }

    /** Paged usage lines: COUNT and rows share ONE predicate, sorting
     *  applies before LIMIT, usage_id is the unique tie breaker. The
     *  legacy cboMake -> cboModel cascade stays server-side: lines list
     *  only for a chosen make (blank make matches nothing). */
    public ListGrid.Page<UsageRow> gridPage(int page, int size,
                                            Map<String, String> form) {
        int limit = ListGrid.size(size);
        var columns = usageColumns();
        var sort = ListGrid.sort(form, columns, "partNumber");
        var filters = ListGrid.filters(form, columns);
        String order = ListGrid.orderBy(columns, sort, "u.usage_id");
        String make = form.get("make") == null ? "" : form.get("make").trim();
        String model = form.get("model") == null ? "" : form.get("model").trim();
        String predicate = " FROM part_usage u"
                + " LEFT JOIN parts p ON p.part_id = u.part_id"
                + " WHERE u.shop_id = ?"
                + (make.isEmpty() ? " AND 1 = 0" : " AND u.make = ?")
                + " AND (? = '' OR u.model = ?)" + filters.sql();
        List<Object> args = new ArrayList<>();
        args.add(shopId);
        if (!make.isEmpty()) args.add(make);
        args.add(model);
        args.add(model);
        args.addAll(filters.args());
        return db.inTx(conn -> {
            Long n = EngineDb.querySingle(conn,
                    "SELECT COUNT(*)" + predicate,
                    rs -> rs.getLong(1), args.toArray());
            long total = n == null ? 0 : n;
            int actual = ListGrid.page(page, total, limit);
            List<Object> params = new ArrayList<>(args);
            params.add(limit);
            params.add((long) (actual - 1) * limit);
            List<UsageRow> rows = EngineDb.queryList(conn,
                    "SELECT u.usage_id, u.part_number, p.description,"
                    + " u.early_year, u.late_year, u.make, u.model,"
                    + " u.comments" + predicate
                    + " ORDER BY " + order + " LIMIT ? OFFSET ?",
                    rs -> new UsageRow(rs.getLong(1), rs.getString(2),
                            rs.getString(3), rs.getString(4),
                            rs.getString(5), rs.getString(6),
                            rs.getString(7), rs.getString(8)),
                    params.toArray());
            return new ListGrid.Page<>(rows, total, actual, limit);
        });
    }

    /** Usage lines for one part (part detail section). */
    public List<UsageRow> forPart(long partId) {
        return db.inTx(conn -> EngineDb.queryList(conn,
                "SELECT u.usage_id, u.part_number, p.description,"
                + " u.early_year, u.late_year, u.make, u.model,"
                + " u.comments FROM part_usage u"
                + " LEFT JOIN parts p ON p.part_id = u.part_id"
                + " WHERE u.shop_id = ? AND u.part_id = ?"
                + " ORDER BY u.make, u.model, u.early_year",
                rs -> new UsageRow(rs.getLong(1), rs.getString(2),
                        rs.getString(3), rs.getString(4),
                        rs.getString(5), rs.getString(6),
                        rs.getString(7), rs.getString(8)),
                shopId, partId));
    }
}