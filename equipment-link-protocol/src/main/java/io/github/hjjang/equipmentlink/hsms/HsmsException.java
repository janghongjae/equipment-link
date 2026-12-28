package io.github.hjjang.equipmentlink.hsms;

/**
 * HSMS 연결이나 메시지 처리가 더 진행될 수 없을 때 던진다.
 *
 * @author hjjang
 */
public class HsmsException extends RuntimeException {

    public HsmsException(String message){
        super(message);
    }

    public HsmsException(String message, Throwable cause){
        super(message, cause);
    }
}
