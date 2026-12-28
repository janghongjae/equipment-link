package io.github.hjjang.equipmentlink.simulator;

import java.util.concurrent.atomic.AtomicReference;

/**
 * Lot 하나를 받아 공정을 수행하는 자리. 장비 안에 여러 개가 나란히 돌아간다.
 *
 * <p>상태 전이는 모두 비교 후 교환으로 이뤄진다. 공정이 끝나는 길은 둘이고
 * (시간이 다 차서 끝나는 것과 호스트가 중단시키는 것) 그 둘이 겹칠 수 있다.
 * 먼저 전이에 성공한 쪽만 이어서 보고하므로, 한 번 실행에 끝났다는 보고는 한 번만 나간다.
 *
 * @author hjjang
 */
public final class ProcessChamber {

    private final String name;
    private final AtomicReference<ProcessingState> state = new AtomicReference<>(ProcessingState.IDLE);

    private volatile ProcessRecipe recipe;
    private volatile String lotId;

    ProcessChamber(String name){
        this.name = name;
    }

    public String name(){
        return name;
    }

    public ProcessingState state(){
        return state.get();
    }

    public ProcessRecipe recipe(){
        return recipe;
    }

    /** 지금 태우고 있는 Lot. 실행 중이 아니면 null 이다. */
    public String lotId(){
        return lotId;
    }

    /** 레시피를 건다. 실행 중에는 바꿀 수 없다. */
    boolean load(ProcessRecipe selected){
        if (state.get() == ProcessingState.EXECUTING) {
            return false;
        }
        state.set(ProcessingState.SETUP);
        recipe = selected;
        state.set(ProcessingState.READY);
        return true;
    }

    /** Lot 을 태운다. 레시피가 걸린 챔버에서만 받는다. */
    boolean run(String lot){
        if (!state.compareAndSet(ProcessingState.READY, ProcessingState.EXECUTING)) {
            return false;
        }
        lotId = lot;
        return true;
    }

    /**
     * 실행을 끝낸다. 정상 완료와 중단이 모두 이 전이를 쓴다.
     *
     * <p>어느 쪽이었는지는 뒤따르는 이벤트 번호가 알린다. 상태로 구분하지 않는 이유는,
     * 끝났다는 사실과 왜 끝났는지는 별개이기 때문이다.
     */
    boolean endRun(){
        return state.compareAndSet(ProcessingState.EXECUTING, ProcessingState.COMPLETE);
    }

    /** 보고를 마치고 다음 Lot 을 받을 수 있는 자리로 돌아간다. 레시피는 걸린 채로 남는다. */
    void release(){
        lotId = null;
        state.set(recipe == null ? ProcessingState.IDLE : ProcessingState.READY);
    }
}
