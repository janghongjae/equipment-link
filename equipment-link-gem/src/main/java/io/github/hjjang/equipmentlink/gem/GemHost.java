package io.github.hjjang.equipmentlink.gem;

import io.github.hjjang.equipmentlink.hsms.HsmsMessage;
import io.github.hjjang.equipmentlink.hsms.HsmsReply;
import io.github.hjjang.equipmentlink.hsms.HsmsSession;
import io.github.hjjang.equipmentlink.hsms.HsmsState;
import io.github.hjjang.equipmentlink.hsms.HsmsTimers;
import io.github.hjjang.equipmentlink.secs2.SecsItem;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * 호스트 쪽 GEM 구현. 장비에 통신을 걸고, 제어권을 요청하고, 무엇을 보고받을지 정의한다.
 *
 * <p>통신 확립은 한 번 걸어 보고 끝내지 않는다. 장비가 아직 받을 준비가 되지 않았을 뿐인 경우가
 * 많아서, 거절당하면 되풀이해 거는 것이 정상 경로다.
 *
 * <p>보고 설정은 세 단계로 나뉜다. 어떤 값들을 묶을지(리포트 정의), 어떤 일이 일어났을 때
 * 그 묶음을 보낼지(이벤트 연결), 지금 그 이벤트를 받을지(켜고 끄기)가 각각 따로 관리된다.
 * 셋을 나눠 둔 덕에, 리포트를 다시 만들지 않고도 받는 이벤트만 바꿀 수 있다.
 *
 * @author hjjang
 */
public final class GemHost implements AutoCloseable {

    private final GemIdentity identity;
    private final HsmsSession session;
    private final AtomicReference<GemCommunicationState> communication =
            new AtomicReference<>(GemCommunicationState.NOT_COMMUNICATING);
    private final Map<Long, List<Long>> reportVariables = new ConcurrentHashMap<>();
    private final AtomicInteger dataIdSeed = new AtomicInteger(1);

    private volatile GemIdentity equipmentIdentity;
    private volatile Consumer<GemErrorReport> errorReportListener = report -> {
    };
    private volatile Consumer<GemEventReport> eventListener = event -> {
    };
    private volatile Consumer<GemAlarm> alarmListener = alarm -> {
    };

    private GemHost(String host, int port, int sessionId, HsmsTimers timers, GemIdentity identity){
        this.identity = identity;
        this.session = HsmsSession.connectWith(host, port, sessionId, timers, opened -> this::receive);
    }

    public static GemHost connect(String host, int port, int sessionId, HsmsTimers timers, GemIdentity identity){
        return new GemHost(host, port, sessionId, timers, identity);
    }

    public GemCommunicationState communicationState(){
        return communication.get();
    }

    /**
     * 지금 메시지를 주고받을 수 있는지.
     *
     * <p>연결이 서 있는 것과 통신이 성립한 것이 모두 맞아야 한다.
     * 둘 중 하나라도 어긋나면 보낸 명령이 기한까지 걸려 있다가 실패한다.
     */
    public boolean isReady(){
        return session.state() == HsmsState.SELECTED
                && communication.get() == GemCommunicationState.COMMUNICATING;
    }

    /** 통신 확립에서 받아 둔 장비의 신원. 확립 전에는 null 이다. */
    public GemIdentity equipmentIdentity(){
        return equipmentIdentity;
    }

    public void onErrorReport(Consumer<GemErrorReport> listener){
        this.errorReportListener = listener;
    }

    /** 이벤트 보고를 받을 자리. 수신 처리 차례를 지키려 한 번에 하나씩 불린다. */
    public void onEvent(Consumer<GemEventReport> listener){
        this.eventListener = listener;
    }

    /** 이상 보고를 받을 자리. */
    public void onAlarm(Consumer<GemAlarm> listener){
        this.alarmListener = listener;
    }

