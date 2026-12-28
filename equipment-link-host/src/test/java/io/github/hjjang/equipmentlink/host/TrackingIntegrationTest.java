package io.github.hjjang.equipmentlink.host;

import io.github.hjjang.equipmentlink.gem.GemIdentity;
import io.github.hjjang.equipmentlink.host.model.Lot;
import io.github.hjjang.equipmentlink.host.model.LotStatus;
import io.github.hjjang.equipmentlink.host.model.WipCount;
import io.github.hjjang.equipmentlink.hsms.HsmsPassiveEndpoint;
import io.github.hjjang.equipmentlink.hsms.HsmsTimers;
import io.github.hjjang.equipmentlink.simulator.EquipmentCatalog;
import io.github.hjjang.equipmentlink.simulator.ProcessRecipe;
import io.github.hjjang.equipmentlink.simulator.VirtualEquipment;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Lot 이 흐름을 지나는 한 바퀴를 끝에서 끝까지 확인한다.
 *
 * <p>데이터베이스도 장비도 흉내 내지 않는다. 진짜 PostgreSQL 을 띄우고 가상 장비를 세워
 * 마주 보게 한다. 부분 유일 색인이나 잠금처럼 데이터베이스가 지켜 주는 것들은
 * 흉내 낸 저장소로는 확인할 방법이 없다.
 *
 * @author hjjang
 */
@SpringBootTest(properties = {"equipment-link.auto-connect=false", "equipment-link.auto-dispatch=false"})
@AutoConfigureMockMvc
@Testcontainers
@Timeout(60)
class TrackingIntegrationTest {

