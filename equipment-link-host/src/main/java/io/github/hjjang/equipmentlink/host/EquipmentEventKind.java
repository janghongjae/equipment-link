package io.github.hjjang.equipmentlink.host;

/**
 * 장비가 알려 온 일을 호스트의 말로 옮긴 것.
 *
 * <p>번호는 장비마다 다르므로 번호 그대로 흐름에 흘려보내지 않는다.
 * 장비와 맞닿은 자리에서 뜻으로 바꿔 두면, 그 뒤의 처리는 어느 벤더의 장비인지 몰라도 된다.
 *
 * @author hjjang
 */
public enum EquipmentEventKind {

    RECIPE_SELECTED,
    PROCESSING_STARTED,
    PROCESSING_COMPLETED,
    PROCESSING_STOPPED,
    /** 호스트가 뜻을 정해 두지 않은 이벤트. 이력에는 남기고 흐름은 건드리지 않는다. */
    OTHER
}
