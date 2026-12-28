package io.github.hjjang.equipmentlink.hsms;

import io.github.hjjang.equipmentlink.secs2.SecsItem;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.time.Duration;
import java.util.Map;
import java.util.function.Function;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 연결 하나의 수명을 맡는 HSMS-SS 세션. SEMI E37의 상태 모델과 기한을 구현한다.
 *
 * <p>맡는 일은 셋이다.
 * <ul>
 *   <li>길이 접두사를 붙여 메시지를 내보내고, 들어오는 바이트를 메시지 단위로 끊어 읽는다</li>
 *   <li>Select·Linktest·Separate 같은 제어 메시지에 스스로 답해 연결을 유지한다</li>
 *   <li>SystemBytes 로 요청과 응답을 짝지어, 겹쳐 흐르는 트랜잭션이 섞이지 않게 한다</li>
 * </ul>
 *
 * <p>스레드는 셋으로 나뉜다. 수신 전용 스레드가 바이트를 읽고,
 * 들어온 요청의 처리는 별도 스레드에 넘긴다. 처리가 길어져도 수신이 막히지 않아야
 * 그 처리 안에서 다시 요청을 보내고 응답을 기다릴 수 있다.
 * 주기 작업(Linktest 와 T7 감시)은 다시 별도 스레드가 맡아, 긴 처리에 밀리지 않는다.
 *
 * @author hjjang
 */
public final class HsmsSession implements AutoCloseable {

    private static final System.Logger LOG = System.getLogger(HsmsSession.class.getName());

    private final Socket socket;
    private final DataInputStream input;
    private final DataOutputStream output;
    private final int sessionId;
    private final HsmsTimers timers;
    private HsmsSessionListener listener;

    private final Object sendLock = new Object();
    private final Map<Integer, CompletableFuture<HsmsMessage>> awaiting = new ConcurrentHashMap<>();
    private final AtomicInteger systemByteSeed = new AtomicInteger(1);
    private final AtomicReference<HsmsState> state = new AtomicReference<>(HsmsState.NOT_CONNECTED);
    private final AtomicBoolean closed = new AtomicBoolean();
    private final ExecutorService inbound;
    private final ScheduledExecutorService periodic;

    private volatile ScheduledFuture<?> selectWatch;
    private volatile ScheduledFuture<?> linktestSchedule;

    private HsmsSession(Socket socket, int sessionId, HsmsTimers timers){
        this.socket = socket;
        this.sessionId = sessionId;
        this.timers = timers;
        try {
            this.input = new DataInputStream(socket.getInputStream());
            this.output = new DataOutputStream(socket.getOutputStream());
        } catch (IOException e) {
            throw new HsmsException("[HSMS] 연결에서 스트림을 얻지 못했다", e);
        }
        this.inbound = Executors.newSingleThreadExecutor(runnable -> daemon(runnable, "hsms-inbound-" + sessionId));
        this.periodic = Executors.newSingleThreadScheduledExecutor(runnable -> daemon(runnable, "hsms-periodic-" + sessionId));
    }

    private static Thread daemon(Runnable runnable, String name){
        Thread thread = new Thread(runnable, name);
        thread.setDaemon(true);
        return thread;
    }

    /**
     * 접속하는 쪽으로 세션을 연다. 연결이 서면 곧바로 Select 를 걸어 SELECTED 까지 간다.
     *
     * @throws HsmsException 접속하지 못했거나 Select 가 거절된 경우
     */
    public static HsmsSession connect(String host, int port, int sessionId, HsmsTimers timers, HsmsSessionListener listener){
        return connectWith(host, port, sessionId, timers, session -> listener);
    }

    /**
     * 세션을 먼저 만들고 그 세션을 받아 리스너를 짓는다.
     *
     * <p>리스너가 세션을 되짚어 써야 할 때 쓴다. 상위 계층은 요청에 답하면서
     * 같은 연결로 다른 메시지를 내보내야 하는 경우가 많다.
     * 리스너를 붙인 뒤에 수신을 시작하므로, 첫 메시지를 놓치는 구간이 생기지 않는다.
     */
    public static HsmsSession connectWith(String host, int port, int sessionId, HsmsTimers timers,
                                          Function<HsmsSession, HsmsSessionListener> listenerFactory){
        Socket socket = new Socket();
        try {
            socket.connect(new InetSocketAddress(host, port), (int) timers.controlDeadline().toMillis());
            socket.setTcpNoDelay(true);
        } catch (IOException e) {
            throw new HsmsException("[HSMS] 접속하지 못했다. %s:%d".formatted(host, port), e);
        }
        HsmsSession session = new HsmsSession(socket, sessionId, timers);
        session.listener = listenerFactory.apply(session);
        session.start(false);
        try {
            session.select();
        } catch (RuntimeException e) {
            session.close();
            throw e;
        }
        return session;
    }

