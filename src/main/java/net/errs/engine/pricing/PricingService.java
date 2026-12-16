package net.errs.engine.pricing;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.errs.engine.EngineDb;
import net.errs.engine.ErrsException;
import net.errs.engine.Money;

/** Resolve prices only when explicitly requested; never reprice existing lines. */
public final class PricingService {
    public record Tier(BigDecimal costFrom, BigDecimal markupPercent) {}
    public record Profile(String laborLevel, String partsLevel, BigDecimal negotiatedRate) {}
    public record Level(String mode, BigDecimal laborRate) {}
    public record Contract(long partId, String number, BigDecimal unitPrice) {}
    public record Quote(BigDecimal price, BigDecimal cost, Long vendorId,
                        String level, String source) {}
    private final EngineDb db;
    private final long shopId;

    public PricingService(EngineDb db, long shopId) {
        this.db = db;
        this.shopId = shopId;
    }

    public static String levelCode(String value) {
        if (!List.of("A", "B", "C", "D").contains(value == null ? "" : value))
            throw new ErrsException.Validation("Choose pricing level A, B, C or D");
        return value;
    }

    private static BigDecimal bounded(BigDecimal value, String label) {
        if (value == null || value.signum() < 0 || value.scale() > 4
                || value.scale() < 0 || value.precision() - value.scale() > 12)
            throw new ErrsException.Validation("Invalid " + label);
        return value;
    }

    /** QA-8/F15: edge validation for the pricing-page cost calculator.
     *  Same bound as every downstream consumer, so an invalid cost is a
     *  400 whether or not a matrix is configured. Null passes through. */
    public static void validateCost(BigDecimal value) {
        if (value != null) {
            bounded(value, "cost");
        }
    }

    /** Each threshold is inclusive; the last tier is open ended. */
    public static BigDecimal markup(BigDecimal cost, List<Tier> tiers) {
        return stackedMarkup(cost, List.of(tiers));
    }

    /** Add the active percentages of every configured matrix against the
     * same acquisition cost. At each merged threshold, retain the greatest
     * earlier selling-price endpoint to prevent a price inversion. Round
     * only once, after combining percentages and applying that floor. */
    public static BigDecimal stackedMarkup(BigDecimal cost, List<List<Tier>> matrices) {
        bounded(cost, "cost");
        if (matrices.isEmpty())
            throw new ErrsException.Validation("At least one markup matrix required");
        return Money.round2(markupExact(cost, matrices));
    }

    /** Vendor normalization precedes the additive retail markup stage.
     * Retain full decimal precision between stages; only round the sale. */
    public static BigDecimal vendorAdjustedPrice(BigDecimal cost, List<Tier> vendor,
                                                  List<List<Tier>> retail) {
        return Money.round2(markupExact(vendorBasis(cost, vendor), retail));
    }

    public static BigDecimal vendorBasis(BigDecimal cost, List<Tier> vendor) {
        bounded(cost, "cost");
        return vendor.isEmpty() ? cost : markupExact(cost, List.of(vendor));
    }

    private static BigDecimal markupExact(BigDecimal cost, List<List<Tier>> matrices) {
        if (matrices.isEmpty()) return cost;
        var thresholds = new java.util.TreeSet<BigDecimal>();
        for (var matrix : matrices) {
            validateTiers(matrix);
            for (Tier tier : matrix) thresholds.add(tier.costFrom());
        }
        BigDecimal floor = BigDecimal.ZERO;
        BigDecimal multiplier = BigDecimal.ONE;
        for (BigDecimal threshold : thresholds) {
            if (threshold.compareTo(cost) > 0) break;
            floor = floor.max(threshold.multiply(multiplier));
            BigDecimal total = BigDecimal.ZERO;
            for (var matrix : matrices) {
                BigDecimal percent = BigDecimal.ZERO;
                for (Tier tier : matrix) {
                    if (tier.costFrom().compareTo(threshold) > 0) break;
                    percent = tier.markupPercent();
                }
                total = total.add(percent);
            }
            multiplier = BigDecimal.ONE.add(total.movePointLeft(2));
        }
        return cost.multiply(multiplier).max(floor);
    }

