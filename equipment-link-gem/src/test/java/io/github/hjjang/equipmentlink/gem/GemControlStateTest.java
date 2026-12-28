package io.github.hjjang.equipmentlink.gem;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 누가 장비를 모는지에 따라 원격 명령의 운명이 갈리는 것을 확인한다.
 *
 * <p>현장에서 장비를 직접 조작하는 사람과 호스트가 동시에 명령하면 사고가 난다.
 * 제어 상태는 그 충돌을 막는 장치이고, 지켜지지 않으면 나머지 기능이 의미가 없다.
 *
 * @author hjjang
 */
@Timeout(20)
class GemControlStateTest extends AbstractGemLinkTest {

    @Test
    @DisplayName("기동 직후 장비는 오프라인이다")
    void startsOffline(){
        assertThat(equipment.controlState()).isEqualTo(GemControlState.EQUIPMENT_OFFLINE);
        assertThat(equipment.controlState().isOnline()).isFalse();
    }

    @Test
    @DisplayName("온라인 요청이 받아들여지면 장비가 고른 상태로 올라간다")
    void onlineRequestAccepted(){
        int acknowledgement = host.requestOnline();

        assertThat(acknowledgement).isZero();
        assertThat(equipment.controlState()).isEqualTo(GemControlState.ONLINE_REMOTE);
    }

    @Test
    @DisplayName("이미 온라인이면 그렇다고 답한다")
    void onlineRequestWhenAlreadyOnline(){
        host.requestOnline();

        assertThat(host.requestOnline()).isEqualTo(2);
        assertThat(equipment.controlState()).isEqualTo(GemControlState.ONLINE_REMOTE);
    }

    @Test
    @DisplayName("호스트가 장비를 오프라인으로 내릴 수 있다")
    void hostCanTakeEquipmentOffline(){
        host.requestOnline();

        assertThat(host.requestOffline()).isZero();
        assertThat(equipment.controlState()).isEqualTo(GemControlState.HOST_OFFLINE);
    }

    @Test
    @DisplayName("오프라인 장비는 원격 명령을 받지 않는다")
    void refusesCommandWhileOffline(){
        AtomicReference<String> reached = new AtomicReference<>();
        equipment.onCommand((command, parameters) -> {
            reached.set(command);
            return GemCommandAck.ACCEPTED;
        });

        GemCommandAck ack = host.command("START", Map.of());

        assertThat(ack).isEqualTo(GemCommandAck.CANNOT_PERFORM_NOW);
        assertThat(reached.get()).isNull();
    }

    @Test
    @DisplayName("조작 패널이 직접 조작을 고르면 온라인이어도 원격 명령을 받지 않는다")
    void refusesCommandWhileLocal(){
        equipment.switchToLocal();
        host.requestOnline();
        equipment.onCommand((command, parameters) -> GemCommandAck.ACCEPTED);

        assertThat(equipment.controlState()).isEqualTo(GemControlState.ONLINE_LOCAL);
        assertThat(host.command("START", Map.of())).isEqualTo(GemCommandAck.CANNOT_PERFORM_NOW);
    }

    @Test
    @DisplayName("원격으로 돌리면 그때부터 명령이 처리기까지 내려간다")
    void acceptsCommandWhenRemote(){
        equipment.switchToLocal();
        host.requestOnline();
        equipment.switchToRemote();
        equipment.onCommand((command, parameters) -> GemCommandAck.ACCEPTED);

        assertThat(equipment.controlState()).isEqualTo(GemControlState.ONLINE_REMOTE);
        assertThat(host.command("START", Map.of())).isEqualTo(GemCommandAck.ACCEPTED);
    }

    @Test
    @DisplayName("명령에 딸린 설정값이 그대로 전달된다")
    void passesCommandParameters(){
        host.requestOnline();
        AtomicReference<Map<String, String>> delivered = new AtomicReference<>();
        equipment.onCommand((command, parameters) -> {
            delivered.set(parameters);
            return GemCommandAck.ACCEPTED;
        });

        Map<String, String> sent = new LinkedHashMap<>();
        sent.put("PPID", "RECIPE-A");
        sent.put("LOTID", "LOT-0001");
        host.command("PP-SELECT", sent);

        assertThat(delivered.get()).containsExactlyEntriesOf(sent);
    }

    @Test
    @DisplayName("장비가 모르는 명령은 그 사유로 돌아온다")
    void unknownCommandIsReported(){
        host.requestOnline();

        assertThat(host.command("NO-SUCH-COMMAND", Map.of())).isEqualTo(GemCommandAck.UNKNOWN_COMMAND);
    }
}
