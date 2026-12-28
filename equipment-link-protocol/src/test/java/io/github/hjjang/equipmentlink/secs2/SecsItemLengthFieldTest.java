package io.github.hjjang.equipmentlink.secs2;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 길이 필드가 1~3바이트로 늘어나는 경계를 확인한다.
 *
 * <p>길이 바이트 수는 머리 바이트의 하위 2비트에 들어간다.
 * 경계를 한 칸 잘못 잡으면 그 뒤의 모든 항목이 어긋나 메시지 전체가 깨지므로,
 * 늘어나는 지점을 값으로 고정해 둔다.
 *
 * @author hjjang
 */
class SecsItemLengthFieldTest {

    @Test
    @DisplayName("본문이 255바이트까지는 길이 필드가 1바이트다")
    void singleLengthByteUpTo255(){
        byte[] encoded = SecsItem.binary(new byte[255]).encode();

        assertThat(lengthByteCount(encoded)).isEqualTo(1);
        assertThat(encoded).hasSize(1 + 1 + 255);
    }

    @Test
    @DisplayName("본문이 256바이트가 되면 길이 필드가 2바이트로 늘어난다")
    void twoLengthBytesFrom256(){
        byte[] encoded = SecsItem.binary(new byte[256]).encode();

        assertThat(lengthByteCount(encoded)).isEqualTo(2);
        assertThat(encoded).hasSize(1 + 2 + 256);
    }

    @Test
    @DisplayName("본문이 65535바이트까지는 길이 필드가 2바이트다")
    void twoLengthBytesUpTo65535(){
        byte[] encoded = SecsItem.binary(new byte[65535]).encode();

        assertThat(lengthByteCount(encoded)).isEqualTo(2);
    }

    @Test
    @DisplayName("본문이 65536바이트가 되면 길이 필드가 3바이트로 늘어난다")
    void threeLengthBytesFrom65536(){
        byte[] encoded = SecsItem.binary(new byte[65536]).encode();

        assertThat(lengthByteCount(encoded)).isEqualTo(3);
        assertThat(encoded).hasSize(1 + 3 + 65536);
    }

    @Test
    @DisplayName("경계를 넘긴 본문도 왕복이 성립한다")
    void largeBodyRoundTrip(){
        byte[] body = new byte[70000];
        body[0] = 0x11;
        body[69999] = 0x22;

        SecsItem restored = SecsItem.decode(SecsItem.binary(body).encode());

        assertThat(restored.size()).isEqualTo(70000);
        assertThat(restored.asBytes()[69999]).isEqualTo((byte) 0x22);
    }

    @Test
    @DisplayName("리스트의 길이 필드는 바이트 수가 아니라 원소 개수다")
    void listLengthCountsElements(){
        SecsItem list = SecsItem.list(SecsItem.binary(new byte[300]), SecsItem.binary(new byte[300]));

        byte[] encoded = list.encode();

        assertThat(lengthByteCount(encoded)).isEqualTo(1);
        assertThat(encoded[1]).isEqualTo((byte) 2);
    }

    @Test
    @DisplayName("최소 길이로 쓰지 않은 장비 메시지도 해석한다")
    void acceptsNonMinimalLengthField(){
        // 머리 = (ASCII 16 << 2) | 길이바이트 3개, 길이 = 0x000003, 본문 = "ABC"
        byte[] handmade = {0x43, 0x00, 0x00, 0x03, 'A', 'B', 'C'};

        SecsItem restored = SecsItem.decode(handmade);

        assertThat(restored.asAscii()).isEqualTo("ABC");
        assertThat(restored).isEqualTo(SecsItem.ascii("ABC"));
    }

    private int lengthByteCount(byte[] encoded){
        return encoded[0] & 0x03;
    }
}
