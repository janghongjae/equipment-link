package io.github.hjjang.equipmentlink.gem;

import io.github.hjjang.equipmentlink.hsms.HsmsMessage;
import io.github.hjjang.equipmentlink.hsms.HsmsPassiveEndpoint;
import io.github.hjjang.equipmentlink.hsms.HsmsReply;
import io.github.hjjang.equipmentlink.hsms.HsmsSession;
import io.github.hjjang.equipmentlink.secs2.SecsItem;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 장비 쪽 GEM 구현. 호스트가 거는 요청에 답하고 자신의 상태를 관리한다.
 *
 * <p>맡는 일은 셋이다. 통신을 확립하고, 누가 장비를 모는지(제어 상태)를 지키고,
 * 해석할 수 없는 메시지를 받으면 사유를 알린다.
 *
 * <p>제어 상태를 지키는 것이 특히 중요하다. 호스트 명령을 아무 때나 받으면
 * 현장에서 장비를 직접 조작하는 사람과 충돌한다. 그래서 ONLINE/REMOTE 가 아니면
 * 명령을 처리기까지 내리지 않고 GEM 계층에서 돌려보낸다.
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

    private HsmsReply receiveControlRequest(HsmsSession opened, HsmsMessage request){
        // S2F41 원격 명령
        if (request.function() != 41) {
            return reportUnrecognized(opened, request, 5);
        }
        return HsmsReply.of(performRemoteCommand(request.body()));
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
