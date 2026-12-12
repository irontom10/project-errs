package net.errs;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import net.errs.portable.AutosExchange;

@SpringBootApplication
public class ErrsApplication {

    public static void main(String[] args) throws Exception {
        if (args.length > 0 && (args[0].equals("--import-mdb") || args[0].equals("--export-mdb"))) {
            AutosExchange.run(args);
            return;
        }
        var app = new SpringApplication(ErrsApplication.class);
        app.setHeadless(java.awt.GraphicsEnvironment.isHeadless());
        app.run(args);
    }

}
