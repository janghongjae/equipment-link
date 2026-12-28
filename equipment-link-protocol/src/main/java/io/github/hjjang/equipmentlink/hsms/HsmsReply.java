package io.github.hjjang.equipmentlink.hsms;

import io.github.hjjang.equipmentlink.secs2.SecsItem;

/**
 * 받은 요청에 어떻게 답할지를 나타낸다.
 *
 * <p>SECS-II 에서 요청 하나에 대한 처리는 네 갈래로 갈린다.
 * 본문을 실어 답하거나, 머리만으로 답하거나, 아예 답하지 않거나,
 * Function 0 으로 트랜잭션을 중단한다.
 *
 * <p>중단은 "해석했지만 답할 수 없다"는 뜻이다. 모르는 메시지를 받았을 때
 * S9 계열로 사유를 따로 알리면서 이 트랜잭션은 닫아 주는 데 쓴다.
 * 아무것도 보내지 않으면 상대는 기한(T3)이 다 찰 때까지 붙잡혀 있게 된다.
 *
 * @author hjjang
 */
public final class HsmsReply {

    private final SecsItem body;
    private final boolean answered;
    private final boolean aborted;

    private HsmsReply(SecsItem body, boolean answered, boolean aborted){
        this.body = body;
        this.answered = answered;
        this.aborted = aborted;
    }

    /** 본문을 실어 답한다. */
    public static HsmsReply of(SecsItem body){
        return new HsmsReply(body, true, false);
    }

    /** 본문 없이 머리만으로 답한다. */
    public static HsmsReply headerOnly(){
        return new HsmsReply(null, true, false);
    }

    /** 답하지 않는다. 상대는 기한이 다 차야 이 트랜잭션을 접는다. */
    public static HsmsReply none(){
        return new HsmsReply(null, false, false);
    }

    /** Function 0 으로 트랜잭션을 닫는다. 상대를 기한까지 기다리게 두지 않는다. */
    public static HsmsReply abort(){
        return new HsmsReply(null, true, true);
    }

    SecsItem body(){
        return body;
    }

    boolean answered(){
        return answered;
    }

    boolean aborted(){
        return aborted;
    }
}