    public static void validateTiers(List<Tier> tiers) {
        if (tiers.isEmpty() || tiers.size() > 100 || tiers.get(0).costFrom().signum() != 0)
            throw new ErrsException.Validation("Matrix must start at zero and contain 1–100 tiers");
        BigDecimal previous = null;
        for (Tier t : tiers) {
            bounded(t.costFrom(), "tier threshold");
            bounded(t.markupPercent(), "markup percentage");
            if (t.markupPercent().compareTo(new BigDecimal("10000")) > 0
                    || previous != null && t.costFrom().compareTo(previous) <= 0)
                throw new ErrsException.Validation("Thresholds must increase; markup must be 0–10000%");
            previous = t.costFrom();
        }
    }

    public static List<Tier> parseMatrix(String text) {
        List<Tier> tiers = new ArrayList<>();
        if (text == null || text.isBlank()) return tiers;
        for (String line : text.split("\\R")) {
            if (line.isBlank()) continue;
            String[] fields = line.trim().split("[,\\s]+");
            if (fields.length != 2)
                throw new ErrsException.Validation("Each tier requires minimum cost and markup percent");
            tiers.add(new Tier(Money.parse(fields[0]), Money.parse(fields[1])));
        }
        validateTiers(tiers);
        return tiers;
    }

    public boolean installed() {
        return db.inTx(conn -> {
            try {
                EngineDb.querySingle(conn, "SELECT COUNT(*) FROM pricing_levels WHERE shop_id = ?",
                        rs -> rs.getLong(1), shopId);
                return true;
            } catch (SQLException e) {
                if (e.getErrorCode() == 1146 || "42S02".equals(e.getSQLState())) return false;
                throw e;
            }
        });
    }

    private void lockShop(Connection c) throws SQLException {
        if (EngineDb.querySingle(c, "SELECT shop_id FROM shops WHERE shop_id = ? FOR UPDATE",
                rs -> rs.getLong(1), shopId) == null)
            throw new ErrsException.NotFound("Shop not found");
    }

    private void requireSubject(Connection c, String scope, long subject) throws SQLException {
        String sql = switch (scope) {
            case "level" -> null;
            case "customer" -> "SELECT customer_id FROM customers WHERE customer_id = ? AND deleted_at IS NULL";
            case "vendor" -> "SELECT vendor_id FROM vendors WHERE vendor_id = ?";
            case "category" -> "SELECT category_id FROM part_categories WHERE category_id = ?";
            default -> throw new ErrsException.Validation("Unknown matrix scope");
        };
        if (sql == null) {
            if (subject != 0) throw new ErrsException.Validation("Level matrix uses subject 0");
        } else if (subject <= 0 || EngineDb.querySingle(c, sql, rs -> rs.getLong(1), subject) == null) {
            throw new ErrsException.NotFound("Pricing subject not found");
        }
    }

    private Profile profile(Connection c, long customerId) throws SQLException {
        Profile p = EngineDb.querySingle(c, "SELECT labor_level, parts_level, negotiated_rate"
                + " FROM customer_pricing WHERE shop_id = ? AND customer_id = ?",
                rs -> new Profile(rs.getString(1), rs.getString(2), rs.getBigDecimal(3)),
                shopId, customerId);
        return p == null ? new Profile("A", "A", null) : p;
    }
    public Profile profile(long customerId) {
        return db.inTx(c -> { requireSubject(c, "customer", customerId); return profile(c, customerId); });
    }
    public void saveProfile(long customerId, String labor, String parts, BigDecimal rate) {
        levelCode(labor); levelCode(parts);
        if (rate != null) bounded(rate, "negotiated rate");
        db.inTx(c -> {
            lockShop(c); requireSubject(c, "customer", customerId);
            EngineDb.exec(c, "INSERT INTO customer_pricing (shop_id, customer_id, labor_level, parts_level, negotiated_rate)"
                    + " VALUES (?, ?, ?, ?, ?) ON DUPLICATE KEY UPDATE labor_level=VALUES(labor_level),"
                    + " parts_level=VALUES(parts_level), negotiated_rate=VALUES(negotiated_rate)",
                    shopId, customerId, labor, parts, rate);
            return null;
        });
    }

