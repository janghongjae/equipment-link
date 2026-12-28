package io.github.hjjang.equipmentlink.secs2;

/**
 * SECS-II 항목을 읽거나 만들 수 없을 때 던진다.
 *
 * <p>장비마다 표준 해석이 조금씩 다르므로 메시지에 문제가 된 바이트 값을 함께 남긴다.
 * 연동 장애는 결국 바이트 단위로 좁혀야 끝난다.
 *
 * @author hjjang
 */
public class SecsFormatException extends RuntimeException {

    public SecsFormatException(String message){
        super(message);
    }
}
