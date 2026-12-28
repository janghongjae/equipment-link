package io.github.hjjang.equipmentlink.host;

/**
 * 어떤 장비 모델이 어떤 번호로 무엇을 뜻하는지. 벤더가 내주는 문서를 그대로 옮긴 표다.
 *
 * <p>호스트는 장비에 "무엇을 보고해 달라"고 번호로만 말한다. 이 표가 실제 장비와 어긋나면
 * 리포트 정의부터 거절당하거나, 받아 놓고도 엉뚱하게 읽는다.
 * 그래서 같은 모델이라도 소프트웨어 판번호가 다르면 표를 다시 확인해야 한다.
 *
 * @author hjjang
 */
public record EquipmentProfile(long chamberVariable,
                               long lotVariable,
                               long recipeVariable,
                               long processingStateVariable,
                               long runningChamberVariable,
                               long runningLotsVariable,
                               long spooledCountVariable,
                               long recipeSelectedEvent,
                               long processingStartedEvent,
                               long processingCompletedEvent,
                               long processingStoppedEvent) {

    /** ETCH-200 문서에 적힌 번호. */
    public static EquipmentProfile etch200(){
        return new EquipmentProfile(101, 102, 103, 104, 201, 202, 203, 5001, 5002, 5003, 5004);
    }
}