    private Level level(Connection c, String code) throws SQLException {
        Level value = EngineDb.querySingle(c, "SELECT pricing_mode, labor_rate FROM pricing_levels"
                + " WHERE shop_id = ? AND level_code = ?",
                rs -> new Level(rs.getString(1), rs.getBigDecimal(2)), shopId, levelCode(code));
        return value == null ? new Level("fixed", null) : value;
    }
    public Level level(String code) { return db.inTx(c -> level(c, code)); }
    public void saveLevel(String code, String mode, BigDecimal rate) {
        levelCode(code);
        if (!List.of("fixed", "markup").contains(mode == null ? "" : mode))
            throw new ErrsException.Validation("Choose fixed or markup");
        if (rate != null) bounded(rate, "labor rate");
        db.inTx(c -> {
            lockShop(c);
            if ("markup".equals(mode) && matrix(c, code, "level", 0).isEmpty())
                throw new ErrsException.Validation("Save the level markup matrix first");
            EngineDb.exec(c, "INSERT INTO pricing_levels (shop_id, level_code, pricing_mode, labor_rate)"
                    + " VALUES (?, ?, ?, ?) ON DUPLICATE KEY UPDATE pricing_mode=VALUES(pricing_mode),"
                    + " labor_rate=VALUES(labor_rate)", shopId, code, mode, rate);
            return null;
        });
    }

    private List<Tier> matrix(Connection c, String level, String scope, long subject) throws SQLException {
        return EngineDb.queryList(c, "SELECT cost_from, markup_percent FROM pricing_matrix_tiers"
                + " WHERE shop_id = ? AND level_code = ? AND scope_kind = ? AND subject_id = ?"
                + " ORDER BY cost_from", rs -> new Tier(rs.getBigDecimal(1), rs.getBigDecimal(2)),
                shopId, level, scope, subject);
    }
    public List<Tier> matrix(String level, String scope, long subject) {
        return db.inTx(c -> { requireSubject(c, scope, subject); return matrix(c, levelCode(level), scope, subject); });
    }
    public void saveMatrix(String level, String scope, long subject, List<Tier> tiers) {
        levelCode(level);
        if (!tiers.isEmpty()) validateTiers(tiers);
        db.inTx(c -> {
            lockShop(c); requireSubject(c, scope, subject);
            if (tiers.isEmpty() && "level".equals(scope) && "markup".equals(level(c, level).mode()))
                throw new ErrsException.Validation("Switch level to fixed pricing before removing its matrix");
            EngineDb.exec(c, "DELETE FROM pricing_matrix_tiers WHERE shop_id = ? AND level_code = ?"
                    + " AND scope_kind = ? AND subject_id = ?", shopId, level, scope, subject);
            for (Tier t : tiers) EngineDb.exec(c, "INSERT INTO pricing_matrix_tiers"
                    + " (shop_id, level_code, scope_kind, subject_id, cost_from, markup_percent)"
                    + " VALUES (?, ?, ?, ?, ?, ?)", shopId, level, scope, subject, t.costFrom(), t.markupPercent());
            return null;
        });
    }

    public List<Contract> contracts(long customerId) {
        return db.inTx(c -> {
            requireSubject(c, "customer", customerId);
            return EngineDb.queryList(c, "SELECT cp.part_id, p.part_number, cp.unit_price"
                    + " FROM customer_contract_prices cp JOIN parts p ON p.part_id = cp.part_id"
                    + " WHERE cp.shop_id = ? AND cp.customer_id = ? ORDER BY p.part_number",
                    rs -> new Contract(rs.getLong(1), rs.getString(2), rs.getBigDecimal(3)), shopId, customerId);
        });
    }
    public void saveContract(long customerId, String partNumber, BigDecimal price) {
        if (price != null) bounded(price, "contract price");
        db.inTx(c -> {
            lockShop(c); requireSubject(c, "customer", customerId);
            Long partId = EngineDb.querySingle(c, "SELECT part_id FROM parts WHERE part_number = ?",
                    rs -> rs.getLong(1), partNumber);
            if (partId == null) throw new ErrsException.NotFound("Part number not found");
            if (price == null) EngineDb.exec(c, "DELETE FROM customer_contract_prices"
                    + " WHERE shop_id = ? AND customer_id = ? AND part_id = ?", shopId, customerId, partId);
            else EngineDb.exec(c, "INSERT INTO customer_contract_prices (shop_id, customer_id, part_id, unit_price)"
                    + " VALUES (?, ?, ?, ?) ON DUPLICATE KEY UPDATE unit_price=VALUES(unit_price)",
                    shopId, customerId, partId, price);
            return null;
        });
    }

