package io.github.hjjang.equipmentlink.host;

/**
 * Lot 을 진행시킬 수 없을 때 던진다.
 *
 * @author hjjang
 */
public class TrackingException extends RuntimeException {

    public TrackingException(String message){
        super(message);
    }
}
