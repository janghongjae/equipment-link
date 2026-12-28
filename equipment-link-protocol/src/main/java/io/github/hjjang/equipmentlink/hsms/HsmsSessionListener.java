package io.github.hjjang.equipmentlink.hsms;

import io.github.hjjang.equipmentlink.secs2.SecsItem;

/**
 * 세션에서 일어난 일을 상위 계층에 알린다.
 *
 * <p>프로토콜 계층은 연결을 유지하고 메시지를 짝지어 주는 데까지만 책임진다.
 * 메시지가 무슨 뜻인지는 이 콜백을 받는 쪽이 정한다.
 *
 * @author hjjang
 */
@FunctionalInterface
public interface HsmsSessionListener {

    /** 상태가 바뀔 때마다 불린다. 데이터 메시지는 SELECTED 구간에서만 오간다. */
    default void onStateChanged(HsmsState previous, HsmsState current){
    }

    /**
     * 상대가 보낸 요청 메시지를 건넨다.
     *
     * <p>돌려준 값은 응답의 본문이 된다. null 이면 머리만 있는 응답을 보낸다.
     * 요청에 W-bit 가 없으면 돌려준 값과 무관하게 아무것도 보내지 않는다.
     */
    SecsItem onDataMessage(HsmsMessage request);
}
