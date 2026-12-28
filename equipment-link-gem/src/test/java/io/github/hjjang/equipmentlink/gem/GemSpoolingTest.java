package io.github.hjjang.equipmentlink.gem;

import io.github.hjjang.equipmentlink.hsms.HsmsPassiveEndpoint;
import io.github.hjjang.equipmentlink.hsms.HsmsTimers;
import io.github.hjjang.equipmentlink.secs2.SecsItem;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 통신이 끊긴 동안 일어난 일이 사라지지 않는지 확인한다.
 *
 * <p>FAB 에서 통신 두절은 사고가 아니라 일상이다. 호스트를 새로 올리거나, 망 장비를 갈거나,
 * 그저 잠깐 끊긴다. 그 사이에도 장비는 계속 돌아가고 Lot 은 공정을 지난다.
 * 그동안의 기록이 비면 호스트는 그 Lot 이 어디를 어떻게 지났는지 영영 알 수 없다.
 *
 * <p>그래서 보낼 수 없는 보고는 버리지 않고 쌓아 두고, 호스트가 돌아와 달라고 할 때 내보낸다.
 * 설정은 장비가 들고 있으므로 다시 내려 줄 필요가 없다.
 *
 * @author hjjang
 */
@Timeout(30)
class GemSpoolingTest {

    private static final long LOT_ID = 101;
    private static final long PROCESSING_COMPLETED = 5001;

    private final AtomicReference<String> runningLot = new AtomicReference<>("LOT-0001");
    private final List<AutoCloseable> opened = new ArrayList<>();

    private HsmsPassiveEndpoint endpoint;
    private GemEquipment equipment;
    private GemHost host;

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

    private HsmsTimers timers(){
        return new HsmsTimers(Duration.ofSeconds(2), Duration.ofMillis(100), Duration.ofSeconds(2),
                Duration.ofSeconds(2), Duration.ofSeconds(2), Duration.ofSeconds(30));
    }

    /** 장비를 세우고 호스트를 붙여 보고까지 받을 준비를 마친다. */
    private void link(int spoolCapacity){
        endpoint = track(new HsmsPassiveEndpoint(0, 1, timers()));
        equipment = track(GemEquipment.listenOn(endpoint, new GemIdentity("ETCH-200", "1.4.2"), spoolCapacity));
        equipment.declareVariable(GemVariable.of(LOT_ID, "LotId", "", () -> SecsItem.ascii(runningLot.get())));
        equipment.declareEvent(PROCESSING_COMPLETED);
        equipment.declareAlarm(7001, "Chamber temperature out of range");

        host = connectHost();
        host.defineReport(1, List.of(LOT_ID));
        host.linkEvent(PROCESSING_COMPLETED, List.of(1L));
        host.enableEvents(List.of(PROCESSING_COMPLETED));
    }

    /** 호스트를 새로 붙인다. 설정은 장비에 남아 있으므로 통신만 다시 확립하면 된다. */
    private GemHost connectHost(){
        GemHost connected = track(GemHost.connect("127.0.0.1", endpoint.port(), 1, timers(),
                new GemIdentity("FAB-HOST", "3.0.0")));
        assertThat(equipment.awaitConnection(Duration.ofSeconds(5))).isTrue();
        connected.establishCommunication();
        return connected;
    }

    @Test
    @DisplayName("통신이 끊긴 동안 일어난 보고는 쌓인다")
    void keepsReportsWhileDisconnected(){
        link(100);

        equipment.disconnect();
        equipment.reportEvent(PROCESSING_COMPLETED);
        equipment.reportEvent(PROCESSING_COMPLETED);

        assertThat(equipment.spoolCount()).isEqualTo(2);
        assertThat(equipment.discardedCount()).isZero();
    }

    @Test
    @DisplayName("호스트가 돌아와 달라고 하면 쌓인 것이 하나도 빠짐없이 올라온다")
    void handsOverEverythingThatWasKept() throws Exception {
        link(100);

        equipment.disconnect();
        for (int i = 0; i < 5; i++) {
            equipment.reportEvent(PROCESSING_COMPLETED);
        }

        BlockingQueue<GemEventReport> recovered = new LinkedBlockingQueue<>();
        GemHost returning = connectHost();
        returning.onEvent(recovered::add);
        returning.requestSpooledData();

        for (int i = 0; i < 5; i++) {
            assertThat(recovered.poll(3, TimeUnit.SECONDS))
                    .withFailMessage("쌓아 둔 보고 %d 번째가 올라오지 않았다", i + 1)
                    .isNotNull();
        }
        waitUntilSpoolIsEmpty();
        assertThat(equipment.discardedCount()).isZero();
    }

