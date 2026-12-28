package io.github.hjjang.equipmentlink.simulator;

import io.github.hjjang.equipmentlink.gem.GemCommandAck;
import io.github.hjjang.equipmentlink.gem.GemEventReport;
import io.github.hjjang.equipmentlink.gem.GemHost;
import io.github.hjjang.equipmentlink.gem.GemIdentity;
import io.github.hjjang.equipmentlink.hsms.HsmsPassiveEndpoint;
import io.github.hjjang.equipmentlink.hsms.HsmsTimers;
import io.github.hjjang.equipmentlink.secs2.SecsItem;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static io.github.hjjang.equipmentlink.simulator.EquipmentCatalog.CHAMBER_ID;
import static io.github.hjjang.equipmentlink.simulator.EquipmentCatalog.LOT_ID;
import static io.github.hjjang.equipmentlink.simulator.EquipmentCatalog.PROCESSING_COMPLETED;
import static io.github.hjjang.equipmentlink.simulator.EquipmentCatalog.PROCESSING_STARTED;
import static io.github.hjjang.equipmentlink.simulator.EquipmentCatalog.PROCESSING_STATE;
import static io.github.hjjang.equipmentlink.simulator.EquipmentCatalog.PROCESSING_STOPPED;
import static io.github.hjjang.equipmentlink.simulator.EquipmentCatalog.RECIPE_ID;
import static io.github.hjjang.equipmentlink.simulator.EquipmentCatalog.RECIPE_SELECTED;
import static io.github.hjjang.equipmentlink.simulator.EquipmentCatalog.RUNNING_CHAMBER_COUNT;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * 호스트가 명령을 걸고 장비가 진행을 이벤트로 알리는 한 바퀴를 확인한다.
 *
 * <p>여기서 처음으로 Lot 이 실제로 흘러간다. 앞 단계들이 주고받는 방법을 다뤘다면,
 * 이 단계는 그 위에서 무슨 일이 일어나는지를 다룬다.
 *
 * @author hjjang
 */
@Timeout(30)
class VirtualEquipmentTest {

    private final BlockingQueue<GemEventReport> events = new LinkedBlockingQueue<>();

    private HsmsPassiveEndpoint endpoint;
    private VirtualEquipment equipment;
    private GemHost host;