    /** 기다리는 쪽에서 받은 연결로 세션을 연다. 상대가 Select 를 걸어 올 때까지 T7 을 건다. */
    static HsmsSession accepted(Socket socket, int sessionId, HsmsTimers timers,
                                Function<HsmsSession, HsmsSessionListener> listenerFactory){
        HsmsSession session = new HsmsSession(socket, sessionId, timers);
        session.listener = listenerFactory.apply(session);
        session.start(true);
        return session;
    }

    private void start(boolean watchSelect){
        changeState(HsmsState.NOT_SELECTED);
        daemon(this::readLoop, "hsms-reader-" + sessionId).start();
        if (watchSelect) {
            selectWatch = periodic.schedule(this::expireSelect,
                    timers.selectDeadline().toMillis(), TimeUnit.MILLISECONDS);
        }
    }

    /** T7 만료. 연결만 맺어 놓고 Select 하지 않는 상대를 붙잡고 있지 않는다. */
    private void expireSelect(){
        if (state.get() == HsmsState.NOT_SELECTED) {
            LOG.log(System.Logger.Level.INFO, "[HSMS] Select 기한이 지나 연결을 닫는다");
            close();
        }
    }

    private void select(){
        HsmsMessage response = exchange(HsmsMessage.selectRequest(sessionId, nextSystemBytes()), timers.controlDeadline());
        if (response.type() == HsmsMessageType.REJECT_REQUEST) {
            throw new HsmsException("[HSMS] Select 가 거절됐다. reason=%d".formatted(response.rejectReason()));
        }
        if (response.controlStatus() != 0) {
            throw new HsmsException("[HSMS] Select 가 수락되지 않았다. status=%d".formatted(response.controlStatus()));
        }
        enterSelected();
    }

    private void enterSelected(){
        cancel(selectWatch);
        changeState(HsmsState.SELECTED);
        long interval = timers.linktestInterval().toMillis();
        linktestSchedule = periodic.scheduleWithFixedDelay(this::probeLink, interval, interval, TimeUnit.MILLISECONDS);
    }

