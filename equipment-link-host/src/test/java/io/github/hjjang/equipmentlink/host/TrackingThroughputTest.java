package io.github.hjjang.equipmentlink.host;

import io.github.hjjang.equipmentlink.gem.GemIdentity;
import io.github.hjjang.equipmentlink.hsms.HsmsPassiveEndpoint;
import io.github.hjjang.equipmentlink.hsms.HsmsTimers;
import io.github.hjjang.equipmentlink.simulator.ProcessRecipe;
import io.github.hjjang.equipmentlink.simulator.VirtualEquipment;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Lot 이 흐름을 지나는 데 드는 값을 잰다.
 *
 * <p>여기서 나오는 수치는 **장비가 일하는 시간을 뺀 나머지**를 말해 준다.
 * 공정 시간을 아주 짧게 잡아 두었으므로, 걸린 시간의 대부분은 호스트가 치르는 값이다.
 * 명령을 보내고 응답을 받고, 이벤트를 받아 풀고, 기록을 남기는 데 드는 몫이다.
 *
 * <p>상대가 가상 장비이므로 이 숫자를 실제 라인의 처리량이라고 말할 수는 없다.
 * 쓸모는 다른 데 있다 — 고치고 나서 느려지지 않았는지 견줘 보는 기준이 된다.
 *
 * @author hjjang
 */
@Tag("load")
@Timeout(300)
class TrackingThroughputTest extends AbstractHostTest {

    private static final int CHAMBERS = 8;
    private static final int LOTS = 120;

    @Autowired
    private TrackingService tracking;

    @Autowired
    private LotRepository lots;

    @Autowired
    private EquipmentRegistry equipments;

    @Autowired
    private JdbcClient db;

    private final List<String> chambers = new ArrayList<>();

    private HsmsPassiveEndpoint endpoint;
    private VirtualEquipment equipment;

    @BeforeEach
    void prepare(){
        db.sql("truncate alarm_history, event_report, lot_history, lot, route_step, route restart identity cascade")
                .update();
        db.sql("insert into route (route_id, description) values ('R-FAST', '한 칸')").update();
        db.sql("""
                insert into route_step (route_id, step_no, step_name, recipe_id)
                values ('R-FAST', 1, 'BAKE', 'RECIPE-FAST')
                """).update();

        chambers.clear();
        for (int i = 1; i <= CHAMBERS; i++) {
            chambers.add("CH%02d".formatted(i));
        }
        HsmsTimers timers = new HsmsTimers(Duration.ofSeconds(10), Duration.ofMillis(100), Duration.ofSeconds(5),
                Duration.ofSeconds(10), Duration.ofSeconds(5), Duration.ofSeconds(60));
        endpoint = new HsmsPassiveEndpoint(0, 1, timers);
        equipment = VirtualEquipment.listenOn(endpoint, new GemIdentity("ETCH-200", "1.4.2"), chambers);
        equipments.register(EquipmentLink.open("EQ-1", "127.0.0.1", endpoint.port(),
                EquipmentProfile.etch200(), timers, tracking));
        // 공정 시간을 짧게 두어, 걸린 시간의 대부분이 호스트가 치르는 값이 되게 한다
        equipment.loadRecipe(new ProcessRecipe("RECIPE-FAST", Duration.ofMillis(50)));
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
    @DisplayName("한 칸짜리 흐름을 Lot 이 지나는 처리량")
    void measuresLotThroughput() throws Exception {
        for (int i = 1; i <= LOTS; i++) {
            tracking.createLot("LOT-%04d".formatted(i), "R-FAST");
        }

        long startedAt = System.nanoTime();
        while (finished() < LOTS) {
            fillIdleChambers();
            Thread.sleep(2);
        }
        long elapsedMillis = (System.nanoTime() - startedAt) / 1_000_000;
        double perSecond = LOTS * 1000.0 / Math.max(elapsedMillis, 1);

        System.out.printf("[재기] Lot 완주 %d개 / 챔버 %d개 : %,d ms, 초당 %.1f 개, Lot 당 %.1f ms%n",
                LOTS, CHAMBERS, elapsedMillis, perSecond, elapsedMillis / (double) LOTS);
        System.out.printf("[재기] 남긴 이벤트 기록          : %,d 건%n",
                db.sql("select count(*) from event_report").query(Integer.class).single());

        assertThat(finished()).isEqualTo(LOTS);
        assertThat(perSecond).isGreaterThan(2.0);
    }

    private void fillIdleChambers(){
        Set<String> busy = Set.copyOf(lots.busyChambersOn("EQ-1"));
        for (String chamber : chambers) {
            if (busy.contains(chamber)) {
                continue;
            }
            try {
                if (tracking.dispatchNext("EQ-1", chamber) == null) {
                    return;
                }
            } catch (RuntimeException e) {
                return;
            }
        }
    }

    private int finished(){
        return db.sql("select count(*) from lot where status = 'DONE'").query(Integer.class).single();
    }
}
