package io.github.hjjang.equipmentlink.gem;

import io.github.hjjang.equipmentlink.hsms.HsmsMessage;
import io.github.hjjang.equipmentlink.hsms.HsmsPassiveEndpoint;
import io.github.hjjang.equipmentlink.hsms.HsmsReply;
import io.github.hjjang.equipmentlink.hsms.HsmsSession;
import io.github.hjjang.equipmentlink.secs2.SecsItem;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 장비 쪽 GEM 구현. 호스트가 거는 요청에 답하고 자신의 상태와 보고 설정을 관리한다.
 *
 * <p>맡는 일은 넷이다. 통신을 확립하고, 누가 장비를 모는지(제어 상태)를 지키고,
 * 호스트가 정의한 대로 이벤트를 보고하고, 해석할 수 없는 메시지에는 사유를 알린다.
 *
 * <p>제어 상태를 지키는 것이 특히 중요하다. 호스트 명령을 아무 때나 받으면
 * 현장에서 장비를 직접 조작하는 사람과 충돌한다. 그래서 ONLINE/REMOTE 가 아니면
 * 명령을 처리기까지 내리지 않고 GEM 계층에서 돌려보낸다.
 *
 * <p>무엇을 보고할지는 장비가 정하지 않는다. 호스트마다 필요한 값이 달라서,
 * 리포트 구성과 이벤트 연결을 모두 호스트가 런타임에 내려 준다.
 * 장비는 자기가 내놓을 수 있는 변수와 일어날 수 있는 이벤트만 미리 밝혀 둔다.
 *
 * @author hjjang
 */
public final class GemEquipment implements AutoCloseable {

    private final GemIdentity identity;
    private final HsmsSession session;
    private final AtomicReference<GemCommunicationState> communication =
            new AtomicReference<>(GemCommunicationState.NOT_COMMUNICATING);
    private final AtomicReference<GemControlState> control =
            new AtomicReference<>(GemControlState.EQUIPMENT_OFFLINE);

    private final Map<Long, GemVariable> variables = new ConcurrentHashMap<>();
    private final Set<Long> declaredEvents = ConcurrentHashMap.newKeySet();
    private final Map<Long, List<Long>> reports = new ConcurrentHashMap<>();
    private final Map<Long, List<Long>> eventLinks = new ConcurrentHashMap<>();
    private final Set<Long> enabledEvents = ConcurrentHashMap.newKeySet();
    private final AtomicInteger dataIdSeed = new AtomicInteger(1);

    private volatile GemControlState onlineChoice = GemControlState.ONLINE_REMOTE;
    private volatile GemCommandHandler commandHandler = (command, parameters) -> GemCommandAck.UNKNOWN_COMMAND;

    private GemEquipment(HsmsPassiveEndpoint endpoint, GemIdentity identity){
        this.identity = identity;
        // 세션을 먼저 받아 그 세션으로 수신 경로를 짓는다. 필드에 담기기 전에 첫 메시지가 와도 안전하다.
        this.session = endpoint.acceptWith(opened -> request -> receive(opened, request));
    }

    /** 접속을 기다렸다가 연결이 서면 그 위에 GEM 계층을 얹는다. */
    public static GemEquipment accept(HsmsPassiveEndpoint endpoint, GemIdentity identity){
        return new GemEquipment(endpoint, identity);
    }

    public GemCommunicationState communicationState(){
        return communication.get();
    }

    public GemControlState controlState(){
        return control.get();
    }

    /** 통신을 받지 않도록 꺼 둔다. 이 동안 들어온 확립 요청은 거절한다. */
    public void disableCommunication(){
        communication.set(GemCommunicationState.DISABLED);
    }

    public void enableCommunication(){
        communication.compareAndSet(GemCommunicationState.DISABLED, GemCommunicationState.NOT_COMMUNICATING);
    }

    /** 장비 조작 패널에서 원격을 고른 상황. 온라인이면 지금 상태도 함께 바뀐다. */
    public void switchToRemote(){
        onlineChoice = GemControlState.ONLINE_REMOTE;
        control.compareAndSet(GemControlState.ONLINE_LOCAL, GemControlState.ONLINE_REMOTE);
    }

