package io.github.hjjang.equipmentlink.gem;

/**
 * 호스트와 장비가 서로를 인정했는지를 나타내는 상태. SEMI E30의 통신 상태 모델이다.
 *
 * <p>연결이 서 있는 것과 통신이 성립한 것은 다르다.
 * TCP가 붙고 HSMS가 SELECTED 가 되어도, S1F13/F14 로 서로를 확인하기 전에는
 * 상대가 어떤 장비인지조차 모르는 상태다.
 *
 * @author hjjang
 */
public enum GemCommunicationState {

    /** 통신을 받지 않도록 꺼 둔 상태. 요청이 와도 거절한다. */
    DISABLED,
    /** 받을 준비는 됐으나 아직 서로를 확인하지 않은 상태. */
    NOT_COMMUNICATING,
    /** S1F13/F14 가 성립해 메시지를 주고받을 수 있는 상태. */
    COMMUNICATING
}
