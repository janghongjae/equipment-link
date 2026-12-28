package io.github.hjjang.equipmentlink.hsms;

import io.github.hjjang.equipmentlink.secs2.SecsItem;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 머리 10바이트의 조립과 해석을 확인한다.
 *
 * <p>Byte2·Byte3은 메시지 성격에 따라 뜻이 달라지는 자리다.
 * 같은 두 바이트를 다르게 읽어야 하므로, 성격별로 값이 제자리에 들어가는지 고정해 둔다.
 *
 * @author hjjang
 */
class HsmsMessageCodecTest {

    @Test
    @DisplayName("데이터 메시지는 머리와 본문을 그대로 왕복한다")
    void dataMessageRoundTrip(){
        HsmsMessage original = HsmsMessage.data(5, 6, 11, true, 1234, SecsItem.ascii("LOT-0001"));

        HsmsMessage restored = HsmsMessage.decode(original.encode());

        assertThat(restored).isEqualTo(original);
        assertThat(restored.sessionId()).isEqualTo(5);
        assertThat(restored.stream()).isEqualTo(6);
        assertThat(restored.function()).isEqualTo(11);
        assertThat(restored.waitBit()).isTrue();
        assertThat(restored.systemBytes()).isEqualTo(1234);
        assertThat(restored.body().asAscii()).isEqualTo("LOT-0001");
    }

    @Test
    @DisplayName("W-bit는 Byte2의 최상위 비트에 실린다")
    void waitBitRidesOnByte2(){
        byte[] waiting = HsmsMessage.data(1, 6, 11, true, 1, null).encode();
        byte[] notWaiting = HsmsMessage.data(1, 6, 11, false, 1, null).encode();

        assertThat(waiting[2]).isEqualTo((byte) 0x86);
        assertThat(notWaiting[2]).isEqualTo((byte) 0x06);
    }

    @Test
    @DisplayName("본문 없는 데이터 메시지는 머리 10바이트로 끝난다")
    void dataMessageWithoutBody(){
        byte[] encoded = HsmsMessage.data(1, 1, 1, true, 7, null).encode();

        assertThat(encoded).hasSize(10);
        assertThat(HsmsMessage.decode(encoded).body()).isNull();
    }

    @Test
    @DisplayName("응답은 함수 번호를 하나 올리고 SystemBytes를 물려받는다")
    void replyKeepsTransactionIdentity(){
        HsmsMessage request = HsmsMessage.data(5, 6, 11, true, 99, SecsItem.ascii("REQ"));

        HsmsMessage reply = request.replyWith(SecsItem.ascii("ACK"));

        assertThat(reply.stream()).isEqualTo(6);
        assertThat(reply.function()).isEqualTo(12);
        assertThat(reply.systemBytes()).isEqualTo(99);
        assertThat(reply.waitBit()).isFalse();
        assertThat(reply.isDataResponse()).isTrue();
    }

    @Test
    @DisplayName("Select 응답의 처리 결과는 Byte3에 실린다")
    void selectResponseCarriesStatus(){
        HsmsMessage restored = HsmsMessage.decode(HsmsMessage.selectResponse(5, 3, 1).encode());

        assertThat(restored.type()).isEqualTo(HsmsMessageType.SELECT_RESPONSE);
        assertThat(restored.controlStatus()).isEqualTo(1);
    }

    @Test
    @DisplayName("Linktest는 특정 세션에 속하지 않아 세션 ID가 0xFFFF다")
    void linktestUsesReservedSessionId(){
        assertThat(HsmsMessage.linktestRequest(8).sessionId()).isEqualTo(0xFFFF);
        assertThat(HsmsMessage.decode(HsmsMessage.linktestRequest(8).encode()).sessionId()).isEqualTo(0xFFFF);
    }

    @Test
    @DisplayName("Reject는 거절 사유를 싣는다")
    void rejectCarriesReason(){
        HsmsMessage restored = HsmsMessage.decode(HsmsMessage.rejectRequest(4, 3, 4).encode());

        assertThat(restored.type()).isEqualTo(HsmsMessageType.REJECT_REQUEST);
        assertThat(restored.rejectReason()).isEqualTo(4);
    }

    @Test
    @DisplayName("머리가 10바이트에 못 미치면 거절한다")
    void rejectsShortHeader(){
        assertThatThrownBy(() -> HsmsMessage.decode(new byte[9]))
                .isInstanceOf(HsmsException.class)
                .hasMessageContaining("머리 10바이트에 못 미친다");
    }

    @Test
    @DisplayName("SECS-II가 아닌 PType은 거절한다")
    void rejectsUnknownPresentationType(){
        byte[] message = HsmsMessage.data(1, 1, 1, true, 1, null).encode();
        message[4] = 1;

        assertThatThrownBy(() -> HsmsMessage.decode(message))
                .isInstanceOf(HsmsException.class)
                .hasMessageContaining("SECS-II 가 아닌 PType");
    }

    @Test
    @DisplayName("표준에 없는 SType은 거절한다")
    void rejectsUnknownSessionType(){
        byte[] message = HsmsMessage.data(1, 1, 1, true, 1, null).encode();
        message[5] = 8;

        assertThatThrownBy(() -> HsmsMessage.decode(message))
                .isInstanceOf(HsmsException.class)
                .hasMessageContaining("알 수 없는 SType");
    }

    @Test
    @DisplayName("제어 메시지에 본문이 붙으면 거절한다")
    void rejectsControlMessageWithBody(){
        byte[] control = HsmsMessage.linktestRequest(1).encode();
        byte[] withBody = new byte[control.length + 2];
        System.arraycopy(control, 0, withBody, 0, control.length);

        assertThatThrownBy(() -> HsmsMessage.decode(withBody))
                .isInstanceOf(HsmsException.class)
                .hasMessageContaining("제어 메시지에 본문이 붙었다");
    }

    @Test
    @DisplayName("Stream은 7비트를 넘을 수 없다")
    void rejectsOversizedStream(){
        assertThatThrownBy(() -> HsmsMessage.data(1, 128, 1, true, 1, null))
                .isInstanceOf(HsmsException.class)
                .hasMessageContaining("7비트에 담겨야 한다");
    }

    @Test
    @DisplayName("제어 메시지에서 데이터 접근자를 쓸 수 없다")
    void rejectsDataAccessOnControlMessage(){
        HsmsMessage linktest = HsmsMessage.linktestRequest(1);

        assertThatThrownBy(linktest::stream)
                .isInstanceOf(HsmsException.class)
                .hasMessageContaining("데이터 메시지가 아니다");
    }
}