    @Container
    @SuppressWarnings("resource")
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine");

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry){
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired
    private TrackingService tracking;

    @Autowired
    private LotRepository lots;

    @Autowired
    private EquipmentRegistry equipments;

    @Autowired
    private JdbcClient db;

    @Autowired
    private MockMvc web;

    private HsmsTimers timers;
    private HsmsPassiveEndpoint endpoint;
    private VirtualEquipment equipment;

    @BeforeEach
    void prepare() throws Exception {
        db.sql("truncate alarm_history, event_report, lot_history, lot, route_step, route restart identity cascade")
                .update();
        db.sql("insert into route (route_id, description) values ('R-LOGIC', '세 칸짜리 흐름')").update();
        db.sql("insert into route (route_id, description) values ('R-LONG', '오래 걸리는 한 칸')").update();
        for (int stepNo = 1; stepNo <= 3; stepNo++) {
            db.sql("""
                            insert into route_step (route_id, step_no, step_name, recipe_id)
                            values ('R-LOGIC', :stepNo, :stepName, 'RECIPE-A')
                            """)
                    .param("stepNo", stepNo)
                    .param("stepName", "STEP-" + stepNo)
                    .update();
        }
        db.sql("""
                insert into route_step (route_id, step_no, step_name, recipe_id)
                values ('R-LONG', 1, 'SOAK', 'RECIPE-LONG')
                """).update();
        db.sql("insert into route (route_id, description) values ('R-MEDIUM', '잠깐 걸리는 한 칸')").update();
        db.sql("""
                insert into route_step (route_id, step_no, step_name, recipe_id)
                values ('R-MEDIUM', 1, 'BAKE', 'RECIPE-MEDIUM')
                """).update();

        timers = new HsmsTimers(Duration.ofSeconds(2), Duration.ofMillis(100), Duration.ofSeconds(2),
                Duration.ofSeconds(5), Duration.ofSeconds(2), Duration.ofSeconds(30));
        endpoint = new HsmsPassiveEndpoint(0, 1, timers);
        equipment = VirtualEquipment.listenOn(endpoint, new GemIdentity("ETCH-200", "1.4.2"), List.of("CH1", "CH2"));
        EquipmentLink link = EquipmentLink.open("EQ-1", "127.0.0.1", endpoint.port(),
                EquipmentProfile.etch200(), timers, tracking);
        assertThat(equipment.awaitConnection(Duration.ofSeconds(10))).isTrue();
        equipment.loadRecipe(new ProcessRecipe("RECIPE-A", Duration.ofMillis(200)));
        equipment.loadRecipe(new ProcessRecipe("RECIPE-MEDIUM", Duration.ofMillis(1500)));
        equipment.loadRecipe(new ProcessRecipe("RECIPE-LONG", Duration.ofSeconds(20)));
        equipments.register(link);
    }

    @AfterEach
    void release(){
        equipments.close();
        if (equipment != null) {
            equipment.close();
        }
        if (endpoint != null) {
            endpoint.close();
        }
    }

    @Test
    @DisplayName("Lot 이 흐름의 끝까지 지나간다")
    void lotWalksTheWholeRoute(){
        tracking.createLot("LOT-0001", "R-LOGIC");

        for (int stepNo = 1; stepNo <= 3; stepNo++) {
            assertThat(tracking.dispatchNext("EQ-1", "CH1")).isEqualTo("LOT-0001");
            int reached = stepNo + 1;
            waitUntil(() -> lots.findLot("LOT-0001").currentStep() == reached, "다음 스텝으로 넘어가지 않았다");
        }

        assertThat(lots.findLot("LOT-0001").status()).isEqualTo(LotStatus.DONE);
        assertThat(lots.historyOf("LOT-0001"))
                .hasSize(3)
                .allSatisfy(history -> {
                    assertThat(history.trackedOut()).isNotNull();
                    assertThat(history.result()).isEqualTo("COMPLETED");
                });
    }

    @Test
    @DisplayName("투입하면 이력이 열리고 Lot 이 돌고 있다고 표시된다")
    void trackInOpensHistory(){
        tracking.createLot("LOT-LONG", "R-LONG");

        tracking.trackIn("LOT-LONG", "EQ-1", "CH1");

        Lot running = lots.findLot("LOT-LONG");
        assertThat(running.status()).isEqualTo(LotStatus.RUNNING);
        assertThat(lots.historyOf("LOT-LONG")).singleElement().satisfies(history -> {
            assertThat(history.equipmentId()).isEqualTo("EQ-1");
            assertThat(history.chamberId()).isEqualTo("CH1");
            assertThat(history.recipeId()).isEqualTo("RECIPE-LONG");
            assertThat(history.trackedOut()).isNull();
        });
    }

    @Test
    @DisplayName("한 Lot 이 동시에 두 곳에서 도는 것은 데이터베이스가 막는다")
    void databaseRefusesTwoOpenSteps(){
        tracking.createLot("LOT-0001", "R-LOGIC");
        lots.openStep("LOT-0001", 1, "EQ-1", "CH1", "RECIPE-A");

        assertThatThrownBy(() -> lots.openStep("LOT-0001", 1, "EQ-1", "CH2", "RECIPE-A"))
                .isInstanceOf(DuplicateKeyException.class);
    }

    @Test
    @DisplayName("장비가 명령을 받아들이지 않으면 열어 둔 기록을 되돌린다")
    void rollsBackWhenEquipmentRefuses(){
        tracking.createLot("LOT-BUSY", "R-LONG");
        tracking.trackIn("LOT-BUSY", "EQ-1", "CH1");
        tracking.createLot("LOT-NEXT", "R-LONG");

        assertThatThrownBy(() -> tracking.trackIn("LOT-NEXT", "EQ-1", "CH1"))
                .isInstanceOf(TrackingException.class)
                .hasMessageContaining("받아들이지 않았다");

        assertThat(lots.findLot("LOT-NEXT").status()).isEqualTo(LotStatus.WAITING);
        assertThat(lots.historyOf("LOT-NEXT")).isEmpty();
    }

    @Test
    @DisplayName("중단되면 Lot 은 그 스텝에 멈춰 서서 사람의 판단을 기다린다")
    void stoppedLotWaitsForAPerson(){
        tracking.createLot("LOT-LONG", "R-LONG");
        tracking.trackIn("LOT-LONG", "EQ-1", "CH1");

        equipments.linkOf("EQ-1").stopChamber("CH1");

        waitUntil(() -> lots.findLot("LOT-LONG").status() == LotStatus.HOLD, "멈춰 서지 않았다");
        assertThat(lots.findLot("LOT-LONG").currentStep()).isEqualTo(1);
        assertThat(lots.historyOf("LOT-LONG")).singleElement()
                .satisfies(history -> assertThat(history.result()).isEqualTo("STOPPED"));
    }

    @Test
    @DisplayName("기다리는 Lot 을 오래 기다린 차례로 집는다")
    void dispatchesTheLongestWaiting(){
        tracking.createLot("LOT-FIRST", "R-LONG");
        pause();
        tracking.createLot("LOT-SECOND", "R-LONG");

        assertThat(tracking.dispatchNext("EQ-1", "CH1")).isEqualTo("LOT-FIRST");
        assertThat(tracking.dispatchNext("EQ-1", "CH2")).isEqualTo("LOT-SECOND");
    }

    @Test
    @DisplayName("기다리는 Lot 이 없으면 집어 올 것이 없다")
    void dispatchesNothingWhenQueueIsEmpty(){
        assertThat(tracking.dispatchNext("EQ-1", "CH1")).isNull();
    }

    @Test
    @DisplayName("붙어 있지 않은 장비에는 태울 수 없다")
    void refusesUnknownEquipment(){
        tracking.createLot("LOT-0001", "R-LOGIC");

        assertThatThrownBy(() -> tracking.trackIn("LOT-0001", "EQ-9", "CH1"))
                .isInstanceOf(TrackingException.class)
                .hasMessageContaining("붙어 있지 않은 장비");

        // 넘기지 못했으니 열어 둔 기록도 남아서는 안 된다
        assertThat(lots.findLot("LOT-0001").status()).isEqualTo(LotStatus.WAITING);
        assertThat(lots.historyOf("LOT-0001")).isEmpty();
    }

    @Test
    @DisplayName("이미 돌고 있는 Lot 은 다시 태울 수 없다")
    void refusesLotThatIsAlreadyRunning(){
        tracking.createLot("LOT-LONG", "R-LONG");
        tracking.trackIn("LOT-LONG", "EQ-1", "CH1");

        assertThatThrownBy(() -> tracking.trackIn("LOT-LONG", "EQ-1", "CH2"))
                .isInstanceOf(TrackingException.class)
                .hasMessageContaining("태울 수 있는 Lot 이 아니다");
    }

    @Test
    @DisplayName("받은 이벤트는 흐름 처리와 별개로 모두 남는다")
    void everyEventIsRecorded(){
        tracking.createLot("LOT-0001", "R-LOGIC");

        tracking.dispatchNext("EQ-1", "CH1");
        waitUntil(() -> lots.findLot("LOT-0001").currentStep() == 2, "다음 스텝으로 넘어가지 않았다");

        // 레시피 선택 · 시작 · 완료 세 가지가 모두 남는다
        assertThat(lots.countEventReports("LOT-0001")).isGreaterThanOrEqualTo(2);
        assertThat(db.sql("select count(*) from event_report where equipment_id = 'EQ-1'")
                .query(Integer.class).single()).isEqualTo(3);
    }

    @Test
    @DisplayName("쌓인 물량은 아무도 없는 스텝도 0 으로 보여준다")
    void wipShowsEmptyStepsToo(){
        tracking.createLot("LOT-0001", "R-LOGIC");
        tracking.createLot("LOT-0002", "R-LOGIC");

        List<WipCount> wip = lots.wip("R-LOGIC");

        assertThat(wip).hasSize(3);
        assertThat(wip.get(0).waiting()).isEqualTo(2);
        assertThat(wip.get(1).waiting()).isZero();
        assertThat(wip.get(2).waiting()).isZero();
    }

    @Test
    @DisplayName("창구로 Lot 을 올리고 태우고 이력을 볼 수 있다")
    void servesTrackingOverHttp() throws Exception {
        web.perform(post("/api/lots").param("lotId", "LOT-0001").param("routeId", "R-LONG"))
                .andExpect(status().isCreated());

        web.perform(post("/api/lots/LOT-0001/track-in").param("equipmentId", "EQ-1").param("chamberId", "CH1"))
                .andExpect(status().isAccepted());

        web.perform(get("/api/lots/LOT-0001/history"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].chamberId").value("CH1"))
                .andExpect(jsonPath("$[0].trackedOut").doesNotExist());
    }

    @Test
    @DisplayName("태울 수 없는 지시는 창구에서 충돌로 돌려준다")
    void reportsConflictOverHttp() throws Exception {
        web.perform(post("/api/lots/NO-SUCH-LOT/track-in").param("equipmentId", "EQ-1").param("chamberId", "CH1"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("모르는 Lot")));
    }

    @Test
    @DisplayName("가벼운 이상은 Lot 을 멈춰 세우되 공정은 그대로 둔다")
    void mildAlarmHoldsTheLotWhileProcessingContinues(){
        tracking.createLot("LOT-LONG", "R-LONG");
        tracking.trackIn("LOT-LONG", "EQ-1", "CH1");

        equipment.raiseAlarm(EquipmentCatalog.COOLANT_LEVEL_LOW);

        waitUntil(() -> lots.findLot("LOT-LONG").status() == LotStatus.HOLD, "멈춰 서지 않았다");
        // 아직 챔버 안에서 돌고 있으므로 이력은 열린 채로 둔다
        assertThat(lots.historyOf("LOT-LONG")).singleElement()
                .satisfies(history -> assertThat(history.trackedOut()).isNull());
        assertThat(lots.countAlarms("EQ-1")).isEqualTo(1);
    }

    @Test
    @DisplayName("무거운 이상은 공정까지 세우므로 스텝이 중단으로 닫힌다")
    void haltingAlarmClosesTheStepAsStopped(){
        tracking.createLot("LOT-LONG", "R-LONG");
        tracking.trackIn("LOT-LONG", "EQ-1", "CH1");

        equipment.raiseAlarm(EquipmentCatalog.CHAMBER_OVER_TEMPERATURE);

        waitUntil(() -> lots.findLot("LOT-LONG").status() == LotStatus.HOLD, "멈춰 서지 않았다");
        waitUntil(() -> lots.historyOf("LOT-LONG").get(0).trackedOut() != null, "이력이 닫히지 않았다");
        assertThat(lots.historyOf("LOT-LONG")).singleElement()
                .satisfies(history -> assertThat(history.result()).isEqualTo("STOPPED"));
        // 챔버가 비었으므로 다른 Lot 을 받을 수 있다
        assertThat(lots.busyChambersOn("EQ-1")).isEmpty();
    }

    @Test
    @DisplayName("멈춰 선 Lot 은 공정이 끝나도 저절로 풀리지 않는다")
    void heldLotDoesNotResumeOnItsOwn(){
        tracking.createLot("LOT-MED", "R-MEDIUM");
        tracking.trackIn("LOT-MED", "EQ-1", "CH1");
        equipment.raiseAlarm(EquipmentCatalog.COOLANT_LEVEL_LOW);
        waitUntil(() -> lots.findLot("LOT-MED").status() == LotStatus.HOLD, "멈춰 서지 않았다");

        // 공정은 그대로 끝나 완료 보고가 올라온다
        waitUntil(() -> lots.historyOf("LOT-MED").get(0).trackedOut() != null, "공정이 끝나지 않았다");

        assertThat(lots.findLot("LOT-MED").status()).isEqualTo(LotStatus.HOLD);
        assertThat(lots.findLot("LOT-MED").currentStep()).isEqualTo(1);
    }

    @Test
    @DisplayName("멈춘 Lot 을 같은 스텝부터 다시 태울 수 있다")
    void retryPutsTheHeldLotBackInLine(){
        tracking.createLot("LOT-LONG", "R-LONG");
        tracking.trackIn("LOT-LONG", "EQ-1", "CH1");
        equipment.raiseAlarm(EquipmentCatalog.CHAMBER_OVER_TEMPERATURE);
        waitUntil(() -> lots.findLot("LOT-LONG").status() == LotStatus.HOLD, "멈춰 서지 않았다");

        tracking.retryStep("LOT-LONG");

        assertThat(lots.findLot("LOT-LONG").status()).isEqualTo(LotStatus.WAITING);
        assertThat(lots.findLot("LOT-LONG").currentStep()).isEqualTo(1);
        assertThat(tracking.dispatchNext("EQ-1", "CH2")).isEqualTo("LOT-LONG");
    }

    @Test
    @DisplayName("앞선 스텝으로 되돌리면 그 자리부터 다시 지난다")
    void reworkSendsTheLotBack(){
        tracking.createLot("LOT-0001", "R-LOGIC");
        tracking.dispatchNext("EQ-1", "CH1");
        waitUntil(() -> lots.findLot("LOT-0001").currentStep() == 2, "다음 스텝으로 가지 않았다");
        tracking.dispatchNext("EQ-1", "CH1");
        waitUntil(() -> lots.findLot("LOT-0001").currentStep() == 3, "세 번째 스텝으로 가지 않았다");
        tracking.trackIn("LOT-0001", "EQ-1", "CH1");
        equipment.raiseAlarm(EquipmentCatalog.CHAMBER_OVER_TEMPERATURE);
        waitUntil(() -> lots.findLot("LOT-0001").status() == LotStatus.HOLD, "멈춰 서지 않았다");

        tracking.reworkTo("LOT-0001", 2);

        assertThat(lots.findLot("LOT-0001").currentStep()).isEqualTo(2);
        assertThat(lots.findLot("LOT-0001").status()).isEqualTo(LotStatus.WAITING);
    }

    @Test
    @DisplayName("지나지 않은 앞자리로는 되돌릴 수 없다")
    void refusesReworkToAStepNotYetReached(){
        tracking.createLot("LOT-LONG", "R-LONG");
        tracking.trackIn("LOT-LONG", "EQ-1", "CH1");
        equipment.raiseAlarm(EquipmentCatalog.CHAMBER_OVER_TEMPERATURE);
        waitUntil(() -> lots.findLot("LOT-LONG").status() == LotStatus.HOLD, "멈춰 서지 않았다");

        assertThatThrownBy(() -> tracking.reworkTo("LOT-LONG", 5))
                .isInstanceOf(TrackingException.class)
                .hasMessageContaining("되돌릴 수 없는 자리");
    }

    @Test
    @DisplayName("폐기한 Lot 은 더 이상 흐름에 올라오지 않는다")
    void scrappedLotLeavesTheLine(){
        tracking.createLot("LOT-LONG", "R-LONG");
        tracking.trackIn("LOT-LONG", "EQ-1", "CH1");
        equipment.raiseAlarm(EquipmentCatalog.CHAMBER_OVER_TEMPERATURE);
        waitUntil(() -> lots.findLot("LOT-LONG").status() == LotStatus.HOLD, "멈춰 서지 않았다");

        tracking.scrap("LOT-LONG");

        assertThat(lots.findLot("LOT-LONG").status()).isEqualTo(LotStatus.SCRAPPED);
        assertThat(tracking.dispatchNext("EQ-1", "CH2")).isNull();
    }

    @Test
    @DisplayName("멈추지 않은 Lot 의 흐름은 사람이 바꿀 수 없다")
    void refusesToReleaseALotThatIsNotHeld(){
        tracking.createLot("LOT-LONG", "R-LONG");

        assertThatThrownBy(() -> tracking.retryStep("LOT-LONG"))
                .isInstanceOf(TrackingException.class)
                .hasMessageContaining("멈춰 선 Lot 이 아니다");
    }

    @Test
    @DisplayName("끊긴 장비에는 태우지 않고 그 앞에서 멈춘다")
    void refusesToUseADisconnectedEquipment(){
        tracking.createLot("LOT-LONG", "R-LONG");
        equipment.dropConnection();
        waitUntil(() -> !equipments.isReady("EQ-1"), "연결이 끊긴 것으로 보이지 않는다");

        assertThatThrownBy(() -> tracking.trackIn("LOT-LONG", "EQ-1", "CH1"))
                .isInstanceOf(TrackingException.class)
                .hasMessageContaining("지시를 받을 수 없는 장비");

        assertThat(lots.findLot("LOT-LONG").status()).isEqualTo(LotStatus.WAITING);
        assertThat(lots.historyOf("LOT-LONG")).isEmpty();
    }

    @Test
    @DisplayName("다시 붙은 호스트가 끊겨 있던 동안의 보고를 받아 Lot 을 진행시킨다")
    void reconnectingHostPicksUpWhatWasKept(){
        tracking.createLot("LOT-MED", "R-MEDIUM");
        tracking.trackIn("LOT-MED", "EQ-1", "CH1");

        equipment.dropConnection();
        waitUntil(() -> equipment.spoolCount() > 0, "쌓인 보고가 없다");
        // 끊겨 있는 동안 호스트는 아직 끝난 줄 모른다
        assertThat(lots.findLot("LOT-MED").status()).isEqualTo(LotStatus.RUNNING);

        equipments.register(EquipmentLink.open("EQ-1", "127.0.0.1", endpoint.port(),
                EquipmentProfile.etch200(), timers, tracking));

        waitUntil(() -> lots.findLot("LOT-MED").status() == LotStatus.DONE, "쌓여 있던 보고가 반영되지 않았다");
        assertThat(lots.historyOf("LOT-MED")).singleElement()
                .satisfies(history -> assertThat(history.result()).isEqualTo("COMPLETED"));
    }

    @Test
    @DisplayName("이상이 풀린 것도 기록하되, 멈춰 선 Lot 을 저절로 풀지는 않는다")
    void clearedAlarmIsRecordedButDoesNotResume(){
        tracking.createLot("LOT-LONG", "R-LONG");
        tracking.trackIn("LOT-LONG", "EQ-1", "CH1");
        equipment.raiseAlarm(EquipmentCatalog.CHAMBER_OVER_TEMPERATURE);
        waitUntil(() -> lots.findLot("LOT-LONG").status() == LotStatus.HOLD, "멈춰 서지 않았다");

        equipment.clearAlarm(EquipmentCatalog.CHAMBER_OVER_TEMPERATURE);

        waitUntil(() -> lots.countAlarms("EQ-1") == 2, "풀린 기록이 남지 않았다");
        assertThat(lots.findLot("LOT-LONG").status()).isEqualTo(LotStatus.HOLD);
    }

    @Test
    @DisplayName("장비가 기한 안에 답하지 않으면 투입을 되돌린다")
    void slowEquipmentRollsBackTheTrackIn(){
        tracking.createLot("LOT-SLOW", "R-LONG");
        equipment.delayCommands(Duration.ofSeconds(3));

        assertThatThrownBy(() -> tracking.trackIn("LOT-SLOW", "EQ-1", "CH1"))
                .isInstanceOf(RuntimeException.class);

        assertThat(lots.findLot("LOT-SLOW").status()).isEqualTo(LotStatus.WAITING);
        assertThat(lots.historyOf("LOT-SLOW")).isEmpty();
    }

    @Test
    @DisplayName("장비가 기억을 잃고 돌아오면 거기 떠 있던 Lot 을 멈춰 세운다")
    void orphanedLotsAreHeldAfterEquipmentRestart(){
        tracking.createLot("LOT-LONG", "R-LONG");
        tracking.trackIn("LOT-LONG", "EQ-1", "CH1");
        assertThat(lots.findLot("LOT-LONG").status()).isEqualTo(LotStatus.RUNNING);

        restartEquipmentLosingMemory();

        waitUntil(() -> lots.findLot("LOT-LONG").status() == LotStatus.HOLD, "멈춰 서지 않았다");
        assertThat(lots.historyOf("LOT-LONG")).singleElement()
                .satisfies(history -> assertThat(history.result()).isEqualTo("ABORTED"));
        // 챔버가 풀려 다른 Lot 을 받을 수 있다
        assertThat(lots.busyChambersOn("EQ-1")).isEmpty();
    }

    @Test
    @DisplayName("끊겼다 붙었을 뿐이면 돌고 있던 Lot 은 그대로 둔다")
    void stillRunningLotsSurviveAReconnect(){
        tracking.createLot("LOT-LONG", "R-LONG");
        tracking.trackIn("LOT-LONG", "EQ-1", "CH1");

        equipment.dropConnection();
        equipments.register(EquipmentLink.open("EQ-1", "127.0.0.1", endpoint.port(),
                EquipmentProfile.etch200(), timers, tracking));

        assertThat(lots.findLot("LOT-LONG").status()).isEqualTo(LotStatus.RUNNING);
        assertThat(lots.historyOf("LOT-LONG")).singleElement()
                .satisfies(history -> assertThat(history.trackedOut()).isNull());
    }

    /** 장비가 전원을 다시 받은 상황. 같은 자리에 새로 서지만 돌리던 것은 기억하지 못한다. */
    private void restartEquipmentLosingMemory(){
        int port = endpoint.port();
        equipment.close();
        endpoint = new HsmsPassiveEndpoint(port, 1, timers);
        equipment = VirtualEquipment.listenOn(endpoint, new GemIdentity("ETCH-200", "1.4.2"),
                List.of("CH1", "CH2"));
        equipment.loadRecipe(new ProcessRecipe("RECIPE-A", Duration.ofMillis(200)));
        equipment.loadRecipe(new ProcessRecipe("RECIPE-MEDIUM", Duration.ofMillis(1500)));
        equipment.loadRecipe(new ProcessRecipe("RECIPE-LONG", Duration.ofSeconds(20)));
        equipments.register(EquipmentLink.open("EQ-1", "127.0.0.1", port,
                EquipmentProfile.etch200(), timers, tracking));
    }

    private void waitUntil(BooleanSupplier condition, String what){
        long deadline = System.currentTimeMillis() + 15000;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            pause();
        }
        throw new AssertionError("기한 안에 " + what);
    }

    private void pause(){
        try {
            Thread.sleep(20);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
