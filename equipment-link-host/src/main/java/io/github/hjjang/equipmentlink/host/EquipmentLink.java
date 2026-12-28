package io.github.hjjang.equipmentlink.host;

import io.github.hjjang.equipmentlink.gem.GemCommandAck;
import io.github.hjjang.equipmentlink.gem.GemEventReport;
import io.github.hjjang.equipmentlink.gem.GemHost;
import io.github.hjjang.equipmentlink.gem.GemIdentity;
import io.github.hjjang.equipmentlink.hsms.HsmsTimers;
import io.github.hjjang.equipmentlink.secs2.SecsItem;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * 장비 한 대와 맞닿은 자리. 번호로 오가는 것을 호스트의 말로 옮긴다.
 *
 * <p>연결이 서면 통신을 확립하고, 제어권을 얻고, 받을 보고를 정의하는 데까지 한 번에 간다.
 * 이 준비가 끝나야 비로소 Lot 을 태울 수 있다.
 *
 * <p>이벤트는 받은 즉시 뜻으로 바꿔 바깥에 넘긴다. 번호를 그대로 흘려보내면
 * 벤더가 다른 장비를 붙일 때마다 흐름 전체를 고쳐야 한다.
 *
 * @author hjjang
 */
public final class EquipmentLink implements AutoCloseable {

    private final String equipmentId;
    private final EquipmentProfile profile;
    private final GemHost gem;

    private EquipmentLink(String equipmentId, String address, int port, EquipmentProfile profile,
                          HsmsTimers timers, Consumer<EquipmentEvent> sink){
        this.equipmentId = equipmentId;
        this.profile = profile;
        this.gem = GemHost.connect(address, port, 1, timers, new GemIdentity("FAB-HOST", "1.0.0"));
        gem.onEvent(report -> sink.accept(translate(report)));
    }

    /** 장비에 붙어 보고를 받을 준비까지 마친다. */
    public static EquipmentLink open(String equipmentId, String address, int port, EquipmentProfile profile,
                                     HsmsTimers timers, Consumer<EquipmentEvent> sink){
        EquipmentLink link = new EquipmentLink(equipmentId, address, port, profile, timers, sink);
        try {
            link.gem.establishCommunication(Duration.ofSeconds(30));
            link.gem.requestOnline();
            link.defineReporting();
        } catch (RuntimeException e) {
            link.close();
            throw e;
        }
        return link;
    }

    public String equipmentId(){
        return equipmentId;
    }

    /**
     * 공정 한 건을 좇는 데 필요한 값을 한 묶음으로 정의하고, 관심 있는 일에 모두 같은 묶음을 건다.
     *
     * <p>이벤트마다 다른 묶음을 쓰면 받는 쪽이 이벤트별로 읽는 법을 따로 알아야 한다.
     */
    private void defineReporting(){
        gem.defineReport(1, List.of(profile.chamberVariable(), profile.lotVariable(),
                profile.recipeVariable(), profile.processingStateVariable()));
        List<Long> watched = List.of(profile.recipeSelectedEvent(), profile.processingStartedEvent(),
                profile.processingCompletedEvent(), profile.processingStoppedEvent());
        watched.forEach(eventId -> gem.linkEvent(eventId, List.of(1L)));
        gem.enableEvents(watched);
    }

    public void selectRecipe(String chamberId, String recipeId){
        require("PP-SELECT", gem.command("PP-SELECT", Map.of("CHAMBER", chamberId, "PPID", recipeId)));
    }

    public void startLot(String chamberId, String lotId){
        require("START", gem.command("START", Map.of("CHAMBER", chamberId, "LOTID", lotId)));
    }

    public void stopChamber(String chamberId){
        require("STOP", gem.command("STOP", Map.of("CHAMBER", chamberId)));
    }

    private void require(String command, GemCommandAck ack){
        if (!ack.isAccepted()) {
            throw new TrackingException("[TRACK] 장비가 명령을 받아들이지 않았다. equipment=%s, command=%s, ack=%s"
                    .formatted(equipmentId, command, ack));
        }
    }

    private EquipmentEvent translate(GemEventReport report){
        return new EquipmentEvent(equipmentId,
                kindOf(report.eventId()),
                report.eventId(),
                textOf(report, profile.chamberVariable()),
                textOf(report, profile.lotVariable()),
                textOf(report, profile.recipeVariable()),
                textOf(report, profile.processingStateVariable()),
                report.reports().toString());
    }

    private EquipmentEventKind kindOf(long eventId){
        if (eventId == profile.recipeSelectedEvent()) {
            return EquipmentEventKind.RECIPE_SELECTED;
        }
        if (eventId == profile.processingStartedEvent()) {
            return EquipmentEventKind.PROCESSING_STARTED;
        }
        if (eventId == profile.processingCompletedEvent()) {
            return EquipmentEventKind.PROCESSING_COMPLETED;
        }
        if (eventId == profile.processingStoppedEvent()) {
            return EquipmentEventKind.PROCESSING_STOPPED;
        }
        return EquipmentEventKind.OTHER;
    }

    private String textOf(GemEventReport report, long variableId){
        SecsItem value = report.valueOf(variableId);
        return value == null ? null : value.asAscii();
    }

    @Override
    public void close(){
        gem.close();
    }
}
