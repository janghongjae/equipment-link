package io.github.hjjang.equipmentlink.simulator;

import io.github.hjjang.equipmentlink.gem.GemCommandAck;
import io.github.hjjang.equipmentlink.gem.GemControlState;
import io.github.hjjang.equipmentlink.gem.GemEquipment;
import io.github.hjjang.equipmentlink.gem.GemIdentity;
import io.github.hjjang.equipmentlink.gem.GemVariable;
import io.github.hjjang.equipmentlink.hsms.HsmsPassiveEndpoint;
import io.github.hjjang.equipmentlink.secs2.SecsItem;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 공정을 흉내 내는 가상 장비. GEM 계층 위에 "실제로 무언가를 하는" 장비를 얹는다.
 *
 * <p>호스트가 보내는 것은 세 가지 명령뿐이다. 레시피를 걸고(PP-SELECT), Lot 을 태우고(START),
 * 필요하면 중단한다(STOP). 그 뒤의 진행은 장비가 스스로 이벤트로 알린다.
 * 호스트가 상태를 캐묻지 않아도 되는 것이 이 체계의 요점이다.
 *
 * <p>START 에는 "받아들였고 끝나면 따로 알리겠다"로 답한다. 공정이 끝날 때까지 응답을 붙들고
 * 있으면 기한을 넘기고, 그 사이 호스트는 다른 챔버에 아무것도 걸 수 없기 때문이다.
 *
 * <p>이벤트에 실을 값은 그 순간 찍어 두고, 챔버를 놓아준 뒤에 내보낸다. 호스트가 "끝났다"를
 * 본 시점에 그 챔버는 이미 다음 Lot 을 받을 수 있어야 한다. 챔버가 여럿이라 보고가 겹칠 수 있어
 * 내보내는 구간은 하나로 묶는다. 실제 장비도 보고를 줄 세워 내보낸다.
 *
 * @author hjjang
 */
public final class VirtualEquipment implements AutoCloseable {

    private final GemEquipment equipment;
    private final Map<String, ProcessChamber> chambers = new LinkedHashMap<>();
    private final Map<String, ProcessRecipe> recipes = new ConcurrentHashMap<>();
    private final ScheduledExecutorService processing;
    private final Object reportLock = new Object();

    private volatile ProcessSnapshot reporting = ProcessSnapshot.empty();

