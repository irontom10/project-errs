package net.errs.internal.parts;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import net.errs.common.web.ListGrid;
import net.errs.common.web.ShopContext;
import net.errs.engine.EngineDb;
import net.errs.engine.ErrsException;
import org.springframework.stereotype.Service;

/**
 * Parts pricing groups (legacy tblPartGroup: markup bands Min1-5/
 * Max1-5/Percent1-5, ABCD prices BPrice/CPrice/DPrice, auto-update
 * flag — legacy column "Upadate", sic). Maintained under the Parts
 * group forms (frmPartsGroups, frmPartsGroupSub, frmPartsGroupsUpdate-
 * Sub and the BCD variants); migration part-group-migration-008,
 * imported by tools/import_part_groups.py (60 legacy groups).
 *
 * <p>group_id is free text (legacy tolerated dangling refs — parts
 * referencing GroupID 'GR' with no group row). No external_record_links
 * rows for groups (uq_external_local is unique per (system, entity,
 * local_id) and groups have no surrogate id — group_id IS the legacy
 * key; documented in kb/13).
 */
@Service
public class PartGroupService {

    /** One group row (list view + part counts). */
    public record GroupRow(String groupId, String description,
                           boolean updateFlag, boolean useMarkup,
                           BigDecimal percent1, BigDecimal bPrice,
                           BigDecimal cPrice, BigDecimal dPrice,
                           long partCount) {}

    /** Full editable group (all 22 legacy columns). */
    public record GroupDetail(String groupId, String description,
                              boolean updateFlag, boolean useMarkup,
                              BigDecimal min1, BigDecimal max1,
                              BigDecimal percent1,
                              BigDecimal min2, BigDecimal max2,
                              BigDecimal percent2,
                              BigDecimal min3, BigDecimal max3,
                              BigDecimal percent3,
                              BigDecimal min4, BigDecimal max4,
                              BigDecimal percent4,
                              BigDecimal min5, BigDecimal max5,
                              BigDecimal percent5,
                              BigDecimal bPrice, BigDecimal cPrice,
                              BigDecimal dPrice) {}

    private final EngineDb db;
    private final long shopId;

    public PartGroupService(DataSource dataSource, ShopContext shop) {
        this.db = new EngineDb(dataSource);
        this.shopId = shop.shopId();
    }

    public List<GroupRow> list(String q) {
        String like = "%" + (q == null ? "" : q.trim()) + "%";
        return db.inTx(conn -> EngineDb.queryList(conn,
                "SELECT g.group_id, g.description, g.update_flag,"
                + " g.use_markup, g.percent1, g.b_price, g.c_price,"
                + " g.d_price, (SELECT COUNT(*) FROM parts p"
                + " WHERE p.group_id = g.group_id) AS part_count"
                + " FROM part_groups g WHERE g.shop_id = ?"
                + " AND (g.group_id LIKE ? OR g.description LIKE ?)"
                + " ORDER BY g.description, g.group_id",
                rs -> new GroupRow(rs.getString(1), rs.getString(2),
                        rs.getBoolean(3), rs.getBoolean(4),
                        rs.getBigDecimal(5), rs.getBigDecimal(6),
                        rs.getBigDecimal(7), rs.getBigDecimal(8),
                        rs.getLong(9)),
                shopId, like, like));
    }

    /** Grid columns for the Parts Groups list. group_id is the legacy
     *  business key (user-visible, like a vendor code), not a surrogate
     *  key; the shop-scoped (shop_id, group_id) primary key is the tie
     *  breaker. */
    public static List<ListGrid.Column> listColumns() {
        return List.of(
                new ListGrid.Column("groupId", "Group", "text", "g.group_id"),
                new ListGrid.Column("description", "Description", "text",
                        "g.description"),
                new ListGrid.Column("markup", "Markup", "text",
                        "CASE WHEN g.use_markup THEN 'yes' ELSE 'no' END"),
                new ListGrid.Column("percent1", "%1", "number", "g.percent1"),
                new ListGrid.Column("bPrice", "B", "number", "g.b_price"),
                new ListGrid.Column("cPrice", "C", "number", "g.c_price"),
                new ListGrid.Column("dPrice", "D", "number", "g.d_price"),
                new ListGrid.Column("partCount", "Parts", "number",
                        "(SELECT COUNT(*) FROM parts p"
                        + " WHERE p.group_id = g.group_id)"));
    }

