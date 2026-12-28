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

    /**
     * 장비에 (다시) 붙어 쌓여 있던 것까지 받아 낸 뒤에 불린다.
     *
     * @param runningLots 장비가 지금 실제로 들고 있는 Lot. 호스트 기록과 맞춰 보는 근거다.
     */
    void onReconnected(String equipmentId, java.util.Set<String> runningLots);
}
