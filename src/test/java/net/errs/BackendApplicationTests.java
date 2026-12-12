package net.errs;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@org.springframework.test.context.ContextConfiguration(initializers = BackendApplicationTests.DisposableOnly.class)
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:mysql://127.0.0.1:33080/errs_db_2?useSSL=false&allowPublicKeyRetrieval=true",
        "spring.datasource.username=errs",
        "spring.datasource.password=errs",
        "spring.profiles.active=dev"
})
class BackendApplicationTests {

    public static class DisposableOnly implements org.springframework.context.ApplicationContextInitializer<org.springframework.context.ConfigurableApplicationContext> {
        @Override public void initialize(org.springframework.context.ConfigurableApplicationContext context) {
            net.errs.engine.TestEnv.dataSource();
            String url = context.getEnvironment().getProperty("spring.datasource.url");
            if (!net.errs.engine.TestEnv.URL.equals(url)) throw new IllegalStateException("Spring test datasource not verified");
        }
    }

    @Test
    void contextLoads() {
    }

}