    /**
     * 통신 확립을 한 번 건다.
     *
     * @throws GemException 장비가 받아들이지 않은 경우
     */
    public void establishCommunication(){
        SecsItem reply = session.request(1, 13, identity.asItem());
        int accepted = reply.item(0).asBytes()[0] & 0xFF;
        if (accepted != 0) {
            throw new GemException("[GEM] 통신 확립이 받아들여지지 않았다. COMMACK=%d".formatted(accepted));
        }
        equipmentIdentity = GemIdentity.from(reply.item(1));
        communication.set(GemCommunicationState.COMMUNICATING);
    }

    /** 받아들여질 때까지 되풀이해 건다. 장비가 기동 중인 구간을 넘기기 위한 것이다. */
    public void establishCommunication(Duration within){
        long deadline = System.currentTimeMillis() + within.toMillis();
        while (true) {
            try {
                establishCommunication();
                return;
            } catch (GemException e) {
                if (System.currentTimeMillis() >= deadline) {
                    throw e;
                }
                pause();
            }
        }
    }

    /**
     * 장비를 온라인으로 올려 달라고 요청한다.
     *
     * <p>LOCAL 이 될지 REMOTE 가 될지는 장비가 정하므로 여기서 고를 수 없다.
     *
     * @return ONLACK. 0이면 수락, 1이면 허용되지 않음, 2면 이미 온라인이다.
     */
    public int requestOnline(){
        return session.request(1, 17, null).asBytes()[0] & 0xFF;
    }

    /** @return OFFLACK. 0이면 수락이다. */
    public int requestOffline(){
        return session.request(1, 15, null).asBytes()[0] & 0xFF;
    }

    /** 장비가 응답하는지 확인하고 신원을 받아 온다. */
    public GemIdentity areYouThere(){
        return GemIdentity.from(session.request(1, 1, null));
    }

    public GemCommandAck command(String command, Map<String, String> parameters){
        List<SecsItem> given = new ArrayList<>();
        parameters.forEach((name, value) ->
                given.add(SecsItem.list(SecsItem.ascii(name), SecsItem.ascii(value))));
        SecsItem reply = session.request(2, 41, SecsItem.list(SecsItem.ascii(command), SecsItem.list(given)));
        return GemCommandAck.of(reply.item(0).asBytes()[0] & 0xFF);
    }

    /**
     * 어떤 값들을 한 묶음으로 받을지 정의한다.
     *
     * <p>이 차례가 곧 보고에 실려 오는 값의 차례다. 전선 위에는 변수 번호가 오지 않으므로,
     * 호스트는 여기서 정한 내용을 들고 있어야 받은 값을 해석할 수 있다.
     */
    public void defineReport(long reportId, List<Long> variableIds){
        Map<Long, List<Long>> single = new LinkedHashMap<>();
        single.put(reportId, variableIds);
        defineReports(single);
    }

    /**
     * 여러 리포트를 한 번에 정의한다.
     *
     * <p>장비는 이 묶음을 전부 받아들이거나 전부 물린다. 절반만 반영되면 양쪽이 서로 다른
     * 설정을 들고 있게 되고, 그 뒤로 오는 보고를 호스트가 해석할 수 없다.
     */
    public void defineReports(Map<Long, List<Long>> definitions){
        List<SecsItem> requested = new ArrayList<>();
        definitions.forEach((reportId, variableIds) -> {
            List<SecsItem> given = new ArrayList<>();
            variableIds.forEach(variableId -> given.add(SecsItem.u4(variableId)));
            requested.add(SecsItem.list(SecsItem.u4(reportId), SecsItem.list(given)));
        });
        SecsItem reply = session.request(2, 33,
                SecsItem.list(SecsItem.u4(nextDataId()), SecsItem.list(requested)));
        requireAccepted(reply, "리포트 정의", "DRACK");
        definitions.forEach((reportId, variableIds) -> {
            if (variableIds.isEmpty()) {
                reportVariables.remove(reportId);
                return;
            }
            reportVariables.put(reportId, List.copyOf(variableIds));
        });
    }

