package net.errs.portable;

import com.zaxxer.hikari.HikariDataSource;
import java.nio.file.Path;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.*;

@Configuration
@Profile("portable & !dev & !server & !remote")
public class PortableConfiguration {
    @Bean
    HikariDataSource dataSource(@Value("${errs.data-dir:./data}") String directory) throws Exception {
        var pool = new HikariDataSource();
        pool.setJdbcUrl(PortableStore.url(Path.of(directory)));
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
