package net.errs.engine;

import java.sql.Connection;
import java.sql.SQLException;

/** Optional actor context from an authenticated frontend. */
public final class EngineAudit {
    private EngineAudit() {}
    public record Actor(long shopId, long userId, String action, String target) {}
    private static final ThreadLocal<Actor> ACTOR = new ThreadLocal<>();
    public static void bind(Actor actor) { ACTOR.set(actor); }
    public static void clear() { ACTOR.remove(); }
    static void append(Connection conn) throws SQLException {
        Actor actor=ACTOR.get();
        if(actor==null)return;
        try(var ps=conn.prepareStatement("INSERT INTO errs_audit_events (shop_id,actor_user_id,action,target) VALUES (?,?,?,?)")){
            ps.setLong(1,actor.shopId());ps.setLong(2,actor.userId());
            ps.setString(3,actor.action());ps.setString(4,actor.target());ps.executeUpdate();
        }
    }
}
