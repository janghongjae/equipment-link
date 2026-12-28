package io.github.hjjang.equipmentlink.simulator;

/**
 * 이벤트에 실어 보낼 값을 그 순간 찍어 둔 것.
 *
 * <p>챔버를 직접 가리키지 않고 베껴 두는 이유는, 보고를 내보내는 동안 챔버가 이미
 * 다음 Lot 을 받을 수 있어야 하기 때문이다. 호스트가 "끝났다"를 본 시점에 그 챔버가
 * 아직 정리 중이라면, 곧바로 다음 Lot 을 걸었을 때 거절당한다.
 *
 * <p>보고는 지나간 사실을 알리는 것이고, 장비는 그 사이에도 계속 돌아간다.
 *
 * @author hjjang
 */
record ProcessSnapshot(String chamberName, String lotId, String recipeId, ProcessingState state) {

    static ProcessSnapshot of(ProcessChamber chamber){
        return new ProcessSnapshot(chamber.name(),
                chamber.lotId() == null ? "" : chamber.lotId(),
                chamber.recipe() == null ? "" : chamber.recipe().id(),
                chamber.state());
    }

    static ProcessSnapshot empty(){
        return new ProcessSnapshot("", "", "", ProcessingState.IDLE);
    }
}
