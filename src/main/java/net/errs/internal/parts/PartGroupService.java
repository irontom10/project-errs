package net.errs.internal.parts;

import java.math.BigDecimal;
import java.util.List;
import javax.sql.DataSource;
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
        if (id.length() > 50) {
            throw new ErrsException.Validation(
                    "group id must be 50 characters or fewer");
        }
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
                id, shopId, trim(description), updateFlag, useMarkup,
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
                throw new ErrsException.Validation(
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
}
