package net.errs.portable;

import java.sql.SQLException;
import javax.sql.DataSource;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

@ControllerAdvice
@Profile("portable & !dev & !server & !remote")
public class ImportedShopNotice {
    private final DataSource ds;
    private final boolean experiment;

    public ImportedShopNotice(DataSource ds, org.springframework.boot.ApplicationArguments args) {
        this.ds = ds;
        this.experiment = args.containsOption("experiment");
    }

    @ModelAttribute("experiment")
    public boolean experiment() { return experiment; }

    @ModelAttribute("importedShop")
    public boolean importedShop() throws SQLException {
        try (var c=ds.getConnection(); var s=c.createStatement(); var rows=s.executeQuery("SELECT id FROM mdb_source")) {
            return rows.next();
        }
    }

}