    private VirtualEquipment(HsmsPassiveEndpoint endpoint, GemIdentity identity, List<String> chamberNames){
        chamberNames.forEach(name -> chambers.put(name, new ProcessChamber(name)));
        this.processing = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "equipment-processing");
            thread.setDaemon(true);
            return thread;
        });
        this.equipment = GemEquipment.accept(endpoint, identity);
        declareCapabilities();
        equipment.onCommand(this::performCommand);
    }

    /** 접속을 기다렸다가 연결이 서면 공정을 받을 준비를 마친다. */
    public static VirtualEquipment accept(HsmsPassiveEndpoint endpoint, GemIdentity identity, List<String> chamberNames){
        return new VirtualEquipment(endpoint, identity, chamberNames);
    }

    /** 장비에 레시피를 적재한다. 적재되지 않은 레시피는 걸 수 없다. */
    public void loadRecipe(ProcessRecipe recipe){
        recipes.put(recipe.id(), recipe);
    }

    public ProcessChamber chamber(String name){
        return chambers.get(name);
    }

    public GemControlState controlState(){
        return equipment.controlState();
    }

    public void switchToRemote(){
        equipment.switchToRemote();
    }

    public void switchToLocal(){
        equipment.switchToLocal();
    }

    private void declareCapabilities(){
        equipment.declareVariable(GemVariable.of(EquipmentCatalog.CHAMBER_ID, "ChamberId", "",
                () -> SecsItem.ascii(reporting.chamberName())));
        equipment.declareVariable(GemVariable.of(EquipmentCatalog.LOT_ID, "LotId", "",
                () -> SecsItem.ascii(reporting.lotId())));
        equipment.declareVariable(GemVariable.of(EquipmentCatalog.RECIPE_ID, "RecipeId", "",
                () -> SecsItem.ascii(reporting.recipeId())));
        equipment.declareVariable(GemVariable.of(EquipmentCatalog.PROCESSING_STATE, "ProcessingState", "",
                () -> SecsItem.ascii(reporting.state().name())));
        equipment.declareVariable(GemVariable.of(EquipmentCatalog.RUNNING_CHAMBER_COUNT, "RunningChamberCount", "",
                () -> SecsItem.u2(runningChambers())));

        equipment.declareEvent(EquipmentCatalog.RECIPE_SELECTED);
        equipment.declareEvent(EquipmentCatalog.PROCESSING_STARTED);
        equipment.declareEvent(EquipmentCatalog.PROCESSING_COMPLETED);
        equipment.declareEvent(EquipmentCatalog.PROCESSING_STOPPED);
    }

    private int runningChambers(){
        return (int) chambers.values().stream()
                .filter(chamber -> chamber.state() == ProcessingState.EXECUTING)
                .count();
    }

    private GemCommandAck performCommand(String command, Map<String, String> parameters){
        return switch (command) {
            case "PP-SELECT" -> selectRecipe(parameters);
            case "START" -> startLot(parameters);
            case "STOP" -> stopLot(parameters);
            default -> GemCommandAck.UNKNOWN_COMMAND;
        };
    }

    private GemCommandAck selectRecipe(Map<String, String> parameters){
        ProcessChamber chamber = chambers.get(parameters.get("CHAMBER"));
        ProcessRecipe recipe = recipes.get(parameters.get("PPID"));
        if (chamber == null || recipe == null) {
            return GemCommandAck.INVALID_PARAMETER;
        }
        if (!chamber.load(recipe)) {
            return GemCommandAck.CANNOT_PERFORM_NOW;
        }
        report(EquipmentCatalog.RECIPE_SELECTED, ProcessSnapshot.of(chamber));
        return GemCommandAck.ACCEPTED;
    }

    private GemCommandAck startLot(Map<String, String> parameters){
        ProcessChamber chamber = chambers.get(parameters.get("CHAMBER"));
        String lotId = parameters.get("LOTID");
        if (chamber == null || lotId == null) {
            return GemCommandAck.INVALID_PARAMETER;
        }
        if (!chamber.run(lotId)) {
            return GemCommandAck.CANNOT_PERFORM_NOW;
        }
        report(EquipmentCatalog.PROCESSING_STARTED, ProcessSnapshot.of(chamber));
        processing.schedule(() -> finishLot(chamber),
                chamber.recipe().duration().toMillis(), TimeUnit.MILLISECONDS);
        return GemCommandAck.ACCEPTED_WILL_SIGNAL;
    }

    private GemCommandAck stopLot(Map<String, String> parameters){
        ProcessChamber chamber = chambers.get(parameters.get("CHAMBER"));
        if (chamber == null) {
            return GemCommandAck.INVALID_PARAMETER;
        }
        if (!chamber.endRun()) {
            return GemCommandAck.CANNOT_PERFORM_NOW;
        }
        ProcessSnapshot stopped = ProcessSnapshot.of(chamber);
        chamber.release();
        report(EquipmentCatalog.PROCESSING_STOPPED, stopped);
        return GemCommandAck.ACCEPTED;
    }

    /** 레시피에 적힌 시간이 다 찼다. 그 사이 중단됐다면 전이에 실패하므로 아무것도 알리지 않는다. */
    private void finishLot(ProcessChamber chamber){
        if (!chamber.endRun()) {
            return;
        }
        ProcessSnapshot completed = ProcessSnapshot.of(chamber);
        chamber.release();
        report(EquipmentCatalog.PROCESSING_COMPLETED, completed);
    }

    private void report(long eventId, ProcessSnapshot snapshot){
        synchronized (reportLock) {
            reporting = snapshot;
            equipment.reportEvent(eventId);
        }
    }

    @Override
    public void close(){
        processing.shutdownNow();
        equipment.close();
    }
}
