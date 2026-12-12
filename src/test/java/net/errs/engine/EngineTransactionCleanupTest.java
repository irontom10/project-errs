package net.errs.engine;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class EngineTransactionCleanupTest {
    @Test void errorRollsBackWithoutImplicitCommit() throws Exception {
        DataSource ds=mock(DataSource.class);
        Connection c=mock(Connection.class);
        when(ds.getConnection()).thenReturn(c);
        EngineDb db=new EngineDb(ds);
        assertThrows(AssertionError.class,()->db.inTx(conn->{throw new AssertionError("injected");}));
        verify(c).rollback(); verify(c,never()).commit(); verify(c,never()).setAutoCommit(true);
        verify(c).close(); assertFalse(EngineDb.inTransaction());
    }
    @Test void swallowedNestedFailureStillRollsBack() throws Exception {
        DataSource ds=mock(DataSource.class);
        Connection c=mock(Connection.class);
        when(ds.getConnection()).thenReturn(c);
        EngineDb db=new EngineDb(ds);
        assertThrows(ErrsException.Invariant.class,()->db.inTx(conn->{
            try { db.inTx(inner->{throw new SQLException("injected");}); } catch(ErrsException expected) {}
            return null;
        }));
        verify(c).rollback(); verify(c,never()).commit(); verify(c).close();
        assertFalse(EngineDb.inTransaction());
    }
    @Test void rollbackFailureAbortsConnection() throws Exception {
        DataSource ds=mock(DataSource.class);
        Connection c=mock(Connection.class);
        when(ds.getConnection()).thenReturn(c);
        doThrow(new SQLException("rollback failed")).when(c).rollback();
        EngineDb db=new EngineDb(ds);
        RuntimeException cause=new RuntimeException("injected");
        assertSame(cause,assertThrows(RuntimeException.class,()->db.inTx(conn->{throw cause;})));
        assertEquals(1,cause.getSuppressed().length);
        verify(c).abort(any()); verify(c,never()).setAutoCommit(true); verify(c).close();
    }
}
