package net.errs.engine;

import java.util.*;
import org.junit.jupiter.api.Test;
import net.errs.common.web.ListForm;
import static org.junit.jupiter.api.Assertions.*;

class EngineListFormTest {
    private final List<ListForm.Column> columns=List.of(new ListForm.Column("customer","Customer","text"));
    @Test void rejectsUntrustedSortAndNegativePages(){
        assertThrows(ErrsException.Validation.class,()->ListForm.request(Map.of("sort","customer; DROP TABLE customers"),columns,"customer",false));
        assertThrows(ErrsException.Validation.class,()->ListForm.request(Map.of("page","-1"),columns,"customer",false));
    }
    @Test void escapesLikeWildcardsAndBindsValues(){
        var sql=new StringBuilder("WHERE 1=1");
        var args=new ArrayList<Object>();
        ListForm.like(sql,args,"customer","a%_!'");
        assertEquals("WHERE 1=1 AND customer LIKE ? ESCAPE '!'",sql.toString());
        assertEquals(List.of("%a!%!_!!'%"),args);
    }
}
