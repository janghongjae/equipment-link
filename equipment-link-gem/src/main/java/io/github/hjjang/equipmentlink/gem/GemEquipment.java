package io.github.hjjang.equipmentlink.gem;

import io.github.hjjang.equipmentlink.hsms.HsmsMessage;
import io.github.hjjang.equipmentlink.hsms.HsmsPassiveEndpoint;
import io.github.hjjang.equipmentlink.hsms.HsmsReply;
import io.github.hjjang.equipmentlink.hsms.HsmsSession;
import io.github.hjjang.equipmentlink.hsms.HsmsSessionListener;
import io.github.hjjang.equipmentlink.hsms.HsmsState;
import io.github.hjjang.equipmentlink.secs2.SecsItem;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 장비 쪽 GEM 구현. 호스트가 거는 요청에 답하고 자신의 상태와 보고 설정을 관리한다.
 *
 * <p>장비는 연결보다 오래 산다. 호스트가 끊겨도 공정은 계속 돌아가고, 그동안 일어난 일은
 * 사라지지 않아야 한다. 그래서 연결을 기다리는 일을 되풀이하고, 보낼 수 없는 보고는 쌓아 둔다.
 * 호스트가 돌아와 달라고 하면 그때 내보낸다.
 *
 * <p>설정은 연결을 넘어 남는다. 리포트 정의와 이벤트 연결은 장비가 들고 있는 것이지
 * 연결에 딸린 것이 아니다. 다만 통신 확립은 연결마다 다시 해야 한다.
 * 상대가 전과 같은 호스트라는 보장이 없기 때문이다.
 *
 * @author hjjang
 */
public final class GemEquipment implements AutoCloseable {

    private static final System.Logger LOG = System.getLogger(GemEquipment.class.getName());

    private final HsmsPassiveEndpoint endpoint;
    private final GemIdentity identity;
    private final int spoolCapacity;

    private final AtomicReference<GemCommunicationState> communication =
            new AtomicReference<>(GemCommunicationState.NOT_COMMUNICATING);
    private final AtomicReference<GemControlState> control =
            new AtomicReference<>(GemControlState.EQUIPMENT_OFFLINE);

    private final Map<Long, GemVariable> variables = new ConcurrentHashMap<>();
    private final Set<Long> declaredEvents = ConcurrentHashMap.newKeySet();
    private final Map<Long, List<Long>> reports = new ConcurrentHashMap<>();
    private final Map<Long, List<Long>> eventLinks = new ConcurrentHashMap<>();
    private final Set<Long> enabledEvents = ConcurrentHashMap.newKeySet();

    private final Map<Long, String> alarms = new ConcurrentHashMap<>();
    private final Set<Long> enabledAlarms = ConcurrentHashMap.newKeySet();
    private final Set<Long> raisedAlarms = ConcurrentHashMap.newKeySet();

    private final Deque<SpooledMessage> spool = new ArrayDeque<>();
    private final AtomicInteger discarded = new AtomicInteger();
    private final AtomicInteger dataIdSeed = new AtomicInteger(1);
    private final AtomicBoolean closed = new AtomicBoolean();
    private final ExecutorService spoolOutput;

    private volatile HsmsSession session;
    private volatile GemControlState onlineChoice = GemControlState.ONLINE_REMOTE;
    private volatile GemCommandHandler commandHandler = (command, parameters) -> GemCommandAck.UNKNOWN_COMMAND;

