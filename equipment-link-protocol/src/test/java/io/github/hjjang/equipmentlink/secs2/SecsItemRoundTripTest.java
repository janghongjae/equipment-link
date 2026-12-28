package io.github.hjjang.equipmentlink.secs2;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 만든 항목을 바이트로 내보내고 다시 읽었을 때 같은 항목이 되는지 확인한다.
 *
 * <p>연동에서 가장 비싼 실패는 보낸 값과 받은 값이 미묘하게 다른 경우다.
 * 자료형별로 왕복이 성립하는지가 이 계층의 유일한 계약이다.
 *
 * @author hjjang
 */
class SecsItemRoundTripTest {

    @Test
    @DisplayName("A 항목은 문자열을 그대로 왕복한다")
    void asciiRoundTrip(){
        SecsItem original = SecsItem.ascii("LOT-0001");

        SecsItem restored = SecsItem.decode(original.encode());

        assertThat(restored).isEqualTo(original);
        assertThat(restored.asAscii()).isEqualTo("LOT-0001");
    }

    @Test
    @DisplayName("A 항목은 7비트를 넘는 바이트도 잃지 않는다")
    void asciiKeepsHighBytes(){
        String text = "ID-Àÿ";

        SecsItem restored = SecsItem.decode(SecsItem.ascii(text).encode());

        assertThat(restored.asAscii()).isEqualTo(text);
    }

    @Test
    @DisplayName("한 바이트로 담을 수 없는 문자는 A 항목으로 만들 수 없다")
    void asciiRejectsWideCharacter(){
        assertThatThrownBy(() -> SecsItem.ascii("웨이퍼"))
                .isInstanceOf(SecsFormatException.class)
                .hasMessageContaining("한 바이트로 담을 수 없는");
    }

    @Test
    @DisplayName("B 항목은 바이트열을 그대로 왕복한다")
    void binaryRoundTrip(){
        SecsItem original = SecsItem.binary((byte) 0x00, (byte) 0x7F, (byte) 0x80, (byte) 0xFF);

        SecsItem restored = SecsItem.decode(original.encode());

        assertThat(restored).isEqualTo(original);
        assertThat(restored.asBytes()).containsExactly(0x00, 0x7F, 0x80, 0xFF);
    }

    @Test
    @DisplayName("BOOLEAN 항목은 참거짓 배열을 왕복한다")
    void booleanRoundTrip(){
        SecsItem original = SecsItem.bool(true, false, true);

        SecsItem restored = SecsItem.decode(original.encode());

        assertThat(restored.asBooleans()).containsExactly(true, false, true);
    }

    @Test
    @DisplayName("부호 있는 정수는 최소·최대 경계에서도 부호가 보존된다")
    void signedIntegerRoundTrip(){
        assertThat(SecsItem.decode(SecsItem.i1(-128, 127).encode()).asLongs()).containsExactly(-128, 127);
        assertThat(SecsItem.decode(SecsItem.i2(-32768, 32767).encode()).asLongs()).containsExactly(-32768, 32767);
        assertThat(SecsItem.decode(SecsItem.i4(-2147483648L, 2147483647L).encode()).asLongs())
                .containsExactly(-2147483648L, 2147483647L);
        assertThat(SecsItem.decode(SecsItem.i8(Long.MIN_VALUE, Long.MAX_VALUE).encode()).asLongs())
                .containsExactly(Long.MIN_VALUE, Long.MAX_VALUE);
    }

    @Test
    @DisplayName("부호 없는 정수는 최대값에서도 음수로 뒤집히지 않는다")
    void unsignedIntegerRoundTrip(){
        assertThat(SecsItem.decode(SecsItem.u1(255).encode()).asLong(0)).isEqualTo(255);
        assertThat(SecsItem.decode(SecsItem.u2(65535).encode()).asLong(0)).isEqualTo(65535);
        assertThat(SecsItem.decode(SecsItem.u4(4294967295L).encode()).asLong(0)).isEqualTo(4294967295L);
    }

    @Test
    @DisplayName("U8은 64비트 비트열을 그대로 왕복한다")
    void unsignedLongKeepsBitPattern(){
        SecsItem restored = SecsItem.decode(SecsItem.u8(-1L).encode());

        assertThat(restored.format()).isEqualTo(SecsFormat.U8);
        assertThat(restored.asLong(0)).isEqualTo(-1L);
    }

    @Test
    @DisplayName("자료형 범위를 넘는 값은 만들 때 걸러진다")
    void rejectsOutOfRangeValue(){
        assertThatThrownBy(() -> SecsItem.u1(256))
                .isInstanceOf(SecsFormatException.class)
                .hasMessageContaining("범위를 벗어난");
        assertThatThrownBy(() -> SecsItem.i1(128))
                .isInstanceOf(SecsFormatException.class)
                .hasMessageContaining("범위를 벗어난");
    }

    @Test
    @DisplayName("실수형은 F4와 F8 모두 값을 왕복한다")
    void floatRoundTrip(){
        assertThat(SecsItem.decode(SecsItem.f4(1.5, -2.25).encode()).asDoubles()).containsExactly(1.5, -2.25);
        assertThat(SecsItem.decode(SecsItem.f8(3.141592653589793).encode()).asDouble(0))
                .isEqualTo(3.141592653589793);
    }

    @Test
    @DisplayName("리스트 안의 리스트도 구조 그대로 왕복한다")
    void nestedListRoundTrip(){
        SecsItem original = SecsItem.list(
                SecsItem.ascii("LOT-0001"),
                SecsItem.u4(3),
                SecsItem.list(
                        SecsItem.ascii("PPID-A"),
                        SecsItem.u2(120)));

        SecsItem restored = SecsItem.decode(original.encode());

        assertThat(restored).isEqualTo(original);
        assertThat(restored.size()).isEqualTo(3);
        assertThat(restored.item(2).item(0).asAscii()).isEqualTo("PPID-A");
    }

    @Test
    @DisplayName("빈 리스트와 빈 문자열도 항목으로 성립한다")
    void emptyItemsRoundTrip(){
        assertThat(SecsItem.decode(SecsItem.list().encode()).size()).isZero();
        assertThat(SecsItem.decode(SecsItem.ascii("").encode()).asAscii()).isEmpty();
    }

    @Test
    @DisplayName("깊게 중첩된 리스트도 끝까지 읽는다")
    void deeplyNestedRoundTrip(){
        SecsItem original = SecsItem.ascii("CORE");
        for (int depth = 0; depth < 10; depth++) {
            original = SecsItem.list(original);
        }

        SecsItem restored = SecsItem.decode(original.encode());

        SecsItem cursor = restored;
        for (int depth = 0; depth < 10; depth++) {
            cursor = cursor.item(0);
        }
        assertThat(cursor.asAscii()).isEqualTo("CORE");
    }

    @Test
    @DisplayName("SML 표기로 구조를 눈으로 확인할 수 있다")
    void printsSml(){
        SecsItem item = SecsItem.list(SecsItem.ascii("LOT-0001"), SecsItem.u4(3));

        assertThat(item.toString()).isEqualTo("""
                <L [2]
                  <A "LOT-0001">
                  <U4 3>
                >""");
    }
}
