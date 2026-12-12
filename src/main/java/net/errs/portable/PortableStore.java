package net.errs.portable;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.*;
import org.h2.tools.RunScript;

public final class PortableStore {
    private PortableStore() {}

    public static String dateFormat(java.time.LocalDateTime date, String pattern) {
        if (date == null) return null;
        return switch (pattern) {
            case "%Y-%m-%d" -> date.toLocalDate().toString();
            case "%c/%e/%Y" -> date.getMonthValue()+"/"+date.getDayOfMonth()+"/"+date.getYear();
            default -> throw new IllegalArgumentException("Unknown date format: " + pattern);
        };
    }

    static String url(Path home) {
        Path base = home.toAbsolutePath().normalize().resolve("shop");
        if (base.toString().contains(";")) throw new IllegalArgumentException("Invalid data path");
        return "jdbc:h2:file:" + base + OPTIONS;
    }

    static String experimentUrl() {
        return "jdbc:h2:mem:errs_" + java.util.UUID.randomUUID() + OPTIONS;
    }

    private static final String OPTIONS = ";MODE=MySQL;DATABASE_TO_LOWER=TRUE"
                + ";NON_KEYWORDS=VALUE,YEAR,MONTH,DAY,KEY,USER,POSITION,RANK";

    static void initialize(Connection c) throws SQLException, IOException {
        try (var s = c.createStatement();
             var r = s.executeQuery("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='public'")) {
            r.next();
            if (r.getInt(1) == 0) {
                try (var sql = new InputStreamReader(PortableStore.class.getResourceAsStream(
                        "/db/portable-v1.sql"), StandardCharsets.UTF_8)) {
                    RunScript.execute(c, sql);
                }
            }
        }
        try (var s = c.createStatement();
             var r = s.executeQuery("SELECT 1 FROM schema_migrations WHERE version='portable-v1'")) {
            if (!r.next()) throw new SQLException("Unsupported or incomplete portable database");
        }
        // Apply 011 to new shops and previous portable snapshots exactly once.
        try (var s=c.createStatement();
             var r=s.executeQuery("SELECT 1 FROM schema_migrations WHERE version='portable-auth-011'")) {
            if (!r.next()) {
                try (var sql = new InputStreamReader(PortableStore.class.getResourceAsStream(
                        "/db/portable-auth.sql"), StandardCharsets.UTF_8)) {
                    RunScript.execute(c, sql);
                }
                s.executeUpdate("INSERT INTO schema_migrations(version) VALUES ('portable-auth-011')");
            }
        }
    }
}
