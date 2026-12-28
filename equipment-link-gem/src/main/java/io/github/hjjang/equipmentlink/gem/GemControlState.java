package io.github.hjjang.equipmentlink.gem;

/**
 * 장비를 누가 몰고 있는지를 나타내는 상태. SEMI E30의 제어 상태 모델이다.
 *
 * <pre>
 * OFFLINE                        ONLINE
 *   ├ EQUIPMENT_OFFLINE            ├ ONLINE_LOCAL   장비 조작 패널이 우선
 *   ├ ATTEMPT_ONLINE               └ ONLINE_REMOTE  호스트 명령을 받는다
 *   └ HOST_OFFLINE
 * </pre>
 *
 * <p>호스트가 S1F17로 요청할 수 있는 것은 ONLINE 까지다.
 * LOCAL 과 REMOTE 중 무엇이 될지는 장비 쪽에서 정한다.
 * 그래서 호스트는 "온라인으로 올려 달라"고 할 수 있어도 "원격으로 바꿔 달라"고는 할 수 없다.
 *
 * @author hjjang
 */
public enum GemControlState {

    EQUIPMENT_OFFLINE,
    ATTEMPT_ONLINE,
    HOST_OFFLINE,
    ONLINE_LOCAL,
    ONLINE_REMOTE;

    public boolean isOnline(){
        return this == ONLINE_LOCAL || this == ONLINE_REMOTE;
    }

    /** 호스트가 보낸 원격 명령을 수행할 수 있는 상태인지. 온라인이어도 LOCAL 이면 받지 않는다. */
    public boolean acceptsRemoteCommand(){
        return this == ONLINE_REMOTE;
    }
}
