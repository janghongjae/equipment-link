package io.github.hjjang.equipmentlink.hsms;

import io.github.hjjang.equipmentlink.secs2.SecsItem;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 실제 소켓 두 개를 이어 놓고 요청과 응답이 오가는 값을 잰다.
 *
 * <p>한 연결 위에서 차례로 주고받을 때와 여러 갈래가 겹쳐 흐를 때를 나눠 본다.
 * 둘의 차이가 곧 SystemBytes 로 짝을 맞추는 구조가 벌어 주는 몫이다.
 * 차례로만 주고받는다면 겹쳐 보낼 이유가 없고, 그러면 이 복잡함도 필요 없다.
 *
 * @author hjjang
 */
@Tag("load")
@Timeout(120)
class HsmsThroughputTest {

    private HsmsPassiveEndpoint endpoint;
    private HsmsSession host;
    private HsmsSession equipment;

    private void link(){
        HsmsTimers timers = new HsmsTimers(Duration.ofSeconds(10), Duration.ofMillis(100), Duration.ofSeconds(5),
                Duration.ofSeconds(10), Duration.ofSeconds(5), Duration.ofSeconds(60));
        endpoint = new HsmsPassiveEndpoint(0, 1, timers);
        CompletableFuture<HsmsSession> accepted = CompletableFuture.supplyAsync(() ->
                endpoint.accept(request -> HsmsReply.of(request.body())));
        host = HsmsSession.connect("127.0.0.1", endpoint.port(), 1, timers, request -> HsmsReply.none());
        equipment = accepted.join();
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

    @Test
    @DisplayName("한 갈래로 차례차례 주고받을 때")
    void measuresSequentialRoundTrip(){
        link();
        SecsItem body = SecsItem.list(SecsItem.ascii("LOT-0001"), SecsItem.u4(3));
        for (int i = 0; i < 500; i++) {
            host.request(1, 1, body);
        }

        int rounds = 3_000;
        long startedAt = System.nanoTime();
        for (int i = 0; i < rounds; i++) {
            host.request(1, 1, body);
        }
        long perSecond = rounds * 1_000_000_000L / Math.max(System.nanoTime() - startedAt, 1);

        System.out.printf("[재기] HSMS 차례로 주고받기     : 초당 %,d 건%n", perSecond);
        assertThat(perSecond).isGreaterThan(200);
    }

    @Test
    @DisplayName("여러 갈래가 겹쳐 흐를 때")
    void measuresConcurrentRoundTrip() throws Exception {
        link();
        SecsItem body = SecsItem.list(SecsItem.ascii("LOT-0001"), SecsItem.u4(3));
        for (int i = 0; i < 500; i++) {
            host.request(1, 1, body);
        }

        int lanes = 8;
        int perLane = 500;
        long startedAt = System.nanoTime();
        List<CompletableFuture<Void>> running = new ArrayList<>();
        for (int lane = 0; lane < lanes; lane++) {
            running.add(CompletableFuture.runAsync(() -> {
                for (int i = 0; i < perLane; i++) {
                    host.request(1, 1, body);
                }
            }));
        }
        CompletableFuture.allOf(running.toArray(new CompletableFuture[0])).get(90, TimeUnit.SECONDS);
        long perSecond = (long) lanes * perLane * 1_000_000_000L / Math.max(System.nanoTime() - startedAt, 1);

        System.out.printf("[재기] HSMS 겹쳐 주고받기(%d갈래) : 초당 %,d 건%n", lanes, perSecond);
        assertThat(perSecond).isGreaterThan(200);
    }
}
