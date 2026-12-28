package io.github.hjjang.equipmentlink.gem;

/**
 * 장비가 알려 온 이상. 걸릴 때와 풀릴 때 각각 한 번씩 올라온다.
 *
 * <p>같은 번호로 걸림과 풀림이 오가므로, {@code raised} 를 보지 않고 번호만 세면
 * 이미 해소된 이상을 계속 안고 있게 된다.
 *
 * @param text 장비가 붙여 보낸 설명. 사람이 읽을 것이라 번호와 달리 뜻이 고정돼 있지 않다.
 * @author hjjang
 */
public record GemAlarm(long alarmId, String text, boolean raised) {
}