    /** Paged group list: COUNT and rows share ONE predicate, sorting
     *  applies before LIMIT. */
    public ListGrid.Page<GroupRow> gridPage(int page, int size,
                                            Map<String, String> form) {
        int limit = ListGrid.size(size);
        var columns = listColumns();
        var sort = ListGrid.sort(form, columns, "description");
        var filters = ListGrid.filters(form, columns);
        String order = ListGrid.orderBy(columns, sort, "g.group_id");
        String like = "%" + (form.get("q") == null ? "" : form.get("q").trim()) + "%";
        String predicate = " WHERE g.shop_id = ?"
                + " AND (g.group_id LIKE ? OR g.description LIKE ?)"
                + filters.sql();
        List<Object> args = new ArrayList<>(List.of(shopId, like, like));
        args.addAll(filters.args());
        return db.inTx(conn -> {
            Long n = EngineDb.querySingle(conn,
                    "SELECT COUNT(*) FROM part_groups g" + predicate,
                    rs -> rs.getLong(1), args.toArray());
            long total = n == null ? 0 : n;
            int actual = ListGrid.page(page, total, limit);
            List<Object> params = new ArrayList<>(args);
            params.add(limit);
            params.add((long) (actual - 1) * limit);
            List<GroupRow> rows = EngineDb.queryList(conn,
                    "SELECT g.group_id, g.description, g.update_flag,"
                    + " g.use_markup, g.percent1, g.b_price, g.c_price,"
                    + " g.d_price," + columns.get(7).sql()
                    + " FROM part_groups g" + predicate
                    + " ORDER BY " + order + " LIMIT ? OFFSET ?",
                    rs -> new GroupRow(rs.getString(1), rs.getString(2),
                            rs.getBoolean(3), rs.getBoolean(4),
                            rs.getBigDecimal(5), rs.getBigDecimal(6),
                            rs.getBigDecimal(7), rs.getBigDecimal(8),
                            rs.getLong(9)),
                    params.toArray());
            return new ListGrid.Page<>(rows, total, actual, limit);
        });
    }

    public GroupDetail get(String groupId) {
        return db.inTx(conn -> EngineDb.querySingle(conn,
                "SELECT group_id, description, update_flag, use_markup,"
                + " min1, max1, percent1, min2, max2, percent2,"
                + " min3, max3, percent3, min4, max4, percent4,"
                + " min5, max5, percent5, b_price, c_price, d_price"
                + " FROM part_groups WHERE shop_id = ? AND group_id = ?",
                rs -> new GroupDetail(rs.getString(1), rs.getString(2),
                        rs.getBoolean(3), rs.getBoolean(4),
                        rs.getBigDecimal(5), rs.getBigDecimal(6),
                        rs.getBigDecimal(7), rs.getBigDecimal(8),
                        rs.getBigDecimal(9), rs.getBigDecimal(10),
                        rs.getBigDecimal(11), rs.getBigDecimal(12),
                        rs.getBigDecimal(13), rs.getBigDecimal(14),
                        rs.getBigDecimal(15), rs.getBigDecimal(16),
                        rs.getBigDecimal(17), rs.getBigDecimal(18),
                        rs.getBigDecimal(19), rs.getBigDecimal(20),
                        rs.getBigDecimal(21), rs.getBigDecimal(22)),
                shopId, groupId));
    }

