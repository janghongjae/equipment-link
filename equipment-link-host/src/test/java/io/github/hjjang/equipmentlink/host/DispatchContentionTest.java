package io.github.hjjang.equipmentlink.host;

import io.github.hjjang.equipmentlink.gem.GemIdentity;
import io.github.hjjang.equipmentlink.host.model.LotStatus;
import io.github.hjjang.equipmentlink.hsms.HsmsPassiveEndpoint;
import io.github.hjjang.equipmentlink.hsms.HsmsTimers;
import io.github.hjjang.equipmentlink.simulator.ProcessRecipe;
import io.github.hjjang.equipmentlink.simulator.VirtualEquipment;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 여럿이 한꺼번에 달려들 때도 지켜져야 하는 것들을 확인한다.
 *
 * <p>여기서 재는 것은 빠르기가 아니라 **압력 아래에서 약속이 지켜지는가**다.
 * 같은 Lot 이 두 곳에서 돌지 않는다는 것, 집어 간 Lot 이 겹치지 않는다는 것은
 * 한 번에 하나씩 할 때는 저절로 지켜져 확인할 거리가 없다.
 *
 * <p>잠금과 색인은 한가할 때는 있으나 없으나 같아 보인다.
 * 쓸모가 드러나는 것은 동시에 들어올 때뿐이다.
 *
 * @author hjjang
 */
@Timeout(120)
class DispatchContentionTest extends AbstractHostTest {

    private static final int CHAMBERS = 30;

    @Autowired
    private TrackingService tracking;

    @Autowired
    private LotRepository lots;

    @Autowired
    private EquipmentRegistry equipments;

    @Autowired
    private TransactionTemplate transactions;

    @Autowired
    private JdbcClient db;

    private HsmsPassiveEndpoint endpoint;
    private VirtualEquipment equipment;
    private ExecutorService workers;

    @BeforeEach
    void prepare(){
        db.sql("truncate alarm_history, event_report, lot_history, lot, route_step, route restart identity cascade")
                .update();
        db.sql("insert into route (route_id, description) values ('R-SOAK', '오래 걸리는 한 칸')").update();
        db.sql("""
                insert into route_step (route_id, step_no, step_name, recipe_id)
                values ('R-SOAK', 1, 'SOAK', 'RECIPE-SOAK')
                """).update();

        List<String> chambers = new ArrayList<>();
        for (int i = 1; i <= CHAMBERS; i++) {
            chambers.add("CH%02d".formatted(i));
        }
        HsmsTimers timers = new HsmsTimers(Duration.ofSeconds(10), Duration.ofMillis(100), Duration.ofSeconds(5),
                Duration.ofSeconds(10), Duration.ofSeconds(5), Duration.ofSeconds(30));
        endpoint = new HsmsPassiveEndpoint(0, 1, timers);
        equipment = VirtualEquipment.listenOn(endpoint, new GemIdentity("ETCH-200", "1.4.2"), chambers);
        equipments.register(EquipmentLink.open("EQ-1", "127.0.0.1", endpoint.port(),
                EquipmentProfile.etch200(), timers, tracking));
        // 공정이 끝나 버리면 챔버가 비어 경합을 볼 수 없다
        equipment.loadRecipe(new ProcessRecipe("RECIPE-SOAK", Duration.ofMinutes(5)));
        workers = Executors.newFixedThreadPool(12);
    }

    @AfterEach
    void release(){
        workers.shutdownNow();
        equipments.close();
        if (equipment != null) {
            equipment.close();
        }
        if (endpoint != null) {
            endpoint.close();
        }
    }

    @Test
    @DisplayName("여럿이 동시에 집어 가도 같은 Lot 을 두 번 집지 않는다")
    void concurrentClaimsNeverHandOutTheSameLot() throws Exception {
        int waiting = 100;
        for (int i = 1; i <= waiting; i++) {
            tracking.createLot("LOT-%03d".formatted(i), "R-SOAK");
        }
        List<String> claimed = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch gate = new CountDownLatch(1);

        List<Future<?>> running = new ArrayList<>();
        for (int worker = 0; worker < 10; worker++) {
            running.add(workers.submit((Callable<Void>) () -> {
                gate.await();
                while (true) {
                    String picked = transactions.execute(status -> {
                        String lotId = lots.claimWaitingLot();
                        if (lotId != null) {
                            lots.moveLot(lotId, 1, LotStatus.RUNNING);
                        }
                        return lotId;
                    });
                    if (picked == null) {
                        return null;
                    }
                    claimed.add(picked);
                }
            }));
        }
        gate.countDown();
        for (Future<?> each : running) {
            each.get(60, TimeUnit.SECONDS);
        }

        assertThat(claimed).hasSize(waiting).doesNotHaveDuplicates();
    }

    @Test
    @DisplayName("한 Lot 을 여러 자리에 동시에 태우려 하면 한 자리만 성립한다")
    void onlyOneSimultaneousTrackInSurvives() throws Exception {
        tracking.createLot("LOT-RACE", "R-SOAK");
        AtomicInteger accepted = new AtomicInteger();
        CountDownLatch gate = new CountDownLatch(1);

        List<Future<?>> running = new ArrayList<>();
        for (int attempt = 1; attempt <= 8; attempt++) {
            String chamber = "CH%02d".formatted(attempt);
            running.add(workers.submit((Callable<Void>) () -> {
                gate.await();
                try {
                    tracking.trackIn("LOT-RACE", "EQ-1", chamber);
                    accepted.incrementAndGet();
                } catch (RuntimeException e) {
                    // 자리를 먼저 잡은 쪽이 있으면 나머지는 여기로 온다
                }
                return null;
            }));
        }
        gate.countDown();
        for (Future<?> each : running) {
            each.get(60, TimeUnit.SECONDS);
        }

        assertThat(accepted.get()).isEqualTo(1);
        assertThat(openSteps("LOT-RACE")).isEqualTo(1);
        assertThat(lots.findLot("LOT-RACE").status()).isEqualTo(LotStatus.RUNNING);
    }

    @Test
    @DisplayName("빈 챔버를 한꺼번에 채워도 Lot 이 겹쳐 들어가지 않는다")
    void concurrentDispatchFillsChambersWithoutOverlap() throws Exception {
        for (int i = 1; i <= CHAMBERS; i++) {
            tracking.createLot("LOT-%03d".formatted(i), "R-SOAK");
        }
        List<String> dispatched = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch gate = new CountDownLatch(1);

        List<Future<?>> running = new ArrayList<>();
        for (int i = 1; i <= CHAMBERS; i++) {
            String chamber = "CH%02d".formatted(i);
            running.add(workers.submit((Callable<Void>) () -> {
                gate.await();
                String lotId = tracking.dispatchNext("EQ-1", chamber);
                if (lotId != null) {
                    dispatched.add(lotId);
                }
                return null;
            }));
        }
        gate.countDown();
        for (Future<?> each : running) {
            each.get(90, TimeUnit.SECONDS);
        }

        assertThat(dispatched).hasSize(CHAMBERS).doesNotHaveDuplicates();
        assertThat(db.sql("select count(*) from lot_history where tracked_out is null")
                .query(Integer.class).single()).isEqualTo(CHAMBERS);
        assertThat(lots.busyChambersOn("EQ-1")).hasSize(CHAMBERS).doesNotHaveDuplicates();
    }

    private int openSteps(String lotId){
        return db.sql("select count(*) from lot_history where lot_id = :lotId and tracked_out is null")
                .param("lotId", lotId)
                .query(Integer.class)
                .single();
    }
}