    @Test
    @DisplayName("쌓아 둔 보고에는 그 일이 일어났을 때의 값이 담겨 있다")
    void keptReportsCarryTheValueFromThatMoment() throws Exception {
        link(100);

        equipment.disconnect();
        runningLot.set("LOT-WHILE-DOWN");
        equipment.reportEvent(PROCESSING_COMPLETED);
        runningLot.set("LOT-AFTER");

        BlockingQueue<GemEventReport> recovered = new LinkedBlockingQueue<>();
        GemHost returning = connectHost();
        returning.onEvent(recovered::add);
        returning.requestSpooledData();

        GemEventReport report = recovered.poll(3, TimeUnit.SECONDS);
        assertThat(report).isNotNull();
        assertThat(report.reports().get(1L).get(0).asAscii()).isEqualTo("LOT-WHILE-DOWN");
    }

    @Test
    @DisplayName("돌아온 호스트는 정의를 다시 들고 있어야 값을 변수 번호로 읽는다")
    void aReturningHostMustKnowTheDefinitionToResolveValues() throws Exception {
        link(100);

        equipment.disconnect();
        equipment.reportEvent(PROCESSING_COMPLETED);

        BlockingQueue<GemEventReport> recovered = new LinkedBlockingQueue<>();
        GemHost returning = connectHost();
        returning.onEvent(recovered::add);
        returning.requestSpooledData();

        // 정의를 내려 준 적이 없는 호스트는 값이 어느 변수의 것인지 알 길이 없다
        GemEventReport blind = recovered.poll(3, TimeUnit.SECONDS);
        assertThat(blind).isNotNull();
        assertThat(blind.valueOf(LOT_ID)).isNull();
        assertThat(blind.reports().get(1L)).hasSize(1);

        // 같은 내용으로 다시 내려 주면 그다음부터는 번호로 읽힌다
        returning.deleteAllReports();
        returning.defineReport(1, List.of(LOT_ID));
        returning.linkEvent(PROCESSING_COMPLETED, List.of(1L));
        returning.enableEvents(List.of(PROCESSING_COMPLETED));
        equipment.reportEvent(PROCESSING_COMPLETED);

        GemEventReport readable = recovered.poll(3, TimeUnit.SECONDS);
        assertThat(readable).isNotNull();
        assertThat(readable.valueOf(LOT_ID).asAscii()).isEqualTo("LOT-0001");
    }

    @Test
    @DisplayName("버리라고 하면 내보내지 않고 지운다")
    void purgesWhenAskedTo() throws Exception {
        link(100);

        equipment.disconnect();
        equipment.reportEvent(PROCESSING_COMPLETED);
        equipment.reportEvent(PROCESSING_COMPLETED);

        BlockingQueue<GemEventReport> recovered = new LinkedBlockingQueue<>();
        GemHost returning = connectHost();
        returning.onEvent(recovered::add);
        returning.purgeSpooledData();

        assertThat(equipment.spoolCount()).isZero();
        assertThat(recovered.poll(500, TimeUnit.MILLISECONDS)).isNull();
    }

    @Test
    @DisplayName("자리가 모자라면 오래된 것부터 버리고, 버린 수를 세어 둔다")
    void dropsTheOldestWhenFull(){
        link(2);

        equipment.disconnect();
        for (int i = 0; i < 5; i++) {
            equipment.reportEvent(PROCESSING_COMPLETED);
        }

        assertThat(equipment.spoolCount()).isEqualTo(2);
        assertThat(equipment.discardedCount()).isEqualTo(3);
    }

    @Test
    @DisplayName("이상도 보고와 같은 자리에 쌓인다")
    void alarmsAreKeptTheSameWay() throws Exception {
        link(100);

        equipment.disconnect();
        equipment.raiseAlarm(7001);

        assertThat(equipment.spoolCount()).isEqualTo(1);

        BlockingQueue<GemAlarm> recovered = new LinkedBlockingQueue<>();
        GemHost returning = connectHost();
        returning.onAlarm(recovered::add);
        returning.requestSpooledData();

        GemAlarm alarm = recovered.poll(3, TimeUnit.SECONDS);
        assertThat(alarm).isNotNull();
        assertThat(alarm.alarmId()).isEqualTo(7001);
        assertThat(alarm.raised()).isTrue();
    }

    @Test
    @DisplayName("설정은 연결을 넘어 남아 있어 다시 내려 줄 필요가 없다")
    void reportingSurvivesReconnection() throws Exception {
        link(100);

        equipment.disconnect();

        BlockingQueue<GemEventReport> received = new LinkedBlockingQueue<>();
        GemHost returning = connectHost();
        returning.onEvent(received::add);
        equipment.reportEvent(PROCESSING_COMPLETED);

        GemEventReport report = received.poll(3, TimeUnit.SECONDS);
        assertThat(report).isNotNull();
        assertThat(report.eventId()).isEqualTo(PROCESSING_COMPLETED);
    }

    /** 보낸 것만 자리에서 빠지므로, 마지막 한 건이 빠지기까지 아주 잠깐 걸린다. */
    private void waitUntilSpoolIsEmpty(){
        long deadline = System.currentTimeMillis() + 3000;
        while (System.currentTimeMillis() < deadline) {
            if (equipment.spoolCount() == 0) {
                return;
            }
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        throw new AssertionError("쌓인 것이 다 나가지 않았다");
    }

    private <T extends AutoCloseable> T track(T closeable){
        opened.add(closeable);
        return closeable;
    }
}