    /** Upsert one group (legacy frmPartsGroupsUpdateSub save). */
    public void save(String groupId, String description, boolean updateFlag,
                     boolean useMarkup, BigDecimal[] bands,
                     BigDecimal bPrice, BigDecimal cPrice,
                     BigDecimal dPrice) {
        String id = groupId == null ? "" : groupId.trim();
        if (id.isEmpty()) {
            throw new ErrsException.Validation("group id required");
        }
        // FX-sweep-parts F4: widths are identical in errs_db_2 and
        // portable-v1.sql (group_id/description VARCHAR(50)); the
        // numeric bands/prices carry DECIMAL(9,4)/(19,4) column widths.
        cap(id, 50, "group id");
        String desc = trim(description);
        cap(desc, 50, "group description");
        String[] kind = {"min", "max", "percent"};
        for (int i = 0; i < 5; i++) {
            capWidth(bands[i * 3], RANGE_MAX, kind[0] + (i + 1));
            capWidth(bands[i * 3 + 1], RANGE_MAX, kind[1] + (i + 1));
            capWidth(bands[i * 3 + 2], PCT_MAX, kind[2] + (i + 1));
        }
        capWidth(bPrice, PCT_MAX, "b price");
        capWidth(cPrice, PCT_MAX, "c price");
        capWidth(dPrice, PCT_MAX, "d price");
        db.inTx(conn -> {
            EngineDb.exec(conn,
                "INSERT INTO part_groups (group_id, shop_id, description,"
                + " update_flag, use_markup, min1, max1, percent1,"
                + " min2, max2, percent2, min3, max3, percent3,"
                + " min4, max4, percent4, min5, max5, percent5,"
                + " b_price, c_price, d_price) VALUES (?,?,?,?,?,"
                + " ?,?,?,?,?, ?,?,?,?,?, ?,?,?,?,?, ?,?,?)"
                + " ON DUPLICATE KEY UPDATE description=VALUES(description),"
                + " update_flag=VALUES(update_flag),"
                + " use_markup=VALUES(use_markup),"
                + " min1=VALUES(min1), max1=VALUES(max1),"
                + " percent1=VALUES(percent1), min2=VALUES(min2),"
                + " max2=VALUES(max2), percent2=VALUES(percent2),"
                + " min3=VALUES(min3), max3=VALUES(max3),"
                + " percent3=VALUES(percent3), min4=VALUES(min4),"
                + " max4=VALUES(max4), percent4=VALUES(percent4),"
                + " min5=VALUES(min5), max5=VALUES(max5),"
                + " percent5=VALUES(percent5), b_price=VALUES(b_price),"
                + " c_price=VALUES(c_price), d_price=VALUES(d_price)",
                id, shopId, desc, updateFlag, useMarkup,
                bands[0], bands[1], bands[2], bands[3], bands[4],
                bands[5], bands[6], bands[7], bands[8], bands[9],
                bands[10], bands[11], bands[12], bands[13], bands[14],
                nz(bPrice), nz(cPrice), nz(dPrice));
            return id;
        });
    }

    /** Hard delete (legacy group forms delete; parts keep the dangling
     *  group_id reference — legacy tolerated that, e.g. 'GR'). */
    public void delete(String groupId) {
        db.inTx(conn -> {
            Long n = EngineDb.querySingle(conn,
                    "SELECT COUNT(*) FROM part_groups"
                    + " WHERE shop_id = ? AND group_id = ?",
                    rs -> rs.getLong(1), shopId, groupId);
            if (n == null || n == 0) {
                throw new ErrsException.NotFound(
                        "unknown group id " + groupId);
            }
            EngineDb.exec(conn, "DELETE FROM part_groups"
                    + " WHERE shop_id = ? AND group_id = ?",
                    shopId, groupId);
            return n;
        });
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    private static String trim(String s) {
        return s == null ? "" : s.trim();
    }

    /** FX-sweep-parts F4: exactly-at-width is accepted; over-width is a
     *  Validation (MariaDB strict mode would raise 1406 -> Invariant). */
    private static String cap(String s, int max, String field) {
        if (s != null && s.length() > max) {
            throw new ErrsException.Validation(
                    field + " too long (max " + max + " characters)");
        }
        return s;
    }

    /** FX-sweep-parts F4 numeric column widths: min/max bands are
     *  DECIMAL(19,4), percent bands and ABCD prices DECIMAL(9,4); the
     *  comparison is on the absolute value (both signs overflow the
     *  signed columns). Exactly-at-max stays accepted. */
    private static final BigDecimal PCT_MAX = new BigDecimal("99999.9999");
    private static final BigDecimal RANGE_MAX =
            new BigDecimal("999999999999999.9999");

    private static void capWidth(BigDecimal v, BigDecimal max, String field) {
        if (v != null && v.abs().compareTo(max) > 0) {
            throw new ErrsException.Validation(
                    field + " too large (max " + max.toPlainString() + ")");
        }
    }
}