    public long customerOf(String kind, long id) {
        String table = switch (kind) {
            case "wo" -> "work_orders";
            case "estimate" -> "estimates";
            default -> throw new ErrsException.Validation("Unknown document type");
        };
        String key = "wo".equals(kind) ? "work_order_id" : "estimate_id";
        return db.inTx(c -> {
            Long customer = EngineDb.querySingle(c, "SELECT customer_id FROM " + table
                    + " WHERE " + key + " = ? AND shop_id = ? FOR UPDATE",
                    rs -> rs.getLong(1), id, shopId);
            if (customer == null) throw new ErrsException.NotFound("Document not found");
            return customer;
        });
    }

    private void requireInstalled() {
        if (!installed()) throw new ErrsException.State("Apply pricing migration 013 or enter an explicit price");
    }

    public Quote labor(long customerId, Long laborCodeId) {
        requireInstalled();
        return db.inTx(c -> {
            requireSubject(c, "customer", customerId);
            Profile p = profile(c, customerId);
            String lv = p.laborLevel();
            if (p.negotiatedRate() != null) return new Quote(p.negotiatedRate(), null, null, lv, "customer negotiated");
            if (laborCodeId != null) {
                BigDecimal codeRate = EngineDb.querySingle(c, "SELECT lp.hourly_rate FROM labor_prices lp"
                        + " JOIN price_levels pl ON pl.price_level_id = lp.price_level_id"
                        + " WHERE pl.shop_id = ? AND pl.code = ? AND lp.labor_code_id = ?",
                        rs -> rs.getBigDecimal(1), shopId, lv, laborCodeId);
                if (codeRate != null) return new Quote(codeRate, null, null, lv, "labor code");
                BigDecimal track = EngineDb.querySingle(c, "SELECT t.labor_rate FROM labor_codes lc"
                        + " JOIN labor_track_types t ON t.track_id = lc.track_id AND t.shop_id = ?"
                        + " WHERE lc.labor_code_id = ? AND t.labor_rate > 0",
                        rs -> rs.getBigDecimal(1), shopId, laborCodeId);
                if (track != null) return new Quote(track, null, null, lv, "labor track");
            }
            BigDecimal rate = level(c, lv).laborRate();
            if (rate != null) return new Quote(rate, null, null, lv, "level default");
            String legacy = null;
            try {
                legacy = EngineDb.querySingle(c, "SELECT pref_value FROM shop_preferences"
                        + " WHERE shop_id = ? AND pref_key = ?", rs -> rs.getString(1), shopId, "laborRate" + lv);
            } catch (SQLException e) { if (e.getErrorCode() != 1146 && !"42S02".equals(e.getSQLState())) throw e; }
            if (legacy != null && !legacy.isBlank())
                return new Quote(bounded(Money.parse(legacy), "labor rate"), null, null, lv, "company default");
            throw new ErrsException.Validation("No configured labor rate; enter a rate or configure pricing");
        });
    }

    public Quote partNumber(long customerId, String number, Long vendorId, BigDecimal suppliedCost) {
        return db.inTx(c -> {
            Long part = EngineDb.querySingle(c, "SELECT part_id FROM parts WHERE part_number = ?",
                    rs -> rs.getLong(1), number);
            if (part == null) throw new ErrsException.NotFound("Part number not found");
            return part(customerId, part, vendorId, suppliedCost);
        });
    }

