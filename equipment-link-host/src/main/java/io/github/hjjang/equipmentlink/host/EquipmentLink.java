package io.github.hjjang.equipmentlink.host;

import io.github.hjjang.equipmentlink.gem.GemAlarm;
import io.github.hjjang.equipmentlink.gem.GemCommandAck;
import io.github.hjjang.equipmentlink.gem.GemEventReport;
import io.github.hjjang.equipmentlink.gem.GemHost;
import io.github.hjjang.equipmentlink.gem.GemIdentity;
import io.github.hjjang.equipmentlink.hsms.HsmsTimers;
import io.github.hjjang.equipmentlink.secs2.SecsItem;

import java.time.Duration;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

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
                          HsmsTimers timers, EquipmentFeed feed){
        this.equipmentId = equipmentId;
        this.profile = profile;
        this.gem = GemHost.connect(address, port, 1, timers, new GemIdentity("FAB-HOST", "1.0.0"));
        gem.onEvent(report -> feed.onEvent(translate(report)));
        gem.onAlarm(alarm -> feed.onAlarm(translate(alarm)));
    }

    /** 장비에 붙어 보고를 받을 준비까지 마친다. */
    public static EquipmentLink open(String equipmentId, String address, int port, EquipmentProfile profile,
                                     HsmsTimers timers, EquipmentFeed feed){
        EquipmentLink link = new EquipmentLink(equipmentId, address, port, profile, timers, feed);
        try {
            link.gem.establishCommunication(Duration.ofSeconds(30));
            link.gem.requestOnline();
            link.defineReporting();
            // 어떤 이상을 받을지 고르지 않는다. 호스트가 모르는 이상일수록 받아 둬야 한다.
            link.gem.enableAlarms(0);
            // 끊겨 있던 동안 장비가 쌓아 둔 것을 받아 온다. 이것을 하지 않으면
            // 장비가 아무리 잘 쌓아 둬도 영영 내보내지 못한다.
            link.gem.requestSpooledData();
            link.awaitSpoolDrained();
            feed.onReconnected(equipmentId, link.runningLots());
        } catch (RuntimeException e) {
            link.close();
            throw e;
        }
        return link;
    }

    public String equipmentId(){
        return equipmentId;
    }

    /** 지금 지시를 보낼 수 있는 상태인지. 끊긴 장비에 Lot 을 태우면 되돌리는 일만 생긴다. */
    public boolean isReady(){
        return gem.isReady();
    }

    /**
     * 공정 한 건을 좇는 데 필요한 값을 한 묶음으로 정의하고, 관심 있는 일에 모두 같은 묶음을 건다.
     *
     * <p>이벤트마다 다른 묶음을 쓰면 받는 쪽이 이벤트별로 읽는 법을 따로 알아야 한다.
     *
     * <p>먼저 지우고 시작한다. 보고 설정은 장비가 들고 있는 것이라 연결이 끊겼다 붙어도 남아 있고,
     * 같은 번호로 다시 정의하면 이미 있다는 이유로 거절당한다.
     * 호스트가 다시 뜬 뒤에도 같은 길로 지나갈 수 있어야 한다.
     */
    private void defineReporting(){
        gem.deleteAllReports();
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

    /** 장비가 지금 들고 있는 Lot. 호스트 기록과 어긋나면 그 Lot 은 장비가 잃어버린 것이다. */
    public Set<String> runningLots(){
        String listed = gem.readVariables(List.of(profile.runningLotsVariable())).get(0).asAscii();
        if (listed.isBlank()) {
            return Set.of();
        }
        return new HashSet<>(Arrays.asList(listed.split(",")));
    }

    /**
     * 쌓여 있던 것이 모두 올라올 때까지 기다린다.
     *
     * <p>이것을 기다리지 않고 상태를 맞춰 보면, 아직 길 위에 있는 완료 보고 때문에
     * 멀쩡히 끝난 Lot 을 장비가 잃어버린 것으로 오해한다.
     */
    private void awaitSpoolDrained(){
        long deadline = System.currentTimeMillis() + 10000;
        while (System.currentTimeMillis() < deadline) {
            if (gem.readVariables(List.of(profile.spooledCountVariable())).get(0).asLong(0) == 0) {
                return;
            }
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private EquipmentAlarm translate(GemAlarm alarm){
        return new EquipmentAlarm(equipmentId, alarm.alarmId(), alarm.text(), alarm.raised());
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
