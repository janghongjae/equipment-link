package io.github.hjjang.equipmentlink.gem;

import io.github.hjjang.equipmentlink.hsms.HsmsPassiveEndpoint;
import io.github.hjjang.equipmentlink.hsms.HsmsTimers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * 호스트와 장비를 실제 연결로 마주 세우는 시험 바탕.
 *
 * <p>GEM 은 양쪽의 상태가 맞물려 돌아가는 규약이라, 한쪽만 두고는 확인할 것이 거의 없다.
 *
 * @author hjjang
 */
abstract class AbstractGemLinkTest {

    protected static final GemIdentity EQUIPMENT_IDENTITY = new GemIdentity("ETCH-200", "1.4.2");
    protected static final GemIdentity HOST_IDENTITY = new GemIdentity("FAB-HOST", "3.0.0");

    protected HsmsPassiveEndpoint endpoint;
    protected GemEquipment equipment;
    protected GemHost host;

    protected HsmsTimers briefTimers(){
        return new HsmsTimers(Duration.ofSeconds(2), Duration.ofMillis(100), Duration.ofSeconds(2),
                Duration.ofSeconds(2), Duration.ofSeconds(2), Duration.ofSeconds(30));
    }

    @BeforeEach
    void link() throws Exception {
        HsmsTimers timers = briefTimers();
        endpoint = new HsmsPassiveEndpoint(0, 1, timers);
        CompletableFuture<GemEquipment> accepted =
                CompletableFuture.supplyAsync(() -> GemEquipment.accept(endpoint, EQUIPMENT_IDENTITY));
        host = GemHost.connect("127.0.0.1", endpoint.port(), 1, timers, HOST_IDENTITY);
        equipment = accepted.get(5, TimeUnit.SECONDS);
    }

    @AfterEach
    void unlink(){
        if (host != null) {
            host.close();
        }
        if (equipment != null) {
            equipment.close();
        }
        if (endpoint != null) {
            endpoint.close();
        }
    }
}
