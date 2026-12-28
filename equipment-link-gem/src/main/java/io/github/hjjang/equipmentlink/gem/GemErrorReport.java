package io.github.hjjang.equipmentlink.gem;

/**
 * 장비가 해석하지 못한 메시지를 알려 오는 S9 계열 보고.
 *
 * <p>문제가 된 메시지의 머리 10바이트를 그대로 담아 보낸다.
 * 호스트는 그 안의 SystemBytes 로 자기가 보낸 어느 요청이 걸렸는지 되짚을 수 있다.
 *
 * @param function      9번 스트림의 함수 번호. 3이면 모르는 스트림, 5면 모르는 함수다.
 * @param messageHeader 문제가 된 메시지의 머리 10바이트
 * @author hjjang
 */
public record GemErrorReport(int function, byte[] messageHeader) {
}
