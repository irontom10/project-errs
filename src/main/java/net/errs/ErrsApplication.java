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
        var options = new org.springframework.boot.DefaultApplicationArguments(args);
        if (options.containsOption("experiment")) {
            app.addInitializers(context -> {
                var env = context.getEnvironment();
                if (!options.getOptionValues("experiment").isEmpty()
                        || env.containsProperty("errs.data-dir")
                        || !env.matchesProfiles("portable & !dev & !server & !remote & !app")) {
                    throw new IllegalArgumentException("Use --experiment alone with the portable profile and no data directory");
                }
            });
        }
        app.setHeadless(java.awt.GraphicsEnvironment.isHeadless());
        app.run(args);
    }

}
