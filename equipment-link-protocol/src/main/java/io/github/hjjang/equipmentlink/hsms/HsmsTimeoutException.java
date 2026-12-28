package io.github.hjjang.equipmentlink.hsms;

/**
 * 기한 안에 응답이 오지 않아 트랜잭션을 접을 때 던진다.
 *
 * <p>상위 계층이 재시도와 연결 해제를 가려서 판단할 수 있도록 다른 실패와 구분한다.
 *
 * @author hjjang
 */
public class HsmsTimeoutException extends HsmsException {

    public HsmsTimeoutException(String message){
        super(message);
    }
}
