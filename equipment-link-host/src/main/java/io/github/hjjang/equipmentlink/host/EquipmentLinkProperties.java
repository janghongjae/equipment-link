package io.github.hjjang.equipmentlink.host;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

/**
 * 어떤 장비가 어디에 있고 어떤 챔버를 가졌는지.
 *
 * <p>장비 구성은 현장마다 다르고 호스트를 다시 빌드하지 않고 바뀐다.
 * 그래서 코드가 아니라 설정에 둔다.
 *
 * @param autoConnect 기동할 때 장비에 스스로 붙을지. 시험에서는 꺼 둔다.
 * @param autoDispatch 기다리는 Lot 을 스스로 태울지.
 * @author hjjang
 */
@ConfigurationProperties(prefix = "equipment-link")
public record EquipmentLinkProperties(boolean autoConnect,
                                      boolean autoDispatch,
                                      List<Equipment> equipments) {

    public EquipmentLinkProperties {
        equipments = equipments == null ? List.of() : equipments;
    }

    public record Equipment(String id, String host, int port, List<String> chambers) {
    }
}
