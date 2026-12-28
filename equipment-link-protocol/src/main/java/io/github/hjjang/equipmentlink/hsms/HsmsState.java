package io.github.hjjang.equipmentlink.hsms;

/**
 * HSMS-SS 연결이 가질 수 있는 상태. SEMI E37의 상태 모델을 그대로 옮긴다.
 *
 * <pre>
 * NOT CONNECTED ──TCP──▶ NOT SELECTED ──Select──▶ SELECTED
 *                             │ T7 만료               │ Separate / 단절
 *                             ▼                       ▼
 *                        NOT CONNECTED ◀─────────────┘
 * </pre>
 *
 * <p>데이터 메시지는 SELECTED 에서만 오갈 수 있다.
 * 그 전 구간은 연결을 맺고 서로를 확인하는 과정이다.
 *
 * @author hjjang
 */
public enum HsmsState {

    NOT_CONNECTED,
    NOT_SELECTED,
    SELECTED
}