    public Quote part(long customerId, Long partId, Long vendorId, BigDecimal suppliedCost) {
        requireInstalled();
        if (partId == null) throw new ErrsException.Validation("Select a catalog part or enter a manual price");
        if (suppliedCost != null) bounded(suppliedCost, "unit cost");
        return db.inTx(c -> {
            requireSubject(c, "customer", customerId);
            Profile p = profile(c, customerId);
            String lv = p.partsLevel();
            Map<String, Object> item = EngineDb.queryRow(c, "SELECT part_id, category_id FROM parts WHERE part_id = ?", partId);
            if (item == null) throw new ErrsException.NotFound("Part not found");
            Long category = item.get("category_id") == null ? null : ((Number)item.get("category_id")).longValue();
            Long vendor = vendorId;
            BigDecimal cost = suppliedCost;
            if (vendor != null) requireSubject(c, "vendor", vendor);
            if (vendor == null) {
                var vendors = EngineDb.queryList(c, "SELECT DISTINCT vendor_id FROM vendor_parts"
                        + " WHERE part_id = ? ORDER BY vendor_id LIMIT 2", rs -> rs.getLong(1), partId);
                if (vendors.size() == 1) vendor = vendors.get(0);
                else if (vendors.size() > 1)
                    throw new ErrsException.Validation("Multiple vendors: specify the actual vendor by name or code");
            }
            if (cost == null && vendor != null) {
                cost = EngineDb.querySingle(c, "SELECT last_unit_cost FROM vendor_parts"
                        + " WHERE part_id = ? AND vendor_id = ? AND last_unit_cost > 0"
                        + " ORDER BY updated_at DESC, vendor_part_id DESC LIMIT 1",
                        rs -> rs.getBigDecimal(1), partId, vendor);
            }
            if (cost == null)
                throw new ErrsException.Validation("No acquisition cost; enter the actual unit cost");
            bounded(cost, "unit cost");
            BigDecimal contract = EngineDb.querySingle(c, "SELECT unit_price FROM customer_contract_prices"
                    + " WHERE shop_id = ? AND customer_id = ? AND part_id = ?",
                    rs -> rs.getBigDecimal(1), shopId, customerId, partId);
            if (contract != null) return new Quote(contract, cost, vendor, lv, "contract price");
            List<List<Tier>> matrices = new ArrayList<>();
            List<String> sources = new ArrayList<>();
            if ("markup".equals(level(c, lv).mode())) {
                var tiers = matrix(c, lv, "level", 0);
                if (tiers.isEmpty()) throw new ErrsException.Validation("Missing level markup matrix");
                matrices.add(tiers);
                sources.add("level");
            }
            if (category != null) {
                var tiers = matrix(c, lv, "category", category);
                if (!tiers.isEmpty()) {
                    matrices.add(tiers);
                    sources.add("category " + category);
                }
            }
            List<Tier> vendorTiers = vendor == null ? List.of()
                    : matrix(c, lv, "vendor", vendor);
            var customerTiers = matrix(c, lv, "customer", customerId);
            if (!customerTiers.isEmpty()) {
                matrices.add(customerTiers);
                sources.add("customer " + customerId);
            }
            if (!matrices.isEmpty() || !vendorTiers.isEmpty()) {
                BigDecimal basis = vendorBasis(cost, vendorTiers);
                String source = vendorTiers.isEmpty() ? "" :
                        "vendor basis " + basis.stripTrailingZeros().toPlainString() + "; ";
                source += matrices.isEmpty() ? "no retail markup"
                        : "markup: " + String.join(" + ", sources);
                return new Quote(vendorAdjustedPrice(cost, vendorTiers, matrices),
                        cost, vendor, lv, source);
            }
            // Fixed retail is the fallback only when no active matrix applies.
            BigDecimal fixed = EngineDb.querySingle(c, "SELECT pp.unit_price FROM part_prices pp"
                    + " JOIN price_levels pl ON pl.price_level_id = pp.price_level_id"
                    + " WHERE pl.shop_id = ? AND pl.code = ? AND pp.part_id = ?",
                    rs -> rs.getBigDecimal(1), shopId, lv, partId);
            if (fixed == null || fixed.signum() <= 0)
                throw new ErrsException.Validation("No positive fixed price for level " + lv + "; enter a manual price");
            return new Quote(fixed, cost, vendor, lv, "fixed retail");
        });
    }

    public void snapshot(String kind, long lineId, Quote q) {
        db.inTx(c -> {
            EngineDb.exec(c, "INSERT INTO pricing_decisions (shop_id, line_kind, line_id, level_code,"
                    + " price_source, vendor_id, unit_cost, unit_price) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                    shopId, kind, lineId, q.level(), q.source(), q.vendorId(), q.cost(), q.price());
            return null;
        });
    }
    public Quote decision(String kind, long lineId) {
        return db.inTx(c -> {
            try {
                return EngineDb.querySingle(c, "SELECT unit_price, unit_cost, vendor_id, level_code, price_source"
                        + " FROM pricing_decisions WHERE shop_id = ? AND line_kind = ? AND line_id = ?",
                        rs -> new Quote(rs.getBigDecimal(1), rs.getBigDecimal(2),
                                rs.getObject(3) == null ? null : rs.getLong(3), rs.getString(4), rs.getString(5)),
                        shopId, kind, lineId);
            } catch (SQLException e) { if (e.getErrorCode() == 1146 || "42S02".equals(e.getSQLState())) return null; throw e; }
        });
    }
}
