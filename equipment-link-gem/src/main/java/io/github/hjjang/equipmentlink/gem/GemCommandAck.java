package io.github.hjjang.equipmentlink.gem;

/**
 * 원격 명령을 받은 장비의 답. S2F42의 HCACK 값과 1:1로 대응한다.
 *
 * <p>거절 사유를 한 비트로 뭉개지 않고 나눠 두는 이유는, 호스트가 다음 수를 달리 둬야 하기 때문이다.
 * 없는 명령이면 다시 보내 봐야 소용없고, 지금은 못 한다면 조건이 갖춰진 뒤 다시 걸면 된다.
 *
 * @author hjjang
 */
public enum GemCommandAck {

    ACCEPTED(0),
    UNKNOWN_COMMAND(1),
    CANNOT_PERFORM_NOW(2),
    INVALID_PARAMETER(3),
    /** 받아들였고, 끝나면 이벤트로 따로 알린다. */
    ACCEPTED_WILL_SIGNAL(4),
    ALREADY_IN_CONDITION(5),
    NO_SUCH_OBJECT(6);

    private final int code;

    GemCommandAck(int code){
        this.code = code;
    }

    public int code(){
        return code;
    }

    public boolean isAccepted(){
        return this == ACCEPTED || this == ACCEPTED_WILL_SIGNAL;
    }

    public static GemCommandAck of(int code){
        for (GemCommandAck ack : values()) {
            if (ack.code == code) {
                return ack;
            }
        }
        throw new GemException("[GEM] 알 수 없는 HCACK 이다. code=%d".formatted(code));
    }
}