    @BeforeEach
    void link() throws Exception {
        HsmsTimers timers = new HsmsTimers(Duration.ofSeconds(5), Duration.ofMillis(100), Duration.ofSeconds(2),
                Duration.ofSeconds(5), Duration.ofSeconds(2), Duration.ofSeconds(30));
        endpoint = new HsmsPassiveEndpoint(0, 1, timers);
        equipment = VirtualEquipment.listenOn(endpoint, new GemIdentity("ETCH-200", "1.4.2"), List.of("CH1", "CH2"));
        host = GemHost.connect("127.0.0.1", endpoint.port(), 1, timers, new GemIdentity("FAB-HOST", "3.0.0"));
        assertThat(equipment.awaitConnection(Duration.ofSeconds(5))).isTrue();

        equipment.loadRecipe(new ProcessRecipe("RECIPE-A", Duration.ofMillis(300)));
        equipment.loadRecipe(new ProcessRecipe("RECIPE-LONG", Duration.ofSeconds(10)));

        host.onEvent(events::add);
        host.establishCommunication();
        host.requestOnline();
        host.defineReport(1, List.of(CHAMBER_ID, LOT_ID, RECIPE_ID, PROCESSING_STATE));
        List<Long> watched = List.of(RECIPE_SELECTED, PROCESSING_STARTED, PROCESSING_COMPLETED, PROCESSING_STOPPED);
        for (Long eventId : watched) {
            host.linkEvent(eventId, List.of(1L));
        }
        host.enableEvents(watched);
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
    @DisplayName("레시피를 걸면 Lot 을 받을 수 있는 자리가 된다")
    void selectingRecipeMakesChamberReady() throws Exception {
        assertThat(select("CH1", "RECIPE-A")).isEqualTo(GemCommandAck.ACCEPTED);

        assertThat(equipment.chamber("CH1").state()).isEqualTo(ProcessingState.READY);
        GemEventReport event = nextEvent();
        assertThat(event.eventId()).isEqualTo(RECIPE_SELECTED);
        assertThat(event.valueOf(RECIPE_ID).asAscii()).isEqualTo("RECIPE-A");
    }

    @Test
    @DisplayName("적재되지 않은 레시피는 걸 수 없다")
    void refusesUnknownRecipe(){
        assertThat(select("CH1", "NO-SUCH-RECIPE")).isEqualTo(GemCommandAck.INVALID_PARAMETER);
        assertThat(equipment.chamber("CH1").state()).isEqualTo(ProcessingState.IDLE);
    }

    @Test
    @DisplayName("없는 챔버를 지정하면 거절한다")
    void refusesUnknownChamber(){
        assertThat(select("CH9", "RECIPE-A")).isEqualTo(GemCommandAck.INVALID_PARAMETER);
    }

    @Test
    @DisplayName("Lot 을 태우면 실행 중이 되고 시작을 알린다")
    void startingLotBeginsExecution() throws Exception {
        select("CH1", "RECIPE-LONG");
        nextEvent();

        assertThat(start("CH1", "LOT-0001")).isEqualTo(GemCommandAck.ACCEPTED_WILL_SIGNAL);

        assertThat(equipment.chamber("CH1").state()).isEqualTo(ProcessingState.EXECUTING);
        GemEventReport event = nextEvent();
        assertThat(event.eventId()).isEqualTo(PROCESSING_STARTED);
        assertThat(event.valueOf(LOT_ID).asAscii()).isEqualTo("LOT-0001");
    }

    @Test
    @DisplayName("레시피에 적힌 시간이 지나면 끝났음을 알리고 다음 Lot 을 받을 자리로 돌아간다")
    void completesAfterRecipeDuration() throws Exception {
        select("CH1", "RECIPE-A");
        nextEvent();
        start("CH1", "LOT-0001");
        nextEvent();

        GemEventReport completed = nextEvent();

        assertThat(completed.eventId()).isEqualTo(PROCESSING_COMPLETED);
        assertThat(completed.valueOf(LOT_ID).asAscii()).isEqualTo("LOT-0001");
        assertThat(completed.valueOf(RECIPE_ID).asAscii()).isEqualTo("RECIPE-A");
        assertThat(completed.valueOf(PROCESSING_STATE).asAscii()).isEqualTo("COMPLETE");
        assertThat(equipment.chamber("CH1").state()).isEqualTo(ProcessingState.READY);
    }

    @Test
    @DisplayName("레시피가 걸리지 않은 챔버에는 Lot 을 태울 수 없다")
    void refusesStartWithoutRecipe(){
        assertThat(start("CH1", "LOT-0001")).isEqualTo(GemCommandAck.CANNOT_PERFORM_NOW);
    }

    @Test
    @DisplayName("실행 중에는 레시피를 바꿀 수 없다")
    void refusesRecipeChangeWhileExecuting() throws Exception {
        select("CH1", "RECIPE-LONG");
        nextEvent();
        start("CH1", "LOT-0001");
        nextEvent();

        assertThat(select("CH1", "RECIPE-A")).isEqualTo(GemCommandAck.CANNOT_PERFORM_NOW);
        assertThat(equipment.chamber("CH1").recipe().id()).isEqualTo("RECIPE-LONG");
    }

    @Test
    @DisplayName("중단하면 중단을 알리고, 예정돼 있던 완료는 일어나지 않는다")
    void stoppingCancelsScheduledCompletion() throws Exception {
        select("CH1", "RECIPE-A");
        nextEvent();
        start("CH1", "LOT-0001");
        nextEvent();

        assertThat(stop("CH1")).isEqualTo(GemCommandAck.ACCEPTED);
        GemEventReport stopped = nextEvent();

        assertThat(stopped.eventId()).isEqualTo(PROCESSING_STOPPED);
        assertThat(stopped.valueOf(LOT_ID).asAscii()).isEqualTo("LOT-0001");
        // 레시피 시간이 다 차도 완료 보고는 나가지 않는다
        assertThat(events.poll(1, TimeUnit.SECONDS)).isNull();
    }

    @Test
    @DisplayName("실행 중이 아닌 챔버는 중단할 것이 없다")
    void refusesStopWhenNotExecuting(){
        assertThat(stop("CH1")).isEqualTo(GemCommandAck.CANNOT_PERFORM_NOW);
    }

    @Test
    @DisplayName("챔버 둘이 나란히 돌아간다")
    void chambersRunSideBySide() throws Exception {
        select("CH1", "RECIPE-LONG");
        nextEvent();
        select("CH2", "RECIPE-LONG");
        nextEvent();

        start("CH1", "LOT-0001");
        nextEvent();
        start("CH2", "LOT-0002");
        nextEvent();

        assertThat(equipment.chamber("CH1").state()).isEqualTo(ProcessingState.EXECUTING);
        assertThat(equipment.chamber("CH2").state()).isEqualTo(ProcessingState.EXECUTING);
        assertThat(host.readVariables(List.of(RUNNING_CHAMBER_COUNT)).get(0).asLong(0)).isEqualTo(2);
    }

    @Test
    @DisplayName("이벤트에 챔버 이름이 실려 어느 챔버 일인지 가려진다")
    void eventsIdentifyTheirChamber() throws Exception {
        select("CH2", "RECIPE-LONG");
        nextEvent();

        start("CH2", "LOT-0002");
        GemEventReport started = nextEvent();

        assertThat(started.valueOf(CHAMBER_ID).asAscii()).isEqualTo("CH2");
    }

    @Test
    @DisplayName("한 챔버에서 Lot 을 잇달아 태울 수 있다")
    void runsLotsBackToBack() throws Exception {
        select("CH1", "RECIPE-A");
        nextEvent();

        start("CH1", "LOT-0001");
        nextEvent();
        assertThat(nextEvent().valueOf(LOT_ID).asAscii()).isEqualTo("LOT-0001");

        start("CH1", "LOT-0002");
        nextEvent();
        assertThat(nextEvent().valueOf(LOT_ID).asAscii()).isEqualTo("LOT-0002");
    }

    @Test
    @DisplayName("장비가 모르는 명령은 거절한다")
    void refusesUnknownCommand(){
        assertThat(host.command("LEVITATE", Map.of())).isEqualTo(GemCommandAck.UNKNOWN_COMMAND);
    }

    @Test
    @DisplayName("돌고 있는 챔버 수는 이벤트와 무관하게 언제 물어도 뜻이 있다")
    void runningCountIsAlwaysMeaningful(){
        List<SecsItem> values = host.readVariables(List.of(RUNNING_CHAMBER_COUNT));

        assertThat(values.get(0).asLong(0)).isZero();
    }

    @Test
    @DisplayName("무거운 이상이 걸리면 돌던 공정이 선다")
    void haltingAlarmStopsTheChamber() throws Exception {
        select("CH1", "RECIPE-LONG");
        nextEvent();
        start("CH1", "LOT-0001");
        nextEvent();

        equipment.raiseAlarm(EquipmentCatalog.VACUUM_LOST);

        GemEventReport halted = nextEvent();
        assertThat(halted.eventId()).isEqualTo(PROCESSING_STOPPED);
        assertThat(halted.valueOf(LOT_ID).asAscii()).isEqualTo("LOT-0001");
        assertThat(equipment.chamber("CH1").state()).isEqualTo(ProcessingState.READY);
    }

    @Test
    @DisplayName("가벼운 이상은 알리기만 하고 공정은 이어진다")
    void mildAlarmLetsProcessingContinue() throws Exception {
        select("CH1", "RECIPE-LONG");
        nextEvent();
        start("CH1", "LOT-0001");
        nextEvent();

        equipment.raiseAlarm(EquipmentCatalog.COOLANT_LEVEL_LOW);

        assertThat(events.poll(500, TimeUnit.MILLISECONDS)).isNull();
        assertThat(equipment.chamber("CH1").state()).isEqualTo(ProcessingState.EXECUTING);
    }

    @Test
    @DisplayName("무거운 이상은 돌던 챔버만 세우고 비어 있던 챔버는 건드리지 않는다")
    void haltingAlarmTouchesOnlyRunningChambers() throws Exception {
        select("CH1", "RECIPE-LONG");
        nextEvent();
        start("CH1", "LOT-0001");
        nextEvent();
        select("CH2", "RECIPE-LONG");
        nextEvent();

        equipment.raiseAlarm(EquipmentCatalog.CHAMBER_OVER_TEMPERATURE);

        assertThat(nextEvent().valueOf(CHAMBER_ID).asAscii()).isEqualTo("CH1");
        assertThat(events.poll(500, TimeUnit.MILLISECONDS)).isNull();
        assertThat(equipment.chamber("CH2").state()).isEqualTo(ProcessingState.READY);
    }

    private GemCommandAck select(String chamber, String recipe){
        return host.command("PP-SELECT", Map.of("CHAMBER", chamber, "PPID", recipe));
    }

    private GemCommandAck start(String chamber, String lot){
        return host.command("START", Map.of("CHAMBER", chamber, "LOTID", lot));
    }

    private GemCommandAck stop(String chamber){
        return host.command("STOP", Map.of("CHAMBER", chamber));
    }

    private GemEventReport nextEvent() throws InterruptedException {
        GemEventReport event = events.poll(5, TimeUnit.SECONDS);
        assertThat(event).withFailMessage("기한 안에 이벤트가 올라오지 않았다").isNotNull();
        return event;
    }
}
