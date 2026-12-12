package net.errs.common.web;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import net.errs.engine.EngineDb;
import net.errs.engine.ErrsException;

/** User-facing name/code lookup. Never silently pick an ambiguous record.
 * SQL expressions and table names are fixed by the kind whitelist. */
public final class RecordNames {
    private RecordNames() {}
    private record Kind(String table,String key,String label,String code,String predicate) {}
    private static Kind kind(String value) {
        return switch(value) {
            case "vendor" -> new Kind("vendors","vendor_id","name","vendor_code","1=1");
            case "customer" -> new Kind("customers","customer_id",
                    "COALESCE(NULLIF(TRIM(company_name),''),NULLIF(TRIM(CONCAT_WS(' ',first_name,last_name)),''),'Unnamed customer')",
                    null,"deleted_at IS NULL");
            case "category" -> new Kind("part_categories","category_id","name","category_code","1=1");
            case "labor" -> new Kind("labor_codes","labor_code_id","title","code","1=1");
            default -> throw new ErrsException.Validation("Unknown record type");
        };
    }
    public static Long resolve(Connection c,String type,String value) throws SQLException {
        if(value == null || value.isBlank()) return null;
        Kind k=kind(type);
        String input=value.trim();
        if(k.code()!=null) {
            var codes=EngineDb.queryList(c,"SELECT "+k.key()+" FROM "+k.table()+" WHERE "+k.predicate()
                    +" AND "+k.code()+" = ? LIMIT 2",rs->rs.getLong(1),input);
            if(codes.size()==1) return codes.get(0);
            if(codes.size()>1) throw new ErrsException.Validation("Ambiguous "+type+" code");
        }
        var names=EngineDb.queryList(c,"SELECT "+k.key()+" FROM "+k.table()+" WHERE "+k.predicate()
                +" AND "+k.label()+" = ? LIMIT 2",rs->rs.getLong(1),input);
        if(names.isEmpty()) throw new ErrsException.Validation("No matching "+type+" name or code");
        if(names.size()>1) throw new ErrsException.Validation("Ambiguous "+type+" name; select the record from its maintenance list or use a unique code");
        return names.get(0);
    }
    public static Long resolveOrInternal(Connection c,String type,String name,Long internal) throws SQLException {
        return name != null && !name.isBlank() ? resolve(c,type,name) : internal;
    }
    public static String label(Connection c,String type,long id) throws SQLException {
        Kind k=kind(type);
        String name=EngineDb.querySingle(c,"SELECT "+k.label()+" FROM "+k.table()
                +" WHERE "+k.key()+" = ? AND "+k.predicate(),rs->rs.getString(1),id);
        return name == null || name.isBlank() ? "Unnamed "+type : name;
    }
}
