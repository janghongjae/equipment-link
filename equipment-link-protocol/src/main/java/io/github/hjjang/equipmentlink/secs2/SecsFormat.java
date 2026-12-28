package io.github.hjjang.equipmentlink.secs2;

/**
 * SECS-II 항목의 자료형. SEMI E5가 정의하는 포맷 코드와 1:1로 대응한다.
 *
 * <p>표준 문서는 포맷 코드를 8진수로 적지만 여기서는 10진수로 둔다.
 * 항목의 머리 바이트는 {@code (포맷코드 << 2) | 길이바이트수} 로 조립된다.
 *
 * <p>{@code elementSize}는 값 하나가 차지하는 바이트 수다.
 * 리스트는 본문이 바이트가 아니라 하위 항목이므로 0으로 둔다.
 *
 * @author hjjang
 */
public enum SecsFormat {

    /** 하위 항목을 담는 컨테이너. 길이 필드가 바이트 수가 아니라 원소 개수를 뜻한다. */
    LIST(0, 0, "L"),
    BINARY(8, 1, "B"),
    BOOLEAN(9, 1, "BOOLEAN"),
    ASCII(16, 1, "A"),
    JIS8(17, 1, "J"),
    /** 표준에 있으나 쓰는 장비가 드물다. 해석하지 않고 바이트 그대로 보존한다. */
    CHAR2(18, 2, "C2"),
    I8(24, 8, "I8"),
    I1(25, 1, "I1"),
    I2(26, 2, "I2"),
    I4(28, 4, "I4"),
    F8(32, 8, "F8"),
    F4(36, 4, "F4"),
    U8(40, 8, "U8"),
    U1(41, 1, "U1"),
    U2(42, 2, "U2"),
    U4(44, 4, "U4");

    private final int code;
    private final int elementSize;
    private final String sml;

    SecsFormat(int code, int elementSize, String sml){
        this.code = code;
        this.elementSize = elementSize;
        this.sml = sml;
    }

    public int code(){
        return code;
    }

    public int elementSize(){
        return elementSize;
    }

    /** SML 표기에서 쓰는 약칭. 로그와 디버깅 출력에 그대로 나간다. */
    public String sml(){
        return sml;
    }

    /** 부호를 가진 정수형인지. 값을 읽을 때 최상위 비트를 부호로 확장할지 가른다. */
    public boolean isSignedInteger(){
        return this == I1 || this == I2 || this == I4 || this == I8;
    }

    public boolean isUnsignedInteger(){
        return this == U1 || this == U2 || this == U4 || this == U8;
    }

    public boolean isFloat(){
        return this == F4 || this == F8;
    }

    /**
     * 머리 바이트에서 뽑은 포맷 코드를 자료형으로 바꾼다.
     *
     * @throws SecsFormatException 표준에 없는 코드인 경우
     */
    public static SecsFormat of(int code){
        for (SecsFormat format : values()) {
            if (format.code == code) {
                return format;
            }
        }
        throw new SecsFormatException("[SECS-II] 알 수 없는 포맷 코드다. code=%d(8진수 %o)".formatted(code, code));
    }
}
