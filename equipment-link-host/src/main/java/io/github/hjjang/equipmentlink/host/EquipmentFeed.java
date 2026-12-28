package io.github.hjjang.equipmentlink.host;

/**
 * 장비에서 올라오는 것을 받는 자리.
 *
 * <p>이벤트와 이상을 한 자리로 모은다. 둘 다 "장비에서 일어난 일"이고 받는 쪽도 같아서,
 * 따로 두면 장비를 붙일 때마다 연결할 곳이 늘어난다.
 *
 * @author hjjang
 */
public interface EquipmentFeed {

    void onEvent(EquipmentEvent event);

    void onAlarm(EquipmentAlarm alarm);
}
