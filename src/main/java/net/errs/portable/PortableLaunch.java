package net.errs.portable;

import java.awt.Desktop;
import java.net.URI;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Profile;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

@Component
@Profile("portable & !dev & !server & !remote")
public class PortableLaunch {
    @EventListener
    public void ready(ApplicationReadyEvent event) {
        var env=event.getApplicationContext().getEnvironment();
        URI setup=URI.create("http://127.0.0.1:"+env.getRequiredProperty("local.server.port")+"/setup");
        System.out.println("Open ERRS at " + setup);
        if (!env.getProperty("errs.open-browser",Boolean.class,true)) return;
        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE))
                Desktop.getDesktop().browse(setup);
        } catch (Exception e) {
            System.err.println("Could not open browser automatically. Visit " + setup);
        }
    }
}
