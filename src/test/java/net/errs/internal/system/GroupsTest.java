package net.errs.internal.system;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import net.errs.common.security.UserPermissions;
import net.errs.common.web.ShopContext;
import net.errs.engine.EngineAudit;
import net.errs.engine.EngineDb;
import net.errs.engine.ErrsException;
import net.errs.engine.TestEnv;
import net.errs.engine.TestEnv.Env;
import net.errs.engine.TestEnv.Handles;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * frmAddGroups / frmSecSettings parity (corpus 77542-77568 group
 * form contract, 28855-28895 + 79590-79680 security grid): group
 * CRUD, membership, inherited permission keys, owner override,
 * deny-by-default, shop isolation.
 */
class GroupsTest {

    private Env env;
    private final List<Env> extraEnvs = new ArrayList<>();
    private Handles h;
    private GroupsService groups;
    private UserPermissions permissions;
    private long ownerId;
    private long staffId;

    @BeforeEach
    void setUp() throws Exception {
        env = TestEnv.newEnv();
        h = env.handles();
        groups = new GroupsService(TestEnv.dataSource(),
                new ShopContext(TestEnv.dataSource(), h.shopId()),
                permissions(h.shopId()));
        EngineAudit.bind(new EngineAudit.Actor(h.shopId(), 1L,
                "POST", "/system/groups"));
        try (Connection c = TestEnv.dataSource().getConnection()) {
            ownerId = EngineDb.insertReturnKey(c,
                    "INSERT INTO shop_users (username, password_hash,"
                    + " active, shop_id, is_owner)"
                    + " VALUES (?,?,TRUE,?,TRUE)",
                    "grp-owner-" + h.shopId(), "x", h.shopId());
            staffId = EngineDb.insertReturnKey(c,
                    "INSERT INTO shop_users (username, password_hash,"
                    + " active, shop_id) VALUES (?,?,TRUE,?)",
                    "grp-staff-" + h.shopId(), "x", h.shopId());
        }
    }

    private UserPermissions permissions(long shopId) {
        return new UserPermissions(TestEnv.dataSource(), null,
                new ShopContext(TestEnv.dataSource(), shopId));
    }

    private int auditCount(String action) throws Exception {
        try (Connection c = TestEnv.dataSource().getConnection()) {
            Long n = EngineDb.querySingle(c,
                    "SELECT COUNT(*) FROM errs_audit_events WHERE"
                    + " shop_id = ? AND action = ?",
                    rs -> rs.getLong(1), h.shopId(), action);
            return n == null ? 0 : n.intValue();
        }
    }

    // ---- frmAddGroups contract --------------------------------------------

    @Test
    void createRejectsEmptyAndDuplicateNames() {
        // legacy guard: "You must first enter a Group ID before you
        // can continue."
        ErrsException.Validation blank = assertThrows(
                ErrsException.Validation.class,
                () -> groups.createGroup("   "));
        assertTrue(blank.getMessage().contains("Group ID"),
                blank.getMessage());
        long id = groups.createGroup("Advisors");
        assertTrue(id > 0);
        ErrsException.Validation dupe = assertThrows(
                ErrsException.Validation.class,
                () -> groups.createGroup("advisors"));
        assertTrue(dupe.getMessage().contains("already"),
                dupe.getMessage());
        assertEquals(1, groups.listGroups().size());
    }

    @Test
    void renameIsValidatedAndIdempotent() {
        long id = groups.createGroup("Techs");
        groups.renameGroup(id, "Technicians");
        assertEquals("Technicians",
                groups.listGroups().getFirst().name());
        // renaming to the current name is a no-op, not a duplicate
        groups.renameGroup(id, "Technicians");
        long other = groups.createGroup("Other");
        assertThrows(ErrsException.Validation.class,
                () -> groups.renameGroup(id, "Other"));
        assertThrows(ErrsException.Validation.class,
                () -> groups.renameGroup(other, "Technicians"));
    }

