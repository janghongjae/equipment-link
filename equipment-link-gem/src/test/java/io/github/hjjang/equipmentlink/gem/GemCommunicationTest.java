package io.github.hjjang.equipmentlink.gem;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 연결이 선 것과 통신이 성립한 것은 다르다는 점을 확인한다.
 *
 * <p>HSMS 가 SELECTED 여도 S1F13/F14 전에는 상대가 어떤 장비인지 알 수 없다.
 *
 * @author hjjang
 */
@Timeout(20)
class GemCommunicationTest extends AbstractGemLinkTest {

    @Test
    @DisplayName("연결만으로는 통신이 성립하지 않는다")
    void connectionAloneIsNotCommunication(){
        assertThat(host.communicationState()).isEqualTo(GemCommunicationState.NOT_COMMUNICATING);
        assertThat(equipment.communicationState()).isEqualTo(GemCommunicationState.NOT_COMMUNICATING);
    }

    @Test
    @DisplayName("S1F13 이 성립하면 양쪽이 통신 중이 된다")
    void establishCommunication(){
        host.establishCommunication();

        assertThat(host.communicationState()).isEqualTo(GemCommunicationState.COMMUNICATING);
        assertThat(equipment.communicationState()).isEqualTo(GemCommunicationState.COMMUNICATING);
    }

    @Test
    @DisplayName("확립과 함께 장비의 모델명과 판번호를 받아 둔다")
    void learnsEquipmentIdentity(){
        host.establishCommunication();

        assertThat(host.equipmentIdentity()).isEqualTo(EQUIPMENT_IDENTITY);
    }

    @Test
    @DisplayName("통신을 꺼 둔 장비는 확립 요청을 거절한다")
    void deniedWhileCommunicationDisabled(){
        equipment.disableCommunication();

        assertThatThrownBy(() -> host.establishCommunication())
                .isInstanceOf(GemException.class)
                .hasMessageContaining("COMMACK=1");
        assertThat(host.communicationState()).isEqualTo(GemCommunicationState.NOT_COMMUNICATING);
    }

    @Test
    @DisplayName("거절당해도 되풀이 걸어 장비가 준비되면 성립한다")
    void retriesUntilEquipmentIsReady(){
        equipment.disableCommunication();
        CompletableFuture<Void> readied = CompletableFuture.runAsync(() -> {
            sleep(400);
            equipment.enableCommunication();
        });

        host.establishCommunication(Duration.ofSeconds(5));

        readied.join();
        assertThat(host.communicationState()).isEqualTo(GemCommunicationState.COMMUNICATING);
    }

    @Test
    @DisplayName("S1F1 에 장비가 신원으로 답한다")
    void answersAreYouThere(){
        assertThat(host.areYouThere()).isEqualTo(EQUIPMENT_IDENTITY);
    }

    private static void sleep(long millis){
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
