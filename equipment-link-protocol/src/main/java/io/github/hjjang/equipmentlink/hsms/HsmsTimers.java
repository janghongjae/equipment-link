package io.github.hjjang.equipmentlink.hsms;

import java.time.Duration;

/**
 * SEMI E37이 정의하는 기한들. 이름이 아니라 각자 막는 실패로 구분한다.
 *
 * <table border="1">
 *   <caption>기한별 역할</caption>
 *   <tr><th>표준 표기</th><th>이 레코드</th><th>무엇을 막는가</th></tr>
 *   <tr><td>T3</td><td>replyDeadline</td><td>응답 없는 요청이 영원히 걸려 있는 것</td></tr>
 *   <tr><td>T5</td><td>reconnectDelay</td><td>끊긴 직후 곧바로 다시 붙는 재접속 폭주</td></tr>
 *   <tr><td>T6</td><td>controlDeadline</td><td>Select·Linktest 같은 제어 메시지의 무응답</td></tr>
 *   <tr><td>T7</td><td>selectDeadline</td><td>연결만 맺어 놓고 Select 하지 않는 상대</td></tr>
 *   <tr><td>T8</td><td>frameDeadline</td><td>메시지 중간에 끊겨 반쪽만 들어온 수신</td></tr>
 * </table>
 *
 * <p>linktestInterval 은 표준이 값을 정해 두지 않은 설정값이다.
 * 유휴 구간에서 연결이 살아 있는지 확인하는 주기다.
 *
 * @author hjjang
 */
public record HsmsTimers(Duration replyDeadline,
                         Duration reconnectDelay,
                         Duration controlDeadline,
                         Duration selectDeadline,
                         Duration frameDeadline,
                         Duration linktestInterval) {

    /** 표준이 권고하는 기본값. */
    public static HsmsTimers defaults(){
        return new HsmsTimers(Duration.ofSeconds(45),
                Duration.ofSeconds(10),
                Duration.ofSeconds(5),
                Duration.ofSeconds(10),
                Duration.ofSeconds(5),
                Duration.ofSeconds(30));
    }
}
