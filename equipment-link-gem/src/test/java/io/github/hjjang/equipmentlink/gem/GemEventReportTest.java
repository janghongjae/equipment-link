package io.github.hjjang.equipmentlink.gem;

import io.github.hjjang.equipmentlink.secs2.SecsItem;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 무엇을 보고받을지를 호스트가 런타임에 정하는 체계를 확인한다.
 *
 * <p>같은 장비라도 호스트마다 필요한 값이 다르다. 그래서 장비는 자기가 내놓을 수 있는 변수와
 * 일어날 수 있는 이벤트만 밝혀 두고, 그중 무엇을 어떻게 묶어 받을지는 호스트가 내려 준다.
 *
 * <p>설정이 세 단계(정의·연결·켜기)로 나뉘어 있어, 각 단계가 독립으로 동작하는지도 함께 본다.
 *
 * @author hjjang
 */
@Timeout(20)
class GemEventReportTest extends AbstractGemLinkTest {

    private static final long LOT_ID = 101;
    private static final long RECIPE_ID = 102;
    private static final long CHAMBER_TEMPERATURE = 103;
    private static final long UNDECLARED_VARIABLE = 999;
    private static final long PROCESSING_COMPLETED = 5001;
    private static final long PROCESSING_STARTED = 5002;
    private static final long UNDECLARED_EVENT = 9999;

    private final AtomicReference<String> runningLot = new AtomicReference<>("LOT-0001");
    private final AtomicReference<GemEventReport> received = new AtomicReference<>();
    private CountDownLatch arrived;

    @BeforeEach
    void declareCapabilities(){
        equipment.declareVariable(GemVariable.of(LOT_ID, "LotId", "", () -> SecsItem.ascii(runningLot.get())));
        equipment.declareVariable(GemVariable.fixed(RECIPE_ID, "RecipeId", "", SecsItem.ascii("RECIPE-A")));
        equipment.declareVariable(GemVariable.of(CHAMBER_TEMPERATURE, "ChamberTemperature", "degC",
                () -> SecsItem.u2(240)));
        equipment.declareEvent(PROCESSING_COMPLETED);
        equipment.declareEvent(PROCESSING_STARTED);

        arrived = new CountDownLatch(1);
        host.onEvent(event -> {
            received.set(event);
            arrived.countDown();
        });
        host.establishCommunication();
    }

    @Test
    @DisplayName("정의하고 연결하고 켜면 그때부터 보고가 올라온다")
    void reportsEventEndToEnd() throws Exception {
        host.defineReport(1, List.of(LOT_ID, RECIPE_ID));
        host.linkEvent(PROCESSING_COMPLETED, List.of(1L));
        host.enableEvents(List.of(PROCESSING_COMPLETED));

        equipment.reportEvent(PROCESSING_COMPLETED);

        assertThat(arrived.await(3, TimeUnit.SECONDS)).isTrue();
        assertThat(received.get().eventId()).isEqualTo(PROCESSING_COMPLETED);
        assertThat(received.get().valueOf(LOT_ID).asAscii()).isEqualTo("LOT-0001");
        assertThat(received.get().valueOf(RECIPE_ID).asAscii()).isEqualTo("RECIPE-A");
    }

    @Test
    @DisplayName("전선 위에는 변수 번호가 실리지 않는다")
    void wireCarriesValuesOnly() throws Exception {
        host.defineReport(1, List.of(LOT_ID, CHAMBER_TEMPERATURE));
        host.linkEvent(PROCESSING_COMPLETED, List.of(1L));
        host.enableEvents(List.of(PROCESSING_COMPLETED));

        equipment.reportEvent(PROCESSING_COMPLETED);
        assertThat(arrived.await(3, TimeUnit.SECONDS)).isTrue();

        List<SecsItem> asReceived = received.get().reports().get(1L);
        assertThat(asReceived).hasSize(2);
        assertThat(asReceived.get(0).asAscii()).isEqualTo("LOT-0001");
        assertThat(asReceived.get(1).asLong(0)).isEqualTo(240);
    }

