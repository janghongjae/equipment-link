package io.github.hjjang.equipmentlink.gem;

/**
 * GEM 수준의 약속이 지켜지지 않았을 때 던진다.
 *
 * <p>연결은 멀쩡한데 상대가 요청을 받아들이지 않은 경우가 여기에 해당한다.
 * 연결 자체의 실패와 구분해야 재시도할지 끊을지를 가릴 수 있다.
 *
 * @author hjjang
 */
public class GemException extends RuntimeException {

    public GemException(String message){
        super(message);
    }
}
