package io.github.hjjang.equipmentlink.host;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 호스트 애플리케이션.
 *
 * @author hjjang
 */
@SpringBootApplication
@EnableConfigurationProperties(EquipmentLinkProperties.class)
@EnableScheduling
public class HostApplication {

    public static void main(String[] args){
        SpringApplication.run(HostApplication.class, args);
    }

    /**
     * 트랜잭션 경계를 코드에서 직접 긋기 위해 둔다.
     *
     * <p>장비에 명령을 보내는 구간은 트랜잭션 밖이어야 하는데, 애너테이션으로는 한 메서드 안에서
     * 경계를 열고 닫았다 다시 여는 모양을 만들 수 없다. 같은 객체 안의 호출은 프록시를 지나지 않아
     * 경계가 생기지도 않는다.
     */
    @Bean
    public TransactionTemplate transactionTemplate(PlatformTransactionManager transactionManager){
        return new TransactionTemplate(transactionManager);
    }
}
