package io.github.hjjang.equipmentlink.simulator;

/**
 * 챔버 하나가 지나는 공정 상태.
 *
 * <p>SEMI E30은 장비가 공정 상태 모델을 갖추라고만 하고, 어떤 상태를 둘지는 장비에 맡긴다.
 * 장비마다 하는 일이 달라 표준이 정할 수 없는 부분이다. 이 가상 장비는 다음 흐름을 쓴다.
 *
 * <pre>
 * IDLE ──레시피──▶ SETUP ──▶ READY ──Lot──▶ EXECUTING ──▶ COMPLETE
 *                             ▲                               │
 *                             └───────────────────────────────┘
 *                                  레시피가 걸린 채 다음 Lot 을 기다린다
 * </pre>
 *
 * <p>COMPLETE 는 잠시 머무는 자리다. 이 상태에서 보고를 내보내야
 * 호스트가 "방금 끝난 Lot"의 맥락을 함께 받을 수 있다.
 *
 * @author hjjang
 */
public enum ProcessingState {

    IDLE,
    SETUP,
    READY,
    EXECUTING,
    COMPLETE
}