    private GemEquipment(HsmsPassiveEndpoint endpoint, GemIdentity identity, int spoolCapacity){
        this.endpoint = endpoint;
        this.identity = identity;
        this.spoolCapacity = spoolCapacity;
        this.spoolOutput = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "gem-spool-output");
            thread.setDaemon(true);
            return thread;
        });
        Thread acceptor = new Thread(this::acceptLoop, "gem-acceptor");
        acceptor.setDaemon(true);
        acceptor.start();
    }

    /** 연결을 기다리기 시작한다. 끊기면 다시 기다린다. */
    public static GemEquipment listenOn(HsmsPassiveEndpoint endpoint, GemIdentity identity){
        return new GemEquipment(endpoint, identity, 100);
    }

    /** @param spoolCapacity 통신이 끊긴 동안 쌓아 둘 수 있는 보고의 수 */
    public static GemEquipment listenOn(HsmsPassiveEndpoint endpoint, GemIdentity identity, int spoolCapacity){
        return new GemEquipment(endpoint, identity, spoolCapacity);
    }

    /** 호스트가 붙어 메시지를 주고받을 수 있게 될 때까지 기다린다. */
    public boolean awaitConnection(Duration within){
        long deadline = System.currentTimeMillis() + within.toMillis();
        while (System.currentTimeMillis() < deadline) {
            HsmsSession current = session;
            if (current != null && current.state() == HsmsState.SELECTED) {
                return true;
            }
            sleep();
        }
        return false;
    }

    private void acceptLoop(){
        while (!closed.get()) {
            CountDownLatch ended = new CountDownLatch(1);
            try {
                session = endpoint.acceptWith(opened -> new ConnectionHandler(opened, ended));
                // 연결이 새로 서면 통신은 다시 확립해야 한다. 상대가 전과 같은 호스트라는 보장이 없다.
                communication.compareAndSet(GemCommunicationState.COMMUNICATING,
                        GemCommunicationState.NOT_COMMUNICATING);
                ended.await();
                session = null;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (RuntimeException e) {
                if (closed.get()) {
                    return;
                }
                LOG.log(System.Logger.Level.DEBUG, "[GEM] 연결을 받지 못했다. reason=" + e);
            }
        }
    }

    /** 한 연결의 수명 동안 메시지를 받고, 끊기면 다음 연결을 기다리도록 알린다. */
    private final class ConnectionHandler implements HsmsSessionListener {

        private final HsmsSession opened;
        private final CountDownLatch ended;

        private ConnectionHandler(HsmsSession opened, CountDownLatch ended){
            this.opened = opened;
            this.ended = ended;
        }

        @Override
        public HsmsReply onDataMessage(HsmsMessage request){
            return receive(opened, request);
        }

        @Override
        public void onStateChanged(HsmsState previous, HsmsState current){
            if (current == HsmsState.NOT_CONNECTED) {
                ended.countDown();
            }
        }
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

    /** 지금 붙어 있는 연결을 끊는다. 장비는 계속 기다리고, 그동안 일어난 일은 쌓아 둔다. */
    public void disconnect(){
        HsmsSession current = session;
        if (current != null) {
            current.close();
        }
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

    /** 이 장비가 낼 수 있는 이상을 밝힌다. 설명은 사람이 읽을 것이라 장비가 붙여 보낸다. */
    public void declareAlarm(long alarmId, String text){
        alarms.put(alarmId, text);
        enabledAlarms.add(alarmId);
    }

    /** 쌓아 둔 보고의 수. 통신이 끊긴 동안 얼마나 밀렸는지를 나타낸다. */
    public int spoolCount(){
        synchronized (spool) {
            return spool.size();
        }
    }

    /** 자리가 모자라 버린 보고의 수. 0이 아니면 그 구간의 기록에 구멍이 있다는 뜻이다. */
    public int discardedCount(){
        return discarded.get();
    }

    /**
     * 이벤트가 일어났음을 호스트에 알린다.
     *
     * <p>활성화되지 않았거나 연결된 리포트가 없으면 아무것도 보내지 않는다.
     * 보낼 수 없는 상황이면 쌓아 둔다. 값은 쌓아 둘 때가 아니라 지금 읽는다.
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
        send(6, 11, SecsItem.list(SecsItem.u4(dataIdSeed.getAndIncrement()), SecsItem.u4(eventId),
                SecsItem.list(bundles)));
    }

    /** 이상이 걸렸음을 알린다. 같은 이상을 두 번 걸지는 않는다. */
    public void raiseAlarm(long alarmId){
        if (!alarms.containsKey(alarmId) || !raisedAlarms.add(alarmId)) {
            return;
        }
        sendAlarm(alarmId, true);
    }

    /** 이상이 풀렸음을 알린다. */
    public void clearAlarm(long alarmId){
        if (!raisedAlarms.remove(alarmId)) {
            return;
        }
        sendAlarm(alarmId, false);
    }

    private void sendAlarm(long alarmId, boolean raised){
        if (!enabledAlarms.contains(alarmId)) {
            return;
        }
        // ALCD 의 최상위 비트가 걸림과 풀림을 가른다. 나머지 비트는 이상의 갈래를 나타낸다.
        send(5, 1, SecsItem.list(SecsItem.binary((byte) (raised ? 0x80 : 0x00)),
                SecsItem.u4(alarmId), SecsItem.ascii(alarms.get(alarmId))));
    }

    /**
     * 호스트에 보낸다. 보낼 수 없으면 쌓아 둔다.
     *
     * <p>통신이 서 있지 않거나 보내다 실패하는 것은 장애가 아니라 늘 있는 일이다.
     * 여기서 던지면 공정을 돌리던 쪽이 그 사정까지 떠안아야 한다.
     */
    private void send(int stream, int function, SecsItem body){
        HsmsSession current = session;
        if (current == null || communication.get() != GemCommunicationState.COMMUNICATING) {
            keep(stream, function, body);
            return;
        }
        try {
            current.request(stream, function, body);
        } catch (RuntimeException e) {
            keep(stream, function, body);
        }
    }

    /**
     * 자리가 모자라면 오래된 것부터 버린다.
     *
     * <p>최근 것을 버리면 호스트가 돌아왔을 때 가장 쓸모 있는 정보를 잃는다.
     * 버린 수는 세어 둔다. 기록에 구멍이 났다는 사실 자체는 알려야 하기 때문이다.
     */
    private void keep(int stream, int function, SecsItem body){
        synchronized (spool) {
            if (spool.size() >= spoolCapacity) {
                spool.removeFirst();
                discarded.incrementAndGet();
            }
            spool.addLast(new SpooledMessage(stream, function, body));
        }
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
            case 5 -> receiveAlarmRequest(opened, request);
            case 6 -> receiveSpoolRequest(opened, request);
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

    private HsmsReply receiveAlarmRequest(HsmsSession opened, HsmsMessage request){
        // S5F3 이상 보고를 켜고 끈다
        if (request.function() != 3) {
            return reportUnrecognized(opened, request, 5);
        }
        boolean turningOn = (request.body().item(0).asBytes()[0] & 0x80) != 0;
        long alarmId = request.body().item(1).asLong(0);
        if (alarmId == 0) {
            if (turningOn) {
                enabledAlarms.addAll(alarms.keySet());
            } else {
                enabledAlarms.clear();
            }
            return ack(0);
        }
        if (!alarms.containsKey(alarmId)) {
            return ack(1);
        }
        if (turningOn) {
            enabledAlarms.add(alarmId);
        } else {
            enabledAlarms.remove(alarmId);
        }
        return ack(0);
    }

    /**
     * 쌓아 둔 것을 달라는 요청(S6F23).
     *
     * <p>응답을 먼저 돌려주고 나서 내보낸다. 받아들였다는 사실과 실제로 내보내는 일은 별개이고,
     * 쌓인 양에 따라 내보내는 데 오래 걸릴 수 있다.
     */
    private HsmsReply receiveSpoolRequest(HsmsSession opened, HsmsMessage request){
        if (request.function() != 23) {
            return reportUnrecognized(opened, request, 5);
        }
        long action = request.body().asLong(0);
        if (action == 1) {
            synchronized (spool) {
                spool.clear();
            }
            return ack(0);
        }
        if (action != 0) {
            return ack(1);
        }
        spoolOutput.execute(this::drainSpool);
        return ack(0);
    }

    /**
     * 쌓아 둔 것을 하나씩 내보낸다. 보낸 것만 자리에서 뺀다.
     *
     * <p>통째로 비우고 내보내면, 아직 가지 못한 것까지 자리에서 사라져
     * 남은 수를 물어보는 쪽이 "다 갔다"고 오해한다. 그 수를 보고 다음 판단을 하는 쪽이 있으므로
     * 자리에 남아 있는 것이 곧 아직 전하지 못한 것이어야 한다.
     *
     * <p>내보내는 도중 다시 끊기면 남은 것을 그대로 두고 물러난다.
     */
    private void drainSpool(){
        HsmsSession current = session;
        while (current != null) {
            SpooledMessage next;
            synchronized (spool) {
                next = spool.peekFirst();
            }
            if (next == null) {
                return;
            }
            try {
                current.request(next.stream(), next.function(), next.body());
            } catch (RuntimeException e) {
                return;
            }
            synchronized (spool) {
                spool.pollFirst();
            }
        }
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

    private void sleep(){
        try {
            Thread.sleep(10);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void close(){
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        spoolOutput.shutdownNow();
        disconnect();
        endpoint.close();
    }

    /** 내보내지 못해 쌓아 둔 메시지 하나. 값은 쌓을 때 이미 굳어 있다. */
    private record SpooledMessage(int stream, int function, SecsItem body) {
    }
}
