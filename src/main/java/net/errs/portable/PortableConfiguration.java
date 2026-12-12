package net.errs.portable;

import com.zaxxer.hikari.HikariDataSource;
import java.nio.file.Path;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.*;

@Configuration
@Profile("portable & !dev & !server & !remote")
public class PortableConfiguration {
    @Bean
    HikariDataSource dataSource(@Value("${errs.data-dir:./data}") String directory,
                                org.springframework.boot.ApplicationArguments args) throws Exception {
        var pool = new HikariDataSource();
        if (args.containsOption("experiment")) {
            pool.setJdbcUrl(PortableStore.experimentUrl());
            pool.setMaxLifetime(0);
            System.out.println("EXPERIMENT: This temporary shop will disappear when ERRS stops.");
        } else {
            pool.setJdbcUrl(PortableStore.url(Path.of(directory)));
        }
        pool.setUsername("sa");
        pool.setPassword("");
        pool.setMaximumPoolSize(8);
        try (var c = pool.getConnection()) {
            PortableStore.initialize(c);
            return pool;
        } catch (Exception e) {
            pool.close();
            throw e;
        }
    }
}
