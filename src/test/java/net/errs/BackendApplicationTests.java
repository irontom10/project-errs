package net.errs;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:mysql://127.0.0.1:33080/errs_db_2?useSSL=false&allowPublicKeyRetrieval=true",
        "spring.datasource.username=errs",
        "spring.datasource.password=errs",
        "spring.profiles.active=dev"
})
class BackendApplicationTests {

    @Test
    void contextLoads() {
    }

}
