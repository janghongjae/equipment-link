package io.github.hjjang.equipmentlink.host.model;

import java.time.Instant;

/**
 * Lot 이 어느 장비에서 언제부터 언제까지 돌았는지.
 *
 * <p>{@code trackedOut} 이 비어 있으면 아직 그 자리에서 돌고 있다는 뜻이다.
 * 상태값으로 따로 표시하지 않고 시각의 유무로 판단하므로, 둘이 어긋날 일이 없다.
 *
 * @author hjjang
 */
public record LotHistory(long historyId,
                         String lotId,
                         int stepNo,
                         String equipmentId,
                         String chamberId,
                         String recipeId,
                         Instant trackedIn,
                         Instant trackedOut,
                         String result) {
}
