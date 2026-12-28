package io.github.hjjang.equipmentlink.hsms;

/**
 * 메시지의 성격을 가르는 SType. 머리 6번째 바이트에 실린다.
 *
 * <p>0은 SECS-II 본문을 싣고 가는 데이터 메시지이고, 나머지는 연결 자체를 다루는 제어 메시지다.
 * 제어 메시지는 본문을 갖지 않으며 머리 10바이트만으로 뜻이 완결된다.
 *
 * @author hjjang
 */
public enum HsmsMessageType {

    DATA(0),
    SELECT_REQUEST(1),
    SELECT_RESPONSE(2),
    DESELECT_REQUEST(3),
    DESELECT_RESPONSE(4),
    LINKTEST_REQUEST(5),
    LINKTEST_RESPONSE(6),
    /** 해석할 수 없는 메시지를 받았음을 알린다. 상대의 트랜잭션을 풀어 주기 위한 것이다. */
    REJECT_REQUEST(7),
    /** 연결을 즉시 끊겠다는 통보. 응답이 없다. */
    SEPARATE_REQUEST(9);

    private final int code;

    HsmsMessageType(int code){
        this.code = code;
    }

    public int code(){
        return code;
    }

    public boolean isControl(){
        return this != DATA;
    }

    /** 응답을 기다려야 하는 제어 메시지인지. Separate 는 통보라 응답이 없다. */
    public boolean expectsControlResponse(){
        return this == SELECT_REQUEST || this == DESELECT_REQUEST || this == LINKTEST_REQUEST;
    }

    public static HsmsMessageType of(int code){
        for (HsmsMessageType type : values()) {
            if (type.code == code) {
                return type;
            }
        }
        throw new HsmsException("[HSMS] 알 수 없는 SType 이다. sType=%d".formatted(code));
    }
}