    /** 정의해 둔 리포트를 모두 지운다. 그 리포트를 쓰던 이벤트 연결도 함께 사라진다. */
    public void deleteAllReports(){
        SecsItem reply = session.request(2, 33,
                SecsItem.list(SecsItem.u4(nextDataId()), SecsItem.list()));
        requireAccepted(reply, "리포트 삭제", "DRACK");
        reportVariables.clear();
    }

    /** 어떤 일이 일어났을 때 어떤 리포트를 받을지 묶는다. */
    public void linkEvent(long eventId, List<Long> reportIds){
        List<SecsItem> requested = new ArrayList<>();
        reportIds.forEach(reportId -> requested.add(SecsItem.u4(reportId)));
        SecsItem reply = session.request(2, 35, SecsItem.list(
                SecsItem.u4(nextDataId()),
                SecsItem.list(SecsItem.list(SecsItem.u4(eventId), SecsItem.list(requested)))));
        requireAccepted(reply, "이벤트 연결", "LRACK");
    }

    public void enableEvents(List<Long> eventIds){
        switchEvents(true, eventIds);
    }

    public void disableEvents(List<Long> eventIds){
        switchEvents(false, eventIds);
    }

    private void switchEvents(boolean turningOn, List<Long> eventIds){
        List<SecsItem> requested = new ArrayList<>();
        eventIds.forEach(eventId -> requested.add(SecsItem.u4(eventId)));
        SecsItem reply = session.request(2, 37,
                SecsItem.list(SecsItem.bool(turningOn), SecsItem.list(requested)));
        requireAccepted(reply, turningOn ? "이벤트 켜기" : "이벤트 끄기", "ERACK");
    }

    /**
     * 이상 보고를 켠다.
     *
     * @param alarmId 0을 주면 장비가 낼 수 있는 모든 이상이 대상이다.
     */
    public void enableAlarms(long alarmId){
        switchAlarms(true, alarmId);
    }

    public void disableAlarms(long alarmId){
        switchAlarms(false, alarmId);
    }

    private void switchAlarms(boolean turningOn, long alarmId){
        // ALED 의 최상위 비트가 켜고 끄기를 가른다.
        SecsItem reply = session.request(5, 3, SecsItem.list(
                SecsItem.binary((byte) (turningOn ? 0x80 : 0x00)), SecsItem.u4(alarmId)));
        requireAccepted(reply, turningOn ? "이상 보고 켜기" : "이상 보고 끄기", "ACKC5");
    }

    /**
     * 통신이 끊긴 동안 장비가 쌓아 둔 보고를 달라고 한다.
     *
     * <p>받아들였다는 응답이 먼저 오고, 쌓인 것은 그 뒤에 차례로 올라온다.
     * 쌓인 양에 따라 다 올라오기까지 시간이 걸린다.
     */
    public void requestSpooledData(){
        requireAccepted(session.request(6, 23, SecsItem.u1(0)), "쌓아 둔 보고 요청", "RSDA");
    }

    /** 쌓아 둔 것을 받지 않고 버리라고 한다. 오래된 보고가 쓸모없어진 경우다. */
    public void purgeSpooledData(){
        requireAccepted(session.request(6, 23, SecsItem.u1(1)), "쌓아 둔 보고 버리기", "RSDA");
    }

    /** 변수의 현재 값을 묻는다. 장비가 모르는 변수 자리에는 빈 항목이 온다. */
    public List<SecsItem> readVariables(List<Long> variableIds){
        List<SecsItem> requested = new ArrayList<>();
        variableIds.forEach(variableId -> requested.add(SecsItem.u4(variableId)));
        SecsItem reply = session.request(1, 3, SecsItem.list(requested));
        List<SecsItem> values = new ArrayList<>();
        for (int i = 0; i < reply.size(); i++) {
            values.add(reply.item(i));
        }
        return values;
    }

