package io.github.hjjang.equipmentlink.gem;

import io.github.hjjang.equipmentlink.hsms.HsmsException;
import io.github.hjjang.equipmentlink.hsms.HsmsMessage;
import io.github.hjjang.equipmentlink.hsms.HsmsPassiveEndpoint;
import io.github.hjjang.equipmentlink.hsms.HsmsReply;
import io.github.hjjang.equipmentlink.hsms.HsmsSession;
import io.github.hjjang.equipmentlink.hsms.HsmsTimers;
import io.github.hjjang.equipmentlink.secs2.SecsItem;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 해석할 수 없는 메시지를 받았을 때 양쪽이 어떻게 처신하는지 확인한다.
 *
 * <p>장비마다 지원하는 메시지 범위가 달라서, 호스트가 없는 기능을 거는 일은 흔하다.
 * 이때 조용히 무시하면 호스트는 기한이 다 찰 때까지 붙잡혀 있고 원인도 알 수 없다.
 * 사유를 알리고 트랜잭션을 닫아 주는 것이 두 쪽 모두에게 이득이다.
 *
 * <p>한쪽을 세션 그대로 두어, GEM 이 보내는 것과 받는 것을 각각 바깥에서 관찰한다.
 *
 * @author hjjang
 */
@Timeout(20)
class GemErrorReportTest {

    private final List<AutoCloseable> opened = new ArrayList<>();

    @AfterEach
    void closeAll(){
        for (int i = opened.size() - 1; i >= 0; i--) {
            try {
                opened.get(i).close();
            } catch (Exception ignored) {
                // 정리 중 실패는 시험 결과에 영향을 주지 않는다
            }
        }
        opened.clear();
    }

    private HsmsTimers briefTimers(){
        return new HsmsTimers(Duration.ofSeconds(2), Duration.ofMillis(100), Duration.ofSeconds(2),
                Duration.ofSeconds(2), Duration.ofSeconds(2), Duration.ofSeconds(30));
    }

    private <T extends AutoCloseable> T track(T closeable){
        opened.add(closeable);
        return closeable;
    }

    @Test
    @DisplayName("장비가 모르는 스트림을 받으면 S9F3 으로 알리고 트랜잭션을 닫는다")
    void reportsUnrecognizedStream() throws Exception {
        List<HsmsMessage> reports = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch reported = new CountDownLatch(1);
        HsmsSession raw = linkRawHost(reports, reported);

        assertThatThrownBy(() -> raw.request(7, 1, SecsItem.ascii("UNSUPPORTED")))
                .isInstanceOf(HsmsException.class)
                .hasMessageContaining("트랜잭션을 중단했다");

        assertThat(reported.await(3, TimeUnit.SECONDS)).isTrue();
        assertThat(reports.get(0).stream()).isEqualTo(9);
        assertThat(reports.get(0).function()).isEqualTo(3);
    }

    @Test
    @DisplayName("아는 스트림의 모르는 함수는 S9F5 로 알린다")
    void reportsUnrecognizedFunction() throws Exception {
        List<HsmsMessage> reports = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch reported = new CountDownLatch(1);
        HsmsSession raw = linkRawHost(reports, reported);

        // S1F99 는 표준에 없는 함수다
        assertThatThrownBy(() -> raw.request(1, 99, null))
                .isInstanceOf(HsmsException.class);

        assertThat(reported.await(3, TimeUnit.SECONDS)).isTrue();
        assertThat(reports.get(0).function()).isEqualTo(5);
    }

    @Test
    @DisplayName("S9 본문은 문제가 된 메시지의 머리 그대로라 어느 요청인지 되짚을 수 있다")
    void errorReportCarriesOffendingHeader() throws Exception {
        List<HsmsMessage> reports = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch reported = new CountDownLatch(1);
        HsmsSession raw = linkRawHost(reports, reported);

        assertThatThrownBy(() -> raw.request(7, 3, null)).isInstanceOf(HsmsException.class);
        assertThat(reported.await(3, TimeUnit.SECONDS)).isTrue();

        byte[] head = reports.get(0).body().asBytes();
        assertThat(head).hasSize(10);
        assertThat(head[2] & 0x7F).isEqualTo(7);
        assertThat(head[3]).isEqualTo((byte) 3);
    }

    @Test
    @DisplayName("호스트는 장비가 보낸 S9 보고를 상위로 넘긴다")
    void hostForwardsErrorReport() throws Exception {
        HsmsTimers timers = briefTimers();
        HsmsPassiveEndpoint endpoint = track(new HsmsPassiveEndpoint(0, 1, timers));
        CompletableFuture<HsmsSession> accepted =
                CompletableFuture.supplyAsync(() -> endpoint.accept(request -> HsmsReply.none()));
        GemHost host = track(GemHost.connect("127.0.0.1", endpoint.port(), 1, timers,
                new GemIdentity("FAB-HOST", "3.0.0")));
        HsmsSession rawEquipment = track(accepted.get(5, TimeUnit.SECONDS));

        AtomicReference<GemErrorReport> delivered = new AtomicReference<>();
        CountDownLatch arrived = new CountDownLatch(1);
        host.onErrorReport(report -> {
            delivered.set(report);
            arrived.countDown();
        });
        byte[] head = new byte[]{0, 1, (byte) 0x82, 33, 0, 0, 0, 0, 0, 42};
        rawEquipment.post(9, 5, SecsItem.binary(head));

        assertThat(arrived.await(3, TimeUnit.SECONDS)).isTrue();
        assertThat(delivered.get().function()).isEqualTo(5);
        assertThat(delivered.get().messageHeader()).containsExactly(0, 1, 0x82, 33, 0, 0, 0, 0, 0, 42);
    }

    /** 장비 쪽만 GEM 으로 두고, 호스트 자리에는 세션을 그대로 둬 오가는 메시지를 직접 본다. */
    private HsmsSession linkRawHost(List<HsmsMessage> reports, CountDownLatch reported) throws Exception {
        HsmsTimers timers = briefTimers();
        HsmsPassiveEndpoint endpoint = track(new HsmsPassiveEndpoint(0, 1, timers));
        CompletableFuture<GemEquipment> accepted = CompletableFuture.supplyAsync(() ->
                GemEquipment.accept(endpoint, new GemIdentity("ETCH-200", "1.4.2")));
        HsmsSession raw = track(HsmsSession.connect("127.0.0.1", endpoint.port(), 1, timers, request -> {
            reports.add(request);
            reported.countDown();
            return HsmsReply.none();
        }));
        track(accepted.get(5, TimeUnit.SECONDS));
        return raw;
    }
}