    /** 장비 조작 패널에서 직접 조작을 고른 상황. 호스트 명령은 이때부터 받지 않는다. */
    public void switchToLocal(){
        onlineChoice = GemControlState.ONLINE_LOCAL;
        control.compareAndSet(GemControlState.ONLINE_REMOTE, GemControlState.ONLINE_LOCAL);
    }

    public void onCommand(GemCommandHandler handler){
        this.commandHandler = handler;
    }

    /** 이 장비가 내놓을 수 있는 값을 밝힌다. 여기에 없는 변수는 리포트에 담을 수 없다. */
    public void declareVariable(GemVariable variable){
        variables.put(variable.id(), variable);
    }

    /** 이 장비에서 일어날 수 있는 일을 밝힌다. 여기에 없는 이벤트는 연결할 수 없다. */
    public void declareEvent(long eventId){
        declaredEvents.add(eventId);
    }

    /**
     * 이벤트가 일어났음을 호스트에 알린다.
     *
     * <p>활성화되지 않았거나 연결된 리포트가 없으면 아무것도 보내지 않는다.
     * 호스트가 받겠다고 한 것만 보내는 것이 이 체계의 요점이다.
     *
     * <p>값은 지금 이 순간 변수에서 읽는다. 호스트의 응답(S6F12)까지 기다린다.
     */
    public void reportEvent(long eventId){
        if (!enabledEvents.contains(eventId)) {
            return;
        }
        List<Long> linked = eventLinks.get(eventId);
        if (linked == null || linked.isEmpty()) {
            return;
        }
        List<SecsItem> bundles = new ArrayList<>();
        for (Long reportId : linked) {
            List<SecsItem> values = new ArrayList<>();
            for (Long variableId : reports.getOrDefault(reportId, List.of())) {
                values.add(currentValue(variableId));
            }
            bundles.add(SecsItem.list(SecsItem.u4(reportId), SecsItem.list(values)));
        }
        session.request(6, 11, SecsItem.list(
                SecsItem.u4(dataIdSeed.getAndIncrement()),
                SecsItem.u4(eventId),
                SecsItem.list(bundles)));
    }

    /** 정의에 없는 변수는 빈 항목으로 돌려준다. 표준이 정한 "값 없음"의 표현이다. */
    private SecsItem currentValue(long variableId){
        GemVariable variable = variables.get(variableId);
        return variable == null ? SecsItem.list() : variable.read();
    }

    private HsmsReply receive(HsmsSession opened, HsmsMessage request){
        return switch (request.stream()) {
            case 1 -> receiveStatusRequest(opened, request);
            case 2 -> receiveControlRequest(opened, request);
            default -> reportUnrecognized(opened, request, 3);
        };
    }

    private HsmsReply receiveStatusRequest(HsmsSession opened, HsmsMessage request){
        return switch (request.function()) {
            // S1F1 살아 있는지 묻는다
            case 1 -> HsmsReply.of(identity.asItem());
            // S1F3 변수의 현재 값을 묻는다
            case 3 -> HsmsReply.of(valuesOf(request.body()));
            // S1F11 변수의 이름과 단위를 묻는다
            case 11 -> HsmsReply.of(descriptionsOf(request.body()));
            // S1F13 통신 확립 요청
            case 13 -> acknowledgeCommunication();
            // S1F15 오프라인으로 내려 달라는 요청
            case 15 -> {
                control.set(GemControlState.HOST_OFFLINE);
                yield HsmsReply.of(SecsItem.binary((byte) 0));
            }
            // S1F17 온라인으로 올려 달라는 요청
            case 17 -> acknowledgeOnlineRequest();
            default -> reportUnrecognized(opened, request, 5);
        };
    }

    private HsmsReply receiveControlRequest(HsmsSession opened, HsmsMessage request){
        return switch (request.function()) {
            // S2F33 리포트 정의
            case 33 -> defineReports(request.body());
            // S2F35 이벤트에 리포트 연결
            case 35 -> linkEvents(request.body());
            // S2F37 이벤트 보고 켜고 끄기
            case 37 -> switchEvents(request.body());
            // S2F41 원격 명령
            case 41 -> HsmsReply.of(performRemoteCommand(request.body()));
            default -> reportUnrecognized(opened, request, 5);
        };
    }

