package io.github.hjjang.equipmentlink.host;

import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 지금 붙어 있는 장비들.
 *
 * <p>Lot 을 태우려면 그 장비와의 연결이 먼저 서 있어야 한다. 연결이 없는 장비에 지시가 들어오면
 * 조용히 넘기지 않고 멈춘다. 기록은 남았는데 장비는 아무것도 하지 않는 상태가 가장 나쁘다.
 *
 * @author hjjang
 */
@Component
public class EquipmentRegistry implements AutoCloseable {

    private final Map<String, EquipmentLink> links = new ConcurrentHashMap<>();

    public void register(EquipmentLink link){
        links.put(link.equipmentId(), link);
    }

    public EquipmentLink linkOf(String equipmentId){
        EquipmentLink link = links.get(equipmentId);
        if (link == null) {
            throw new TrackingException("[TRACK] 붙어 있지 않은 장비다. equipmentId=%s".formatted(equipmentId));
        }
        return link;
    }

    @Override
    public void close(){
        links.values().forEach(EquipmentLink::close);
        links.clear();
    }
}
