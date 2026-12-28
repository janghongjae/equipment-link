package io.github.hjjang.equipmentlink.host.model;

/**
 * Lot 이 지금 어떤 처지인지.
 *
 * <p>진행 중인 스텝이 어디인지는 {@code current_step} 이 들고 있고, 이 값은 그 스텝에서
 * 무엇을 기다리는 중인지를 가린다. 둘을 합쳐야 "3번 스텝에서 장비를 기다리는 중"이 된다.
 *
 * @author hjjang
 */
public enum LotStatus {

    /** 다음 장비를 기다린다. */
    WAITING,
    /** 장비에 태워져 돌고 있다. */
    RUNNING,
    /** 흐름이 멈춰 사람의 판단을 기다린다. */
    HOLD,
    /** 마지막 스텝까지 지났다. */
    DONE,
    /** 더 진행하지 않기로 했다. 되돌릴 수 없다. */
    SCRAPPED
}
