package io.github.hjjang.equipmentlink.simulator;

import java.time.Duration;

/**
 * 장비에 적재된 레시피. 호스트는 이름(PPID)으로만 고르고 내용은 알지 못한다.
 *
 * <p>실제 레시피는 온도·압력·시간 같은 수백 개의 값으로 이루어지지만,
 * 호스트가 다루는 것은 "어느 레시피를 걸 것인가"뿐이다.
 * 그래서 여기서도 이름과 걸리는 시간만 둔다.
 *
 * @author hjjang
 */
public record ProcessRecipe(String id, Duration duration) {
}