    /** 유휴 구간에서 연결이 살아 있는지 확인한다. 답이 없으면 더 쓸 수 없는 연결로 본다. */
    private void probeLink(){
        if (state.get() != HsmsState.SELECTED) {
            return;
        }
        try {
            exchange(HsmsMessage.linktestRequest(nextSystemBytes()), timers.controlDeadline());
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.INFO, "[HSMS] Linktest 가 돌아오지 않아 연결을 닫는다");
            close();
        }
    }

    public HsmsState state(){
        return state.get();
    }

    public int sessionId(){
        return sessionId;
    }

    /**
     * 응답을 요구하는 요청을 보내고 기다린다.
     *
     * @throws HsmsTimeoutException 기한(T3) 안에 응답이 오지 않은 경우
     */
    public SecsItem request(int stream, int function, SecsItem body){
        requireSelected();
        HsmsMessage request = HsmsMessage.data(sessionId, stream, function, true, nextSystemBytes(), body);
        return exchange(request, timers.replyDeadline()).body();
    }

    /** 응답을 요구하지 않는 메시지를 보낸다. 보고성 메시지가 여기에 해당한다. */
    public void post(int stream, int function, SecsItem body){
        requireSelected();
        send(HsmsMessage.data(sessionId, stream, function, false, nextSystemBytes(), body));
    }

    /** 연결을 끊겠다고 통보하고 닫는다. 응답을 기다리지 않는다. */
    public void separate(){
        if (state.get() != HsmsState.NOT_CONNECTED) {
            try {
                send(HsmsMessage.separateRequest(sessionId, nextSystemBytes()));
            } catch (RuntimeException e) {
                LOG.log(System.Logger.Level.DEBUG, "[HSMS] Separate 를 보내지 못했다");
            }
        }
        close();
    }

    private void requireSelected(){
        if (state.get() != HsmsState.SELECTED) {
            throw new HsmsException("[HSMS] SELECTED 가 아니라 데이터 메시지를 보낼 수 없다. state=%s".formatted(state.get()));
        }
    }

    private int nextSystemBytes(){
        return systemByteSeed.getAndIncrement();
    }

    private HsmsMessage exchange(HsmsMessage request, Duration deadline){
        CompletableFuture<HsmsMessage> pending = new CompletableFuture<>();
        awaiting.put(request.systemBytes(), pending);
        try {
            send(request);
            HsmsMessage reply = pending.get(deadline.toMillis(), TimeUnit.MILLISECONDS);
            if (reply.type() == HsmsMessageType.DATA && reply.function() == 0) {
                throw new HsmsException("[HSMS] 상대가 트랜잭션을 중단했다. request=%s".formatted(request));
            }
            return reply;
        } catch (TimeoutException e) {
            throw new HsmsTimeoutException(
                    "[HSMS] 기한 안에 응답이 오지 않았다. request=%s, 기한=%dms".formatted(request, deadline.toMillis()));
        } catch (ExecutionException e) {
            throw new HsmsException("[HSMS] 응답을 기다리는 중 연결이 끊겼다. request=%s".formatted(request), e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new HsmsException("[HSMS] 응답을 기다리다 중단됐다. request=%s".formatted(request), e);
        } finally {
            awaiting.remove(request.systemBytes());
        }
    }

    private void send(HsmsMessage message){
        byte[] encoded = message.encode();
        try {
            synchronized (sendLock) {
                output.writeInt(encoded.length);
                output.write(encoded);
                output.flush();
            }
        } catch (IOException e) {
            throw new HsmsException("[HSMS] 메시지를 내보내지 못했다. message=%s".formatted(message), e);
        }
    }

    private void readLoop(){
        try {
            while (!closed.get()) {
                int length = input.readInt();
                if (length < 10 || length > 16777216) {
                    throw new HsmsException("[HSMS] 길이 접두사가 메시지 크기로 성립하지 않는다. length=%d".formatted(length));
                }
                // 길이를 읽은 뒤부터는 한 메시지가 끊기지 않고 들어와야 한다(T8).
                socket.setSoTimeout((int) timers.frameDeadline().toMillis());
                byte[] message = new byte[length];
                input.readFully(message);
                socket.setSoTimeout(0);
                receive(HsmsMessage.decode(message));
            }
        } catch (Exception e) {
            if (!closed.get()) {
                LOG.log(System.Logger.Level.DEBUG, "[HSMS] 수신이 끝났다. reason=" + e);
            }
        } finally {
            close();
        }
    }

    private void receive(HsmsMessage message){
        switch (message.type()) {
            case DATA -> receiveData(message);
            case SELECT_REQUEST -> receiveSelectRequest(message);
            case DESELECT_REQUEST -> {
                send(HsmsMessage.deselectResponse(message.sessionId(), message.systemBytes(), 0));
                cancel(linktestSchedule);
                changeState(HsmsState.NOT_SELECTED);
            }
            case LINKTEST_REQUEST -> send(HsmsMessage.linktestResponse(message.systemBytes()));
            case SEPARATE_REQUEST -> close();
            case SELECT_RESPONSE, DESELECT_RESPONSE, LINKTEST_RESPONSE, REJECT_REQUEST -> complete(message);
        }
    }

    private void receiveSelectRequest(HsmsMessage message){
        if (state.get() == HsmsState.SELECTED) {
            send(HsmsMessage.selectResponse(message.sessionId(), message.systemBytes(), 1));
            return;
        }
        send(HsmsMessage.selectResponse(message.sessionId(), message.systemBytes(), 0));
        enterSelected();
    }

    private void receiveData(HsmsMessage message){
        if (message.isDataResponse()) {
            complete(message);
            return;
        }
        if (state.get() != HsmsState.SELECTED) {
            send(HsmsMessage.rejectRequest(message.systemBytes(), message.function(), 4));
            return;
        }
        inbound.execute(() -> handleRequest(message));
    }

    private void handleRequest(HsmsMessage request){
        try {
            HsmsReply reply = listener.onDataMessage(request);
            if (!request.waitBit() || !reply.answered()) {
                return;
            }
            send(reply.aborted() ? request.abortReply() : request.replyWith(reply.body()));
        } catch (RuntimeException e) {
            // 처리에 실패해도 수신은 계속돼야 한다. 요청한 쪽은 기한이 지나 스스로 접는다.
            // 이미 닫힌 뒤라면 내보내지 못하는 것이 당연하므로 결함처럼 남기지 않는다.
            LOG.log(closed.get() ? System.Logger.Level.DEBUG : System.Logger.Level.WARNING,
                    "[HSMS] 요청을 처리하지 못했다. request=" + request, e);
        }
    }

    /** 기한이 지나 이미 접힌 트랜잭션의 늦은 응답은 받을 곳이 없으므로 버린다. */
    private void complete(HsmsMessage message){
        CompletableFuture<HsmsMessage> pending = awaiting.remove(message.systemBytes());
        if (pending != null) {
            pending.complete(message);
        }
    }

    private void changeState(HsmsState next){
        HsmsState previous = state.getAndSet(next);
        if (previous == next) {
            return;
        }
        try {
            listener.onStateChanged(previous, next);
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.WARNING, "[HSMS] 상태 변경 통지에서 예외가 났다", e);
        }
    }

    private void cancel(ScheduledFuture<?> schedule){
        if (schedule != null) {
            schedule.cancel(false);
        }
    }

    @Override
    public void close(){
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        cancel(selectWatch);
        cancel(linktestSchedule);
        periodic.shutdownNow();
        inbound.shutdownNow();
        awaiting.values().forEach(pending ->
                pending.completeExceptionally(new HsmsException("[HSMS] 응답을 받기 전에 연결이 닫혔다")));
        awaiting.clear();
        try {
            socket.close();
        } catch (IOException e) {
            LOG.log(System.Logger.Level.DEBUG, "[HSMS] 연결을 닫는 중 예외가 났다");
        }
        changeState(HsmsState.NOT_CONNECTED);
    }
}
