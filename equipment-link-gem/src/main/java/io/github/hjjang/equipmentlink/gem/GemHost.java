package io.github.hjjang.equipmentlink.gem;

import io.github.hjjang.equipmentlink.hsms.HsmsMessage;
import io.github.hjjang.equipmentlink.hsms.HsmsReply;
import io.github.hjjang.equipmentlink.hsms.HsmsSession;
import io.github.hjjang.equipmentlink.hsms.HsmsTimers;
import io.github.hjjang.equipmentlink.secs2.SecsItem;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * 호스트 쪽 GEM 구현. 장비에 통신을 걸고, 제어권을 요청하고, 원격 명령을 보낸다.
 *
 * <p>통신 확립은 한 번 걸어 보고 끝내지 않는다. 장비가 아직 받을 준비가 되지 않았을 뿐인 경우가
 * 많아서, 거절당하면 되풀이해 거는 것이 정상 경로다.
 *
 * @author hjjang
 */
public final class GemHost implements AutoCloseable {

    private final GemIdentity identity;
    private final HsmsSession session;
    private final AtomicReference<GemCommunicationState> communication =
            new AtomicReference<>(GemCommunicationState.NOT_COMMUNICATING);

    private volatile GemIdentity equipmentIdentity;
    private volatile Consumer<GemErrorReport> errorReportListener = report -> {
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

    /** 통신 확립에서 받아 둔 장비의 신원. 확립 전에는 null 이다. */
    public GemIdentity equipmentIdentity(){
        return equipmentIdentity;
    }

    public void onErrorReport(Consumer<GemErrorReport> listener){
        this.errorReportListener = listener;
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

    private HsmsReply receive(HsmsMessage request){
        return switch (request.stream()) {
            case 1 -> receiveStatusRequest(request);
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
