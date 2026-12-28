package io.github.hjjang.equipmentlink.host;

import io.github.hjjang.equipmentlink.hsms.HsmsTimers;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 설정에 적힌 장비에 붙는다.
 *
 * <p>붙는 일을 뒤에서 되풀이한다. 호스트가 장비보다 먼저 뜨는 것은 흔한 일이고,
 * 그때마다 기동이 실패하면 띄우는 순서를 사람이 맞춰야 한다.
 * 아직 없는 장비는 나중에 붙으면 되므로, 붙을 때까지 기다리느라 기동을 막지 않는다.
 *
 * <p>한 번 붙은 뒤에도 계속 지켜본다. 두절은 일상이고 그때마다 사람이 호스트를 다시 올릴 수는 없다.
 * 다시 붙을 때 장비가 쌓아 둔 것을 받아 오므로, 끊겨 있던 구간의 기록도 그 자리에서 메워진다.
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

    private final Set<String> everConnected = ConcurrentHashMap.newKeySet();

    @Override
    public void run(ApplicationArguments args){
        if (properties.equipments().isEmpty()) {
            return;
        }
        Thread connector = new Thread(this::keepConnected, "equipment-connector");
        connector.setDaemon(true);
        connector.start();
    }

    private void keepConnected(){
        while (!Thread.currentThread().isInterrupted()) {
            for (EquipmentLinkProperties.Equipment equipment : properties.equipments()) {
                if (equipments.isReady(equipment.id())) {
                    continue;
                }
                connect(equipment);
            }
            pause();
        }
    }

    private void connect(EquipmentLinkProperties.Equipment equipment){
        boolean returning = everConnected.contains(equipment.id());
        try {
            equipments.register(EquipmentLink.open(equipment.id(), equipment.host(), equipment.port(),
                    EquipmentProfile.etch200(), HsmsTimers.defaults(), tracking));
            everConnected.add(equipment.id());
            LOG.log(System.Logger.Level.INFO,
                    "[TRACK] 장비에 %s. equipmentId=%s".formatted(returning ? "다시 붙었다" : "붙었다", equipment.id()));
        } catch (RuntimeException e) {
            // 아직 뜨지 않은 장비를 기다리는 것은 늘 있는 일이라 조용히 넘긴다.
            // 붙었던 장비가 떨어진 것은 다르다. 그건 알아야 한다.
            LOG.log(returning ? System.Logger.Level.WARNING : System.Logger.Level.DEBUG,
                    "[TRACK] 붙지 못했다. equipmentId=%s, reason=%s".formatted(equipment.id(), e.getMessage()));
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
