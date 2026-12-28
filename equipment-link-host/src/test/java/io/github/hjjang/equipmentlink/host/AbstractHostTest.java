package io.github.hjjang.equipmentlink.host;

import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * 진짜 PostgreSQL 을 띄워 놓고 쓰는 시험들의 바탕.
 *
 * <p>데이터베이스는 한 번만 띄워 모든 시험이 나눠 쓴다. 시험 묶음마다 새로 띄우면
 * 띄우는 시간이 시험 시간을 넘어서고, 스프링 문맥도 묶음마다 다시 만들어진다.
 *
 * <p>장비에 스스로 붙거나 Lot 을 스스로 태우는 동작은 꺼 둔다.
 * 시험이 무엇을 언제 하는지 직접 정해야 결과를 읽을 수 있다.
 *
 * @author hjjang
 */
@SpringBootTest(properties = {"equipment-link.auto-connect=false", "equipment-link.auto-dispatch=false"})
@AutoConfigureMockMvc
abstract class AbstractHostTest {

    @SuppressWarnings("resource")
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine");

    static {
        POSTGRES.start();
    }

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry){
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }
}
