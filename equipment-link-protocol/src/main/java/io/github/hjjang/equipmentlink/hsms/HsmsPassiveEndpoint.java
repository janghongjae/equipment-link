package io.github.hjjang.equipmentlink.hsms;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.function.Function;

/**
 * 접속을 기다리는 쪽의 진입점. 장비가 보통 이쪽을 맡는다.
 *
 * <p>HSMS-SS 는 연결 하나에 세션 하나를 전제하므로, 받은 연결을 그대로 세션으로 넘긴다.
 *
 * @author hjjang
 */
public final class HsmsPassiveEndpoint implements AutoCloseable {

    private final ServerSocket listening;
    private final int sessionId;
    private final HsmsTimers timers;

    /** @param port 0을 주면 비어 있는 포트가 배정된다. 배정된 값은 {@link #port()}로 확인한다. */
    public HsmsPassiveEndpoint(int port, int sessionId, HsmsTimers timers){
        try {
            this.listening = new ServerSocket(port);
        } catch (IOException e) {
            throw new HsmsException("[HSMS] 포트를 열지 못했다. port=%d".formatted(port), e);
        }
        this.sessionId = sessionId;
        this.timers = timers;
    }

    public int port(){
        return listening.getLocalPort();
    }

    /** 연결이 들어올 때까지 기다렸다가 세션으로 넘긴다. 상대가 Select 를 걸어오면 SELECTED 가 된다. */
    public HsmsSession accept(HsmsSessionListener listener){
        return acceptWith(session -> listener);
    }

    /** 세션을 먼저 만들고 그 세션으로 리스너를 짓는다. 리스너가 같은 연결로 메시지를 내보내야 할 때 쓴다. */
    public HsmsSession acceptWith(Function<HsmsSession, HsmsSessionListener> listenerFactory){
        try {
            Socket socket = listening.accept();
            socket.setTcpNoDelay(true);
            return HsmsSession.accepted(socket, sessionId, timers, listenerFactory);
        } catch (IOException e) {
            throw new HsmsException("[HSMS] 연결을 받지 못했다. port=%d".formatted(port()), e);
        }
    }

    @Override
    public void close(){
        try {
            listening.close();
        } catch (IOException e) {
            throw new HsmsException("[HSMS] 포트를 닫지 못했다. port=%d".formatted(port()), e);
        }
    }
}
