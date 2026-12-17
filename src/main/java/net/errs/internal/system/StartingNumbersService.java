package net.errs.internal.system;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import net.errs.common.web.ShopContext;
import net.errs.engine.EngineAudit;
import net.errs.engine.EngineDb;
import net.errs.engine.ErrsException;
import org.springframework.stereotype.Service;

/**
 * frmStartWONumber / tblStartingNumbers parity (round-8 lane):
 * document-number setup (kb/03-db-schema-raw.sql:1016 NumberID /
 * Workorders / Estimates / Vehicles / Employees / Customers /
 * QQNumbers / OCSales; corpus 20809-20860 form). ERRS keeps the
 * legacy kinds that have a counterpart (workorders, estimates,
 * customers, vehicles, employees; ocsales for counter sales) on the
 * migration-0020 starting_numbers table.
 *
 * <p>The configured start never regresses existing data: the
 * effective next number is {@code max(start_value, MAX(data)+1)}
 * (WorkOrderViewService.nextTicketNumber), and imported identifiers
 * survive untouched. Updates are atomic upserts on the
 * (shop_id, kind) primary key; derivation takes the row lock so
 * concurrent numbering serializes per shop, with the unique
 * (shop_id, work_order_number) key as the final guard.</p>
 */
@Service
public class StartingNumbersService {

    /** Legacy tblStartingNumbers kinds with an ERRS counterpart. */
    public static final List<String> KINDS = List.of(
            "workorders", "estimates", "customers", "vehicles",
            "employees", "ocsales");

    /** One kind row: configured start + effective next number. */
    public record Row(String kind, long startValue, Long effectiveNext) {}

    private final javax.sql.DataSource ds;
    private final ShopContext shop;

    public StartingNumbersService(javax.sql.DataSource ds,
                                  ShopContext shop) {
        this.ds = ds;
        this.shop = shop;
    }

    /** Configured start for a kind (1 when never set). */
    public long start(String kind) {
        requireKind(kind);
        try (Connection conn = ds.getConnection()) {
            Long v = EngineDb.querySingle(conn,
                    "SELECT start_value FROM starting_numbers"
                    + " WHERE shop_id = ? AND kind = ?",
                    rs -> rs.getLong(1), shop.shopId(), kind);
            return v == null ? 1L : v;
        } catch (SQLException e) {
            throw new ErrsException.Invariant("starting number read failed", e);
        }
    }

    /** Atomic upsert; audited. Legacy form contract: a number is
     *  required and must fit the legacy Long Integer range. */
    public void set(String kind, long value) {
        requireKind(kind);
        if (value < 0 || value > 9_999_999_999L) {
            throw new ErrsException.Validation(
                    "Starting number must be between 0 and"
                    + " 9999999999.");
        }
        try (Connection conn = ds.getConnection()) {
            Long prior = EngineDb.querySingle(conn,
                    "SELECT start_value FROM starting_numbers"
                    + " WHERE shop_id = ? AND kind = ?",
                    rs -> rs.getLong(1), shop.shopId(), kind);
            EngineDb.exec(conn,
                    "INSERT INTO starting_numbers (shop_id, kind,"
                    + " start_value, updated_at)"
                    + " VALUES (?, ?, ?, NOW(6))"
                    + " ON DUPLICATE KEY UPDATE start_value = VALUES(start_value),"
                    + " updated_at = NOW(6)",
                    shop.shopId(), kind, value);
            EngineAudit.detail(conn, "STARTING_NUMBER",
                    "shop/" + shop.shopId() + "/" + kind,
                    "start=" + (prior == null ? 1L : prior.longValue()),
                    "start=" + value);
        } catch (SQLException e) {
            throw new ErrsException.Invariant(
                    "starting number write failed", e);
        }
    }

    /** All kinds with configured start; effectiveNext stays null
     *  (the data maximum is an engine concern per kind). */
    public List<Row> rows() {
        List<Row> out = new ArrayList<>();
        try (Connection conn = ds.getConnection()) {
            for (String kind : KINDS) {
                Long v = EngineDb.querySingle(conn,
                        "SELECT start_value FROM starting_numbers"
                        + " WHERE shop_id = ? AND kind = ?",
                        rs -> rs.getLong(1), shop.shopId(), kind);
                out.add(new Row(kind, v == null ? 1L : v, null));
            }
            return out;
        } catch (SQLException e) {
            throw new ErrsException.Invariant(
                    "starting number list failed", e);
        }
    }

    private static void requireKind(String kind) {
        if (kind == null || !KINDS.contains(kind)) {
            throw new ErrsException.Validation("Unknown number kind");
        }
    }
}
