package io.github.hjjang.equipmentlink.host.model;

/**
 * 한 스텝이 어떻게 닫혔는지.
 *
 * <p>끝났다는 사실과 왜 끝났는지는 다르다. 이력에 남겨 두면 나중에 수율을 따질 때
 * 정상적으로 지나간 스텝과 중간에 멈춘 스텝을 가려낼 수 있다.
 *
 * @author hjjang
 */
public enum StepResult {

    COMPLETED,
    STOPPED,
    /** 끝나지 못한 채 사람이 꺼냈다. */
    ABORTED
}
