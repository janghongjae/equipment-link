package io.github.hjjang.equipmentlink.gem;

import java.util.Map;

/**
 * 호스트가 보낸 원격 명령을 장비가 실제로 수행하는 자리.
 *
 * <p>제어 상태가 맞는지는 GEM 계층이 먼저 가린다.
 * 여기까지 온 명령은 받아도 되는 상태에서 온 것이고, 수행할 수 있는지만 판단하면 된다.
 *
 * @author hjjang
 */
@FunctionalInterface
public interface GemCommandHandler {

    GemCommandAck onCommand(String command, Map<String, String> parameters);
}