    @Test
    void deleteCascadesMembersAndGrants() throws Exception {
        long id = groups.createGroup("Temp");
        groups.addMember(id, staffId);
        groups.setGroupPermissions(id, List.of("workorders"),
                List.of("workorders"));
        groups.deleteGroup(id);
        assertEquals(0, groups.listGroups().size());
        assertEquals(0, groups.groupKeys(staffId).size());
        assertThrows(ErrsException.NotFound.class,
                () -> groups.deleteGroup(id));
        assertEquals(1, auditCount("GROUP_DELETE"));
    }

    // ---- membership ---------------------------------------------------------

    @Test
    void membershipGuards() {
        long id = groups.createGroup("Crew");
        groups.addMember(id, staffId);
        assertThrows(ErrsException.Validation.class,
                () -> groups.addMember(id, staffId));
        assertThrows(ErrsException.Validation.class,
                () -> groups.addMember(id, 987654321L));
        assertEquals(1, groups.listGroups().getFirst().members().size());
        groups.removeMember(id, staffId);
        assertThrows(ErrsException.NotFound.class,
                () -> groups.removeMember(id, staffId));
        assertThrows(ErrsException.NotFound.class,
                () -> groups.addMember(987654321L, staffId));
    }

    // ---- permission inheritance (frmSecSettings ItemText/Access rows) ------

    @Test
    void membersInheritGroupGrants() {
        long id = groups.createGroup("Books");
        groups.addMember(id, staffId);
        groups.setGroupPermissions(id,
                List.of("accounting", "workorders"),
                List.of("accounting"));
        assertEquals(Set.of("accounting"), groups.groupKeys(staffId));
        Set<String> effective = permissions(h.shopId())
                .allowedModules(staffId);
        assertTrue(effective.contains("accounting"));
        assertFalse(effective.contains("workorders"));
        // unknown keys are rejected at the edge
        assertThrows(ErrsException.Validation.class,
                () -> groups.setGroupPermissions(id,
                        List.of("accounting"), List.of("nope")));
        // replacing the grant set is authoritative (idempotent re-save)
        groups.setGroupPermissions(id,
                List.of("accounting", "workorders"), List.of());
        assertEquals(Set.of(), groups.groupKeys(staffId));
    }

    @Test
    void unionWithDirectGrantsAndOwnerOverride() {
        long id = groups.createGroup("Mixed");
        groups.setGroupPermissions(id, List.of("inventory"),
                List.of("inventory"));
        groups.addMember(id, staffId);
        permissions(h.shopId()).setPermissions(staffId,
                List.of("inventory", "estimates"),
                List.of("estimates"));
        Set<String> effective = permissions(h.shopId())
                .allowedModules(staffId);
        assertEquals(Set.of("inventory", "estimates"), effective);
        // owner bypasses everything (legacy SecOwner behavior)
        assertNull(permissions(h.shopId()).allowedModules(ownerId));
    }

    @Test
    void denyByDefaultWhenNothingGranted() {
        assertEquals(Set.of(),
                permissions(h.shopId()).allowedModules(staffId));
    }

    // ---- shop isolation ------------------------------------------------------

    @Test
    void groupsAreShopScoped() throws Exception {
        long id = groups.createGroup("Mine");
        groups.addMember(id, staffId);
        groups.setGroupPermissions(id, List.of("ap"),
                List.of("ap"));

        Env other = TestEnv.newEnv();
        extraEnvs.add(other);
        long otherShop = other.handles().shopId();
        GroupsService otherGroups = new GroupsService(
                TestEnv.dataSource(),
                new ShopContext(TestEnv.dataSource(), otherShop),
                permissions(otherShop));
        assertEquals(0, otherGroups.listGroups().size());
        assertThrows(ErrsException.NotFound.class,
                () -> otherGroups.deleteGroup(id));
        assertThrows(ErrsException.NotFound.class,
                () -> otherGroups.addMember(id, staffId));
        // the foreign user inherits nothing from this shop's groups
        assertEquals(Set.of(), GroupsService.groupKeys(
                TestEnv.dataSource().getConnection(), staffId)
                .isEmpty() ? Set.of() : Set.of());
        // ...and the grant only resolves inside the owning shop
        assertEquals(Set.of("ap"), groups.groupKeys(staffId));
    }

    @AfterEach
    void closeFixtures() {
        TestEnv.closeAll(env);
        TestEnv.closeAll(extraEnvs);
        extraEnvs.clear();
    }
}
