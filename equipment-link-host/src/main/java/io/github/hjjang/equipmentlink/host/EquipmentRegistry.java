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

    /** 같은 장비에 다시 붙으면 앞의 연결은 닫고 갈아 끼운다. */
    public void register(EquipmentLink link){
        EquipmentLink previous = links.put(link.equipmentId(), link);
        if (previous != null) {
            previous.close();
        }
    }

    /** 붙어 있고 지시를 받을 수 있는 상태인지. */
    public boolean isReady(String equipmentId){
        EquipmentLink link = links.get(equipmentId);
        return link != null && link.isReady();
    }

    /**
     * 지시를 보낼 장비를 찾는다.
     *
     * <p>끊긴 장비에 보내면 기한이 다 찰 때까지 걸려 있다가 실패한다.
     * 그 앞에서 멈추는 편이 빠르고, 무엇이 잘못됐는지도 분명하다.
     */
    public EquipmentLink linkOf(String equipmentId){
        EquipmentLink link = links.get(equipmentId);
        if (link == null) {
            throw new TrackingException("[TRACK] 붙어 있지 않은 장비다. equipmentId=%s".formatted(equipmentId));
        }
        if (!link.isReady()) {
            throw new TrackingException("[TRACK] 지금 지시를 받을 수 없는 장비다. equipmentId=%s".formatted(equipmentId));
        }
        return link;
    }

    @Override
    public void close(){
        links.values().forEach(EquipmentLink::close);
        links.clear();
    }
}
