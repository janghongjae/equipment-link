package io.github.hjjang.equipmentlink.secs2;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 항목을 바이트로 바꾸고 되읽는 데 드는 값을 잰다.
 *
 * <p>이 계층은 메시지마다 반드시 한 번씩 지나는 자리다. 여기서 느리면 위에서 무엇을 해도 소용없다.
 * 통신도 저장소도 끼지 않은 순수한 수치라, 기계가 달라져도 견줄 수 있다.
 *
 * @author hjjang
 */
@Tag("load")
class SecsCodecThroughputTest {

    @Test
    @DisplayName("전형적인 이벤트 보고 본문의 왕복 처리량")
    void measuresEventReportRoundTrip(){
        SecsItem body = SecsItem.list(
                SecsItem.u4(1),
                SecsItem.u4(5003),
                SecsItem.list(SecsItem.list(SecsItem.u4(1), SecsItem.list(
                        SecsItem.ascii("CH1"),
                        SecsItem.ascii("LOT-0001"),
                        SecsItem.ascii("RECIPE-A"),
                        SecsItem.ascii("COMPLETE")))));

        long perSecond = roundTripsPerSecond(body, 50_000, 500_000);

        System.out.printf("[재기] SECS-II 이벤트 보고 왕복 : 초당 %,d 건%n", perSecond);
        assertThat(perSecond).isGreaterThan(50_000);
    }

    @Test
    @DisplayName("길이 필드가 3바이트로 늘어나는 큰 본문의 왕복 처리량")
    void measuresLargeBodyRoundTrip(){
        SecsItem body = SecsItem.binary(new byte[70_000]);

        long perSecond = roundTripsPerSecond(body, 200, 2_000);

        System.out.printf("[재기] SECS-II 70KB 본문 왕복   : 초당 %,d 건%n", perSecond);
        assertThat(perSecond).isGreaterThan(100);
    }

    private long roundTripsPerSecond(SecsItem body, int warmUp, int rounds){
        for (int i = 0; i < warmUp; i++) {
            SecsItem.decode(body.encode());
        }
        long startedAt = System.nanoTime();
        for (int i = 0; i < rounds; i++) {
            SecsItem.decode(body.encode());
        }
        long elapsed = System.nanoTime() - startedAt;
        return rounds * 1_000_000_000L / Math.max(elapsed, 1);
    }
}
