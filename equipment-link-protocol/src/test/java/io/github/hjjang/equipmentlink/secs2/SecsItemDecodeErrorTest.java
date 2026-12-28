package io.github.hjjang.equipmentlink.secs2;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 손상되거나 표준을 벗어난 바이트열을 만났을 때 어디서 멈추는지 확인한다.
 *
 * <p>통신 상대가 어떤 바이트를 보낼지는 통제할 수 없다.
 * 깨진 입력에 예외가 아니라 엉뚱한 값을 내놓는 것이 가장 나쁘므로, 실패 지점을 고정해 둔다.
 *
 * @author hjjang
 */
class SecsItemDecodeErrorTest {

    @Test
    @DisplayName("표준에 없는 포맷 코드는 거절한다")
    void rejectsUnknownFormatCode(){
        // 포맷 코드 1은 표준에 정의되어 있지 않다
        byte[] handmade = {0x05, 0x00};

        assertThatThrownBy(() -> SecsItem.decode(handmade))
                .isInstanceOf(SecsFormatException.class)
                .hasMessageContaining("알 수 없는 포맷 코드");
    }

    @Test
    @DisplayName("길이 필드가 0바이트인 머리는 거절한다")
    void rejectsZeroLengthField(){
        byte[] handmade = {0x40};

        assertThatThrownBy(() -> SecsItem.decode(handmade))
                .isInstanceOf(SecsFormatException.class)
                .hasMessageContaining("길이 필드가 0바이트");
    }

    @Test
    @DisplayName("본문이 선언된 길이보다 짧으면 거절한다")
    void rejectsTruncatedBody(){
        // A 항목 5바이트를 선언해 놓고 3바이트만 보낸 경우
        byte[] handmade = {0x41, 0x05, 'A', 'B', 'C'};

        assertThatThrownBy(() -> SecsItem.decode(handmade))
                .isInstanceOf(SecsFormatException.class)
                .hasMessageContaining("본문이 모자란다");
    }

    @Test
    @DisplayName("값 크기의 배수가 아닌 본문은 거절한다")
    void rejectsMisalignedBody(){
        // I4 항목인데 본문이 3바이트다
        byte[] handmade = {0x71, 0x03, 0x00, 0x00, 0x01};

        assertThatThrownBy(() -> SecsItem.decode(handmade))
                .isInstanceOf(SecsFormatException.class)
                .hasMessageContaining("값 크기의 배수가 아니다");
    }

    @Test
    @DisplayName("선언한 개수보다 원소가 적은 리스트는 거절한다")
    void rejectsListWithMissingElement(){
        // 원소 2개를 선언해 놓고 1개만 보낸 경우
        byte[] handmade = {0x01, 0x02, 0x41, 0x01, 'A'};

        assertThatThrownBy(() -> SecsItem.decode(handmade))
                .isInstanceOf(SecsFormatException.class)
                .hasMessageContaining("바이트가 끝났다");
    }

    @Test
    @DisplayName("항목을 읽고 바이트가 남으면 거절한다")
    void rejectsTrailingBytes(){
        byte[] handmade = {0x41, 0x01, 'A', 0x00, 0x00};

        assertThatThrownBy(() -> SecsItem.decode(handmade))
                .isInstanceOf(SecsFormatException.class)
                .hasMessageContaining("2바이트가 남았다");
    }

    @Test
    @DisplayName("자료형이 맞지 않는 접근은 거절한다")
    void rejectsWrongTypeAccess(){
        SecsItem text = SecsItem.ascii("LOT-0001");

        assertThatThrownBy(text::items)
                .isInstanceOf(SecsFormatException.class)
                .hasMessageContaining("리스트가 아닌");
        assertThatThrownBy(() -> text.asDouble(0))
                .isInstanceOf(SecsFormatException.class)
                .hasMessageContaining("실수형이 아닌");
    }
}
