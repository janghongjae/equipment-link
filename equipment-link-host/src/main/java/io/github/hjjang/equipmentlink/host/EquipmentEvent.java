package io.github.hjjang.equipmentlink.host;

/**
 * 장비에서 올라온 일 하나를 호스트가 쓰기 좋게 추린 것.
 *
 * @param raw 받은 그대로의 표기. 해석이 틀렸을 때 되짚을 수 있도록 함께 남긴다.
 * @author hjjang
 */
public record EquipmentEvent(String equipmentId,
                             EquipmentEventKind kind,
                             long eventId,
                             String chamberId,
                             String lotId,
                             String recipeId,
                             String processingState,
                             String raw) {
}