    /** 변수의 이름과 단위를 묻는다. 번호만으로는 그 값이 무엇인지 알 수 없기 때문이다. */
    public List<GemVariable> readVariableNames(List<Long> variableIds){
        List<SecsItem> requested = new ArrayList<>();
        variableIds.forEach(variableId -> requested.add(SecsItem.u4(variableId)));
        SecsItem reply = session.request(1, 11, SecsItem.list(requested));
        List<GemVariable> described = new ArrayList<>();
        for (int i = 0; i < reply.size(); i++) {
            SecsItem description = reply.item(i);
            described.add(GemVariable.describing(description.item(0).asLong(0),
                    description.item(1).asAscii(),
                    description.item(2).asAscii()));
        }
        return described;
    }

    private int nextDataId(){
        return dataIdSeed.getAndIncrement();
    }

    private void requireAccepted(SecsItem reply, String what, String ackName){
        int code = reply.asBytes()[0] & 0xFF;
        if (code != 0) {
            throw new GemException("[GEM] %s가 받아들여지지 않았다. %s=%d".formatted(what, ackName, code));
        }
    }

    private HsmsReply receive(HsmsMessage request){
        return switch (request.stream()) {
            case 1 -> receiveStatusRequest(request);
            case 5 -> receiveAlarmReport(request);
            case 6 -> receiveEventReport(request);
            // S9 계열은 장비가 알려 오는 해석 실패다. 응답을 요구하지 않는다.
            case 9 -> {
                errorReportListener.accept(new GemErrorReport(request.function(), request.body().asBytes()));
                yield HsmsReply.none();
            }
            default -> HsmsReply.abort();
        };
    }

    private HsmsReply receiveStatusRequest(HsmsMessage request){
        return switch (request.function()) {
            // S1F1 호스트는 신원을 싣지 않고 빈 목록으로 답한다
            case 1 -> HsmsReply.of(SecsItem.list());
            // S1F13 장비가 먼저 통신을 걸어온 경우
            case 13 -> {
                equipmentIdentity = GemIdentity.from(request.body());
                communication.set(GemCommunicationState.COMMUNICATING);
                yield HsmsReply.of(SecsItem.list(SecsItem.binary((byte) 0), identity.asItem()));
            }
            default -> HsmsReply.abort();
        };
    }

    private HsmsReply receiveAlarmReport(HsmsMessage request){
        // S5F1 이상 보고
        if (request.function() != 1) {
            return HsmsReply.abort();
        }
        boolean raised = (request.body().item(0).asBytes()[0] & 0x80) != 0;
        alarmListener.accept(new GemAlarm(request.body().item(1).asLong(0),
                request.body().item(2).asAscii(), raised));
        return HsmsReply.of(SecsItem.binary((byte) 0));
    }

    private HsmsReply receiveEventReport(HsmsMessage request){
        // S6F11 이벤트 보고
        if (request.function() != 11) {
            return HsmsReply.abort();
        }
        eventListener.accept(toEventReport(request.body()));
        return HsmsReply.of(SecsItem.binary((byte) 0));
    }

    /** 받은 값의 차례를 호스트가 정의해 둔 변수 차례와 맞춰 풀어낸다. */
    private GemEventReport toEventReport(SecsItem body){
        long eventId = body.item(1).asLong(0);
        SecsItem bundles = body.item(2);
        Map<Long, List<SecsItem>> received = new LinkedHashMap<>();
        Map<Long, SecsItem> resolved = new LinkedHashMap<>();
        for (int i = 0; i < bundles.size(); i++) {
            SecsItem bundle = bundles.item(i);
            long reportId = bundle.item(0).asLong(0);
            SecsItem given = bundle.item(1);
            List<SecsItem> values = new ArrayList<>();
            for (int v = 0; v < given.size(); v++) {
                values.add(given.item(v));
            }
            received.put(reportId, values);
            List<Long> variableIds = reportVariables.getOrDefault(reportId, List.of());
            for (int v = 0; v < variableIds.size() && v < values.size(); v++) {
                resolved.put(variableIds.get(v), values.get(v));
            }
        }
        return new GemEventReport(eventId, received, resolved);
    }

    private void pause(){
        try {
            Thread.sleep(200);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new GemException("[GEM] 통신 확립을 기다리다 중단됐다");
        }
    }

    @Override
    public void close(){
        session.close();
    }
}