    private HsmsReply acknowledgeCommunication(){
        if (communication.get() == GemCommunicationState.DISABLED) {
            return HsmsReply.of(SecsItem.list(SecsItem.binary((byte) 1), identity.asItem()));
        }
        communication.set(GemCommunicationState.COMMUNICATING);
        return HsmsReply.of(SecsItem.list(SecsItem.binary((byte) 0), identity.asItem()));
    }

    /**
     * 호스트는 온라인까지만 요청할 수 있고, LOCAL 과 REMOTE 중 무엇이 될지는 장비가 정한다.
     *
     * <p>올라갈 준비에 시간이 걸리는 장비는 ATTEMPT_ONLINE 을 거친다.
     * 여기서는 준비할 것이 없어 곧바로 조작 패널이 고른 상태로 간다.
     */
    private HsmsReply acknowledgeOnlineRequest(){
        if (control.get().isOnline()) {
            return HsmsReply.of(SecsItem.binary((byte) 2));
        }
        control.set(onlineChoice);
        return HsmsReply.of(SecsItem.binary((byte) 0));
    }

    private SecsItem performRemoteCommand(SecsItem request){
        if (!control.get().acceptsRemoteCommand()) {
            return acknowledgement(GemCommandAck.CANNOT_PERFORM_NOW);
        }
        String command = request.item(0).asAscii();
        SecsItem given = request.item(1);
        Map<String, String> parameters = new LinkedHashMap<>();
        for (int i = 0; i < given.size(); i++) {
            SecsItem pair = given.item(i);
            parameters.put(pair.item(0).asAscii(), pair.item(1).asAscii());
        }
        return acknowledgement(commandHandler.onCommand(command, parameters));
    }

    /** S2F42의 모양. 뒤쪽 목록은 문제가 된 설정값을 짚어 주는 자리이고 여기서는 비워 둔다. */
    private SecsItem acknowledgement(GemCommandAck ack){
        return SecsItem.list(SecsItem.binary((byte) ack.code()), SecsItem.list());
    }

    /**
     * 리포트를 정의한다. 변수 목록이 비어 있으면 그 리포트를 지우라는 뜻이다.
     *
     * <p>어긋난 항목이 하나라도 있으면 아무것도 반영하지 않는다.
     * 절반만 받아들이면 호스트와 장비가 서로 다른 설정을 들고 있게 되고,
     * 그 뒤로 오는 보고는 호스트가 해석할 수 없다.
     */
    private HsmsReply defineReports(SecsItem request){
        SecsItem definitions = request.item(1);
        if (definitions.size() == 0) {
            reports.clear();
            eventLinks.clear();
            return ack(0);
        }
        Map<Long, List<Long>> staged = new LinkedHashMap<>();
        for (int i = 0; i < definitions.size(); i++) {
            SecsItem definition = definitions.item(i);
            long reportId = definition.item(0).asLong(0);
            SecsItem requested = definition.item(1);
            if (requested.size() == 0) {
                staged.put(reportId, List.of());
                continue;
            }
            if (reports.containsKey(reportId)) {
                return ack(3);
            }
            List<Long> variableIds = new ArrayList<>();
            for (int v = 0; v < requested.size(); v++) {
                long variableId = requested.item(v).asLong(0);
                if (!variables.containsKey(variableId)) {
                    return ack(4);
                }
                variableIds.add(variableId);
            }
            staged.put(reportId, variableIds);
        }
        staged.forEach((reportId, variableIds) -> {
            if (variableIds.isEmpty()) {
                reports.remove(reportId);
                eventLinks.values().forEach(linked -> linked.remove(reportId));
                return;
            }
            reports.put(reportId, variableIds);
        });
        return ack(0);
    }

