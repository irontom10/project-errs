package net.errs.portable;

import java.sql.SQLException;
import javax.sql.DataSource;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

@ControllerAdvice
@Profile("portable & !dev & !server & !remote")
public class ImportedShopNotice {
    private final boolean imported;

    public ImportedShopNotice(DataSource ds) throws SQLException {
        try (var c=ds.getConnection(); var s=c.createStatement(); var rows=s.executeQuery("SELECT id FROM mdb_source")) {
            imported=rows.next();
        }
    }

    @ModelAttribute("importedShop")
    public boolean importedShop() { return imported; }
}
