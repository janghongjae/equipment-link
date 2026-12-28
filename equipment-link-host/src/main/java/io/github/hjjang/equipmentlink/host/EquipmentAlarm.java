package io.github.hjjang.equipmentlink.host;

/**
 * 장비에서 올라온 이상 하나.
 *
 * @author hjjang
 */
public record EquipmentAlarm(String equipmentId, long alarmId, String text, boolean raised) {
}
