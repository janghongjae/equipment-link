package io.github.hjjang.equipmentlink.gem;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 장비가 알려 오는 이상을 확인한다.
 *
 * <p>이상은 이벤트와 다르다. 이벤트는 "이런 일이 있었다"고 지나가지만, 이상은 걸린 채로 남아 있다가
 * 풀린다. 그래서 같은 번호로 걸림과 풀림이 짝을 이뤄 올라오고, 짝이 맞지 않으면
 * 호스트는 이미 해소된 이상을 계속 안고 있게 된다.
 *
 * @author hjjang
 */
@Timeout(20)
class GemAlarmTest extends AbstractGemLinkTest {

    private static final long OVER_TEMPERATURE = 7001;
    private static final long VACUUM_LOST = 7002;
    private static final long UNDECLARED_ALARM = 7999;

    private final BlockingQueue<GemAlarm> alarms = new LinkedBlockingQueue<>();

    @BeforeEach
    void declareAlarms(){
        equipment.declareAlarm(OVER_TEMPERATURE, "Chamber temperature out of range");
        equipment.declareAlarm(VACUUM_LOST, "Vacuum lost");
        host.onAlarm(alarms::add);
        host.establishCommunication();
    }

    @Test
    @DisplayName("이상이 걸리면 번호와 설명이 함께 올라온다")
    void raisedAlarmReachesHost() throws Exception {
        equipment.raiseAlarm(OVER_TEMPERATURE);

        GemAlarm reported = nextAlarm();
        assertThat(reported.alarmId()).isEqualTo(OVER_TEMPERATURE);
        assertThat(reported.text()).isEqualTo("Chamber temperature out of range");
        assertThat(reported.raised()).isTrue();
    }

    @Test
    @DisplayName("풀리면 같은 번호로 풀렸다고 올라온다")
    void clearedAlarmReachesHost() throws Exception {
        equipment.raiseAlarm(OVER_TEMPERATURE);
        nextAlarm();

        equipment.clearAlarm(OVER_TEMPERATURE);

        GemAlarm cleared = nextAlarm();
        assertThat(cleared.alarmId()).isEqualTo(OVER_TEMPERATURE);
        assertThat(cleared.raised()).isFalse();
    }

    @Test
    @DisplayName("이미 걸린 이상을 다시 걸어도 한 번만 알린다")
    void doesNotRepeatAnAlreadyRaisedAlarm() throws Exception {
        equipment.raiseAlarm(OVER_TEMPERATURE);
        nextAlarm();

        equipment.raiseAlarm(OVER_TEMPERATURE);

        assertThat(alarms.poll(500, TimeUnit.MILLISECONDS)).isNull();
    }

    @Test
    @DisplayName("걸리지 않은 이상을 푸는 것은 아무 일도 아니다")
    void clearingAnAlarmThatWasNeverRaisedDoesNothing() throws Exception {
        equipment.clearAlarm(VACUUM_LOST);

        assertThat(alarms.poll(500, TimeUnit.MILLISECONDS)).isNull();
    }

    @Test
    @DisplayName("꺼 둔 이상은 걸려도 알리지 않는다")
    void doesNotReportDisabledAlarm() throws Exception {
        host.disableAlarms(OVER_TEMPERATURE);

        equipment.raiseAlarm(OVER_TEMPERATURE);

        assertThat(alarms.poll(500, TimeUnit.MILLISECONDS)).isNull();
    }

    @Test
    @DisplayName("전체를 껐다가 필요한 것만 다시 켤 수 있다")
    void switchesAlarmsInBulkThenOneByOne() throws Exception {
        host.disableAlarms(0);
        host.enableAlarms(VACUUM_LOST);

        equipment.raiseAlarm(OVER_TEMPERATURE);
        equipment.raiseAlarm(VACUUM_LOST);

        assertThat(nextAlarm().alarmId()).isEqualTo(VACUUM_LOST);
        assertThat(alarms.poll(300, TimeUnit.MILLISECONDS)).isNull();
    }

    @Test
    @DisplayName("장비가 내지 않는 이상은 켤 수 없다")
    void refusesUnknownAlarm(){
        assertThatThrownBy(() -> host.enableAlarms(UNDECLARED_ALARM))
                .isInstanceOf(GemException.class)
                .hasMessageContaining("ACKC5=1");
    }

    @Test
    @DisplayName("이상은 이벤트 설정과 따로 논다")
    void alarmsAreIndependentOfEventReporting() throws Exception {
        equipment.declareEvent(5001);
        equipment.declareVariable(GemVariable.fixed(101, "Dummy", "",
                io.github.hjjang.equipmentlink.secs2.SecsItem.ascii("X")));
        host.defineReport(1, List.of(101L));
        host.linkEvent(5001, List.of(1L));
        host.disableEvents(List.of(5001L));

        equipment.raiseAlarm(VACUUM_LOST);

        assertThat(nextAlarm().alarmId()).isEqualTo(VACUUM_LOST);
    }

    private GemAlarm nextAlarm() throws InterruptedException {
        GemAlarm alarm = alarms.poll(3, TimeUnit.SECONDS);
        assertThat(alarm).withFailMessage("기한 안에 이상 보고가 올라오지 않았다").isNotNull();
        return alarm;
    }
}
