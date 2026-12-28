package io.github.hjjang.equipmentlink.host;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Set;

/**
 * 비어 있는 챔버에 기다리는 Lot 을 채운다.
 *
 * <p>어느 챔버가 비었는지는 장비에 묻지 않고 이력에서 읽는다.
 * 닫히지 않은 이력이 있는 챔버가 곧 돌고 있는 챔버다. 진척의 원본은 호스트 기록이라는
 * 원칙이 여기에도 그대로 적용된다.
 *
 * @author hjjang
 */
@Component
@ConditionalOnProperty(name = "equipment-link.auto-dispatch", havingValue = "true")
public class DispatchScheduler {

    private static final System.Logger LOG = System.getLogger(DispatchScheduler.class.getName());

    @Autowired
    private EquipmentLinkProperties properties;

    @Autowired
    private TrackingService tracking;

    @Autowired
    private LotRepository lots;

    @Autowired
    private EquipmentRegistry equipments;

    @Scheduled(fixedDelayString = "${equipment-link.dispatch-interval-ms:2000}")
    public void fillIdleChambers(){
        for (EquipmentLinkProperties.Equipment equipment : properties.equipments()) {
            // 끊긴 장비에 태우면 기록을 열었다 되돌리는 일만 되풀이된다.
            if (!equipments.isReady(equipment.id())) {
                continue;
            }
            Set<String> busy = Set.copyOf(lots.busyChambersOn(equipment.id()));
            for (String chamber : equipment.chambers()) {
                if (busy.contains(chamber)) {
                    continue;
                }
                if (!fill(equipment.id(), chamber)) {
                    return;
                }
            }
        }
    }

    /** @return 더 태울 것이 남았는지. 기다리는 Lot 이 하나도 없으면 더 돌 필요가 없다. */
    private boolean fill(String equipmentId, String chamberId){
        try {
            return tracking.dispatchNext(equipmentId, chamberId) != null;
        } catch (RuntimeException e) {
            // 장비가 아직 안 붙었거나 챔버가 받을 상태가 아니다. 다음 차례에 다시 본다.
            LOG.log(System.Logger.Level.DEBUG,
                    "[TRACK] 지금은 태우지 못했다. equipmentId=%s, chamberId=%s".formatted(equipmentId, chamberId));
            return true;
        }
    }
}