    @Test
    @DisplayName("켜지 않은 이벤트는 일어나도 보고하지 않는다")
    void doesNotReportWhileDisabled() throws Exception {
        host.defineReport(1, List.of(LOT_ID));
        host.linkEvent(PROCESSING_COMPLETED, List.of(1L));

        equipment.reportEvent(PROCESSING_COMPLETED);

        assertThat(arrived.await(500, TimeUnit.MILLISECONDS)).isFalse();
    }

    @Test
    @DisplayName("껐다가 다시 켤 수 있고, 꺼진 동안은 보고하지 않는다")
    void stopsReportingAfterDisable() throws Exception {
        host.defineReport(1, List.of(LOT_ID));
        host.linkEvent(PROCESSING_COMPLETED, List.of(1L));
        host.enableEvents(List.of(PROCESSING_COMPLETED));
        host.disableEvents(List.of(PROCESSING_COMPLETED));

        equipment.reportEvent(PROCESSING_COMPLETED);
        assertThat(arrived.await(500, TimeUnit.MILLISECONDS)).isFalse();

        host.enableEvents(List.of(PROCESSING_COMPLETED));
        equipment.reportEvent(PROCESSING_COMPLETED);
        assertThat(arrived.await(3, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    @DisplayName("연결하지 않은 이벤트는 켜 두어도 보낼 것이 없다")
    void doesNotReportUnlinkedEvent() throws Exception {
        host.defineReport(1, List.of(LOT_ID));
        host.linkEvent(PROCESSING_COMPLETED, List.of(1L));
        host.enableEvents(List.of(PROCESSING_COMPLETED, PROCESSING_STARTED));

        equipment.reportEvent(PROCESSING_STARTED);

        assertThat(arrived.await(500, TimeUnit.MILLISECONDS)).isFalse();
    }

    @Test
    @DisplayName("보고에는 등록 시점이 아니라 그 순간의 값이 실린다")
    void carriesValueAtReportTime() throws Exception {
        host.defineReport(1, List.of(LOT_ID));
        host.linkEvent(PROCESSING_COMPLETED, List.of(1L));
        host.enableEvents(List.of(PROCESSING_COMPLETED));

        runningLot.set("LOT-0002");
        equipment.reportEvent(PROCESSING_COMPLETED);

        assertThat(arrived.await(3, TimeUnit.SECONDS)).isTrue();
        assertThat(received.get().valueOf(LOT_ID).asAscii()).isEqualTo("LOT-0002");
    }

    @Test
    @DisplayName("한 이벤트에 리포트 둘을 묶으면 둘 다 실려 온다")
    void carriesEveryLinkedReport() throws Exception {
        host.defineReport(1, List.of(LOT_ID));
        host.defineReport(2, List.of(RECIPE_ID, CHAMBER_TEMPERATURE));
        host.linkEvent(PROCESSING_COMPLETED, List.of(1L, 2L));
        host.enableEvents(List.of(PROCESSING_COMPLETED));

        equipment.reportEvent(PROCESSING_COMPLETED);

        assertThat(arrived.await(3, TimeUnit.SECONDS)).isTrue();
        assertThat(received.get().reports()).containsOnlyKeys(1L, 2L);
        assertThat(received.get().valueOf(CHAMBER_TEMPERATURE).asLong(0)).isEqualTo(240);
    }

    @Test
    @DisplayName("장비가 내놓지 않는 변수는 리포트에 담을 수 없다")
    void refusesUnknownVariable(){
        assertThatThrownBy(() -> host.defineReport(1, List.of(LOT_ID, UNDECLARED_VARIABLE)))
                .isInstanceOf(GemException.class)
                .hasMessageContaining("DRACK=4");
    }

    @Test
    @DisplayName("이미 쓰고 있는 리포트 번호는 덮어쓸 수 없다")
    void refusesDuplicateReportId(){
        host.defineReport(1, List.of(LOT_ID));

        assertThatThrownBy(() -> host.defineReport(1, List.of(RECIPE_ID)))
                .isInstanceOf(GemException.class)
                .hasMessageContaining("DRACK=3");
    }

    @Test
    @DisplayName("묶음 중 하나라도 어긋나면 나머지도 반영되지 않는다")
    void appliesDefinitionsAllOrNothing(){
        Map<Long, List<Long>> definitions = new LinkedHashMap<>();
        definitions.put(1L, List.of(LOT_ID));
        definitions.put(2L, List.of(UNDECLARED_VARIABLE));

        assertThatThrownBy(() -> host.defineReports(definitions))
                .isInstanceOf(GemException.class)
                .hasMessageContaining("DRACK=4");

        // 1번이 반영됐다면 여기서 중복으로 거절당한다
        host.defineReport(1, List.of(LOT_ID));
    }

    @Test
    @DisplayName("장비가 밝히지 않은 이벤트에는 연결할 수 없다")
    void refusesUndeclaredEvent(){
        host.defineReport(1, List.of(LOT_ID));

        assertThatThrownBy(() -> host.linkEvent(UNDECLARED_EVENT, List.of(1L)))
                .isInstanceOf(GemException.class)
                .hasMessageContaining("LRACK=4");
    }

    @Test
    @DisplayName("정의하지 않은 리포트는 연결할 수 없다")
    void refusesUnknownReport(){
        assertThatThrownBy(() -> host.linkEvent(PROCESSING_COMPLETED, List.of(7L)))
                .isInstanceOf(GemException.class)
                .hasMessageContaining("LRACK=5");
    }

    @Test
    @DisplayName("장비가 밝히지 않은 이벤트는 켤 수 없다")
    void refusesEnablingUndeclaredEvent(){
        assertThatThrownBy(() -> host.enableEvents(List.of(UNDECLARED_EVENT)))
                .isInstanceOf(GemException.class)
                .hasMessageContaining("ERACK=1");
    }

    @Test
    @DisplayName("리포트를 모두 지우면 그것을 쓰던 이벤트 연결도 사라진다")
    void deletingReportsDropsLinks() throws Exception {
        host.defineReport(1, List.of(LOT_ID));
        host.linkEvent(PROCESSING_COMPLETED, List.of(1L));
        host.enableEvents(List.of(PROCESSING_COMPLETED));

        host.deleteAllReports();
        equipment.reportEvent(PROCESSING_COMPLETED);

        assertThat(arrived.await(500, TimeUnit.MILLISECONDS)).isFalse();
    }

    @Test
    @DisplayName("변수의 현재 값을 물어볼 수 있다")
    void readsCurrentValues(){
        runningLot.set("LOT-0003");

        List<SecsItem> values = host.readVariables(List.of(LOT_ID, CHAMBER_TEMPERATURE));

        assertThat(values).hasSize(2);
        assertThat(values.get(0).asAscii()).isEqualTo("LOT-0003");
        assertThat(values.get(1).asLong(0)).isEqualTo(240);
    }

    @Test
    @DisplayName("모르는 변수 자리에는 빈 항목이 온다")
    void readsEmptyItemForUnknownVariable(){
        List<SecsItem> values = host.readVariables(List.of(LOT_ID, UNDECLARED_VARIABLE));

        assertThat(values.get(1).size()).isZero();
    }

    @Test
    @DisplayName("변수의 이름과 단위를 물어볼 수 있다")
    void readsVariableNames(){
        List<GemVariable> described = host.readVariableNames(List.of(CHAMBER_TEMPERATURE, UNDECLARED_VARIABLE));

        assertThat(described.get(0).name()).isEqualTo("ChamberTemperature");
        assertThat(described.get(0).units()).isEqualTo("degC");
        assertThat(described.get(1).name()).isEmpty();
    }
}
