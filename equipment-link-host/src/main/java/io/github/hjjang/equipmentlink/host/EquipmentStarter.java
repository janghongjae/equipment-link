package io.github.hjjang.equipmentlink.host;

import io.github.hjjang.equipmentlink.hsms.HsmsTimers;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 설정에 적힌 장비에 붙는다.
 *
 * <p>붙는 일을 뒤에서 되풀이한다. 호스트가 장비보다 먼저 뜨는 것은 흔한 일이고,
 * 그때마다 기동이 실패하면 띄우는 순서를 사람이 맞춰야 한다.
 * 아직 없는 장비는 나중에 붙으면 되므로, 붙을 때까지 기다리느라 기동을 막지 않는다.
 *
 * @author hjjang
 */
@Component
@ConditionalOnProperty(name = "equipment-link.auto-connect", havingValue = "true")
public class EquipmentStarter implements ApplicationRunner {

    private static final System.Logger LOG = System.getLogger(EquipmentStarter.class.getName());

    @Autowired
    private EquipmentLinkProperties properties;

    @Autowired
    private EquipmentRegistry equipments;

    @Autowired
    private TrackingService tracking;

    @Override
    public void run(ApplicationArguments args){
        if (properties.equipments().isEmpty()) {
            return;
        }
        Thread connector = new Thread(this::connectAll, "equipment-connector");
        connector.setDaemon(true);
        connector.start();
    }

    private void connectAll(){
        List<EquipmentLinkProperties.Equipment> remaining = new ArrayList<>(properties.equipments());
        while (!remaining.isEmpty()) {
            remaining.removeIf(this::connect);
            if (remaining.isEmpty()) {
                return;
            }
            pause();
        }
    }

    private boolean connect(EquipmentLinkProperties.Equipment equipment){
        try {
            equipments.register(EquipmentLink.open(equipment.id(), equipment.host(), equipment.port(),
                    EquipmentProfile.etch200(), HsmsTimers.defaults(), tracking));
            LOG.log(System.Logger.Level.INFO, "[TRACK] 장비에 붙었다. equipmentId=" + equipment.id());
            return true;
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.INFO,
                    "[TRACK] 아직 붙지 못했다. equipmentId=%s, reason=%s".formatted(equipment.id(), e.getMessage()));
            return false;
        }
    }

    private void pause(){
        try {
            Thread.sleep(3000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