    /** 어떤 일이 일어났을 때 어떤 리포트를 실어 보낼지 묶는다. 리포트 목록이 비면 연결을 끊는다. */
    private HsmsReply linkEvents(SecsItem request){
        SecsItem links = request.item(1);
        if (links.size() == 0) {
            eventLinks.clear();
            return ack(0);
        }
        Map<Long, List<Long>> staged = new LinkedHashMap<>();
        for (int i = 0; i < links.size(); i++) {
            SecsItem link = links.item(i);
            long eventId = link.item(0).asLong(0);
            if (!declaredEvents.contains(eventId)) {
                return ack(4);
            }
            SecsItem requested = link.item(1);
            if (requested.size() == 0) {
                staged.put(eventId, List.of());
                continue;
            }
            if (eventLinks.containsKey(eventId)) {
                return ack(3);
            }
            List<Long> reportIds = new ArrayList<>();
            for (int r = 0; r < requested.size(); r++) {
                long reportId = requested.item(r).asLong(0);
                if (!reports.containsKey(reportId)) {
                    return ack(5);
                }
                reportIds.add(reportId);
            }
            staged.put(eventId, reportIds);
        }
        staged.forEach((eventId, reportIds) -> {
            if (reportIds.isEmpty()) {
                eventLinks.remove(eventId);
                return;
            }
            eventLinks.put(eventId, new ArrayList<>(reportIds));
        });
        return ack(0);
    }

    /** 이벤트 보고를 켜고 끈다. 목록이 비어 있으면 밝혀 둔 이벤트 전체가 대상이다. */
    private HsmsReply switchEvents(SecsItem request){
        boolean turningOn = request.item(0).asBooleans()[0];
        SecsItem requested = request.item(1);
        if (requested.size() == 0) {
            if (turningOn) {
                enabledEvents.addAll(declaredEvents);
            } else {
                enabledEvents.clear();
            }
            return ack(0);
        }
        List<Long> eventIds = new ArrayList<>();
        for (int i = 0; i < requested.size(); i++) {
            long eventId = requested.item(i).asLong(0);
            if (!declaredEvents.contains(eventId)) {
                return ack(1);
            }
            eventIds.add(eventId);
        }
        if (turningOn) {
            enabledEvents.addAll(eventIds);
        } else {
            eventIds.forEach(enabledEvents::remove);
        }
        return ack(0);
    }

    private SecsItem valuesOf(SecsItem request){
        List<SecsItem> values = new ArrayList<>();
        for (Long variableId : requestedVariables(request)) {
            values.add(currentValue(variableId));
        }
        return SecsItem.list(values);
    }

    private SecsItem descriptionsOf(SecsItem request){
        List<SecsItem> descriptions = new ArrayList<>();
        for (Long variableId : requestedVariables(request)) {
            GemVariable variable = variables.get(variableId);
            descriptions.add(SecsItem.list(
                    SecsItem.u4(variableId),
                    SecsItem.ascii(variable == null ? "" : variable.name()),
                    SecsItem.ascii(variable == null ? "" : variable.units())));
        }
        return SecsItem.list(descriptions);
    }

    /** 빈 목록은 "전부"라는 뜻이다. 이때는 번호 차례로 돌려줘야 호스트가 짝을 맞출 수 있다. */
    private List<Long> requestedVariables(SecsItem request){
        if (request == null || request.size() == 0) {
            return new ArrayList<>(new TreeMap<>(variables).keySet());
        }
        List<Long> variableIds = new ArrayList<>();
        for (int i = 0; i < request.size(); i++) {
            variableIds.add(request.item(i).asLong(0));
        }
        return variableIds;
    }

    private HsmsReply ack(int code){
        return HsmsReply.of(SecsItem.binary((byte) code));
    }

    /**
     * 해석할 수 없는 메시지를 받았음을 알리고 트랜잭션을 닫는다.
     *
     * <p>머리 10바이트를 그대로 실어 보내면 호스트가 그 안의 SystemBytes 로
     * 자기가 보낸 어느 요청이 걸렸는지 되짚을 수 있다.
     */
    private HsmsReply reportUnrecognized(HsmsSession opened, HsmsMessage request, int function){
        opened.post(9, function, SecsItem.binary(Arrays.copyOf(request.encode(), 10)));
        return HsmsReply.abort();
    }

    @Override
    public void close(){
        session.close();
    }
}
