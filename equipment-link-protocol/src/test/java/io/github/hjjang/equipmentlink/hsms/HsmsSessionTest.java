package io.github.hjjang.equipmentlink.hsms;

import io.github.hjjang.equipmentlink.secs2.SecsItem;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 실제 소켓 두 개를 이어 세션의 상태 전이와 기한 처리를 확인한다.
 *
 * <p>프로토콜 구현은 혼자서는 틀린 것을 알 수 없다. 반드시 상대가 있어야 한다.
 * 여기서는 호스트와 장비를 같은 프로세스 안에 세워 마주 보게 한다.
 *
 * @author hjjang
 */
@Timeout(20)
class HsmsSessionTest {

    private final List<AutoCloseable> opened = new ArrayList<>();

    @AfterEach
    void closeAll(){
        for (int i = opened.size() - 1; i >= 0; i--) {
            try {
                opened.get(i).close();
            } catch (Exception ignored) {
                // 정리 중 실패는 시험 결과에 영향을 주지 않는다
            }
        }
        opened.clear();
    }

    /** 기한을 짧게 줄여 만료를 시험 안에서 관찰할 수 있게 한다. */
    private HsmsTimers briefTimers(){
        return new HsmsTimers(Duration.ofMillis(500),
                Duration.ofMillis(100),
                Duration.ofSeconds(2),
                Duration.ofMillis(300),
                Duration.ofSeconds(2),
                Duration.ofSeconds(30));
    }

    private <T extends AutoCloseable> T track(T closeable){
        opened.add(closeable);
        return closeable;
    }

    @Test
    @DisplayName("Select 가 성립하면 양쪽이 SELECTED 가 된다")
    void selectEstablishesBothSides() throws Exception {
        Link link = link(briefTimers(), request -> HsmsReply.none(), request -> HsmsReply.none());

        assertThat(link.host.state()).isEqualTo(HsmsState.SELECTED);
        assertThat(link.equipment.state()).isEqualTo(HsmsState.SELECTED);
    }

    @Test
    @DisplayName("이미 선택된 연결에 다시 Select 를 걸면 거절한다")
    void rejectsSecondSelect() throws Exception {
        HsmsTimers timers = briefTimers();
        HsmsPassiveEndpoint endpoint = track(new HsmsPassiveEndpoint(0, 1, timers));
        CompletableFuture<HsmsSession> accepted =
                CompletableFuture.supplyAsync(() -> endpoint.accept(request -> HsmsReply.none()));
        RawPeer raw = track(new RawPeer(new Socket("127.0.0.1", endpoint.port())));

        raw.write(HsmsMessage.selectRequest(1, 1));
        assertThat(raw.read().controlStatus()).isZero();

        raw.write(HsmsMessage.selectRequest(1, 2));
        HsmsMessage second = raw.read();

        track(accepted.get(3, TimeUnit.SECONDS));
        assertThat(second.type()).isEqualTo(HsmsMessageType.SELECT_RESPONSE);
        assertThat(second.controlStatus()).isEqualTo(1);
    }

    @Test
    @DisplayName("요청을 보내면 짝이 되는 응답을 돌려받는다")
    void requestGetsReply() throws Exception {
        Link link = link(briefTimers(),
                request -> HsmsReply.of(SecsItem.ascii(request.body().asAscii() + "-ACK")),
                request -> HsmsReply.none());

        SecsItem reply = link.host.request(1, 1, SecsItem.ascii("LOT-0001"));

        assertThat(reply.asAscii()).isEqualTo("LOT-0001-ACK");
    }

    @Test
    @DisplayName("W-bit 가 없는 메시지에는 응답을 보내지 않는다")
    void postExpectsNoReply() throws Exception {
        CountDownLatch arrived = new CountDownLatch(1);
        AtomicReference<Boolean> waited = new AtomicReference<>();
        Link link = link(briefTimers(), request -> {
            waited.set(request.waitBit());
            arrived.countDown();
            return HsmsReply.of(SecsItem.ascii("IGNORED"));
        }, request -> HsmsReply.none());

        link.host.post(6, 11, SecsItem.ascii("EVENT"));

        assertThat(arrived.await(3, TimeUnit.SECONDS)).isTrue();
        assertThat(waited.get()).isFalse();
    }

    @Test
    @DisplayName("겹쳐 흐르는 트랜잭션이 SystemBytes 로 제 짝을 찾는다")
    void concurrentTransactionsDoNotMix() throws Exception {
        Link link = link(briefTimers(),
                request -> HsmsReply.of(SecsItem.ascii("reply:" + request.body().asAscii())),
                request -> HsmsReply.none());

        List<CompletableFuture<String>> answers = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            String sent = "req-" + i;
            answers.add(CompletableFuture.supplyAsync(() -> link.host.request(1, 1, SecsItem.ascii(sent)).asAscii()));
        }

        for (int i = 0; i < answers.size(); i++) {
            assertThat(answers.get(i).get(5, TimeUnit.SECONDS)).isEqualTo("reply:req-" + i);
        }
    }

    @Test
    @DisplayName("요청을 처리하는 도중에 반대 방향으로 요청을 보낼 수 있다")
    void handlerMaySendReverseRequest() throws Exception {
        AtomicReference<HsmsSession> equipmentRef = new AtomicReference<>();
        Link link = link(briefTimers(),
                request -> HsmsReply.of(equipmentRef.get().request(1, 3, SecsItem.ascii("PING"))),
                request -> HsmsReply.of(SecsItem.ascii("PONG")));
        equipmentRef.set(link.equipment);

        SecsItem reply = link.host.request(1, 1, SecsItem.ascii("START"));

        assertThat(reply.asAscii()).isEqualTo("PONG");
    }

    @Test
    @DisplayName("응답이 기한 안에 오지 않으면 트랜잭션을 접는다")
    void replyDeadlineExpires() throws Exception {
        Link link = link(briefTimers(), request -> {
            sleep(1500);
            return HsmsReply.of(SecsItem.ascii("LATE-REPLY"));
        }, request -> HsmsReply.none());

        assertThatThrownBy(() -> link.host.request(1, 1, SecsItem.ascii("LOT-0001")))
                .isInstanceOf(HsmsTimeoutException.class)
                .hasMessageContaining("기한 안에 응답이 오지 않았다");
    }

    @Test
    @DisplayName("연결만 맺고 Select 하지 않으면 기한이 지나 닫는다")
    void selectDeadlineClosesIdleConnection() throws Exception {
        HsmsTimers timers = briefTimers();
        CountDownLatch disconnected = new CountDownLatch(1);
        HsmsSessionListener watcher = new HsmsSessionListener(){
            @Override
            public void onStateChanged(HsmsState previous, HsmsState current){
                if (current == HsmsState.NOT_CONNECTED) {
                    disconnected.countDown();
                }
            }

            @Override
            public HsmsReply onDataMessage(HsmsMessage request){
                return HsmsReply.none();
            }
        };
        HsmsPassiveEndpoint endpoint = track(new HsmsPassiveEndpoint(0, 1, timers));
        CompletableFuture<HsmsSession> accepted = CompletableFuture.supplyAsync(() -> endpoint.accept(watcher));
        track(new RawPeer(new Socket("127.0.0.1", endpoint.port())));

        track(accepted.get(3, TimeUnit.SECONDS));

        assertThat(disconnected.await(3, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    @DisplayName("Separate 를 받으면 연결을 닫는다")
    void separateClosesConnection() throws Exception {
        Link link = link(briefTimers(), request -> HsmsReply.none(), request -> HsmsReply.none());

        link.host.separate();

        assertThat(link.host.state()).isEqualTo(HsmsState.NOT_CONNECTED);
        waitUntil(() -> link.equipment.state() == HsmsState.NOT_CONNECTED);
    }

    @Test
    @DisplayName("선택되지 않은 상태로 보낸 데이터 메시지는 Reject 로 돌려보낸다")
    void rejectsDataBeforeSelect() throws Exception {
        HsmsTimers timers = briefTimers();
        HsmsPassiveEndpoint endpoint = track(new HsmsPassiveEndpoint(0, 1, timers));
        CompletableFuture<HsmsSession> accepted =
                CompletableFuture.supplyAsync(() -> endpoint.accept(request -> HsmsReply.none()));
        RawPeer raw = track(new RawPeer(new Socket("127.0.0.1", endpoint.port())));

        raw.write(HsmsMessage.data(1, 1, 1, true, 77, SecsItem.ascii("TOO-EARLY")));
        HsmsMessage rejected = raw.read();

        track(accepted.get(3, TimeUnit.SECONDS));
        assertThat(rejected.type()).isEqualTo(HsmsMessageType.REJECT_REQUEST);
        assertThat(rejected.rejectReason()).isEqualTo(4);
        assertThat(rejected.systemBytes()).isEqualTo(77);
    }

    @Test
    @DisplayName("조각나 도착한 메시지도 하나로 모아 읽는다")
    void splitFrameIsReassembled() throws Exception {
        HsmsTimers timers = briefTimers();
        CountDownLatch arrived = new CountDownLatch(1);
        AtomicReference<String> received = new AtomicReference<>();
        HsmsPassiveEndpoint endpoint = track(new HsmsPassiveEndpoint(0, 1, timers));
        CompletableFuture<HsmsSession> accepted = CompletableFuture.supplyAsync(() -> endpoint.accept(request -> {
            received.set(request.body().asAscii());
            arrived.countDown();
            return HsmsReply.none();
        }));
        RawPeer raw = track(new RawPeer(new Socket("127.0.0.1", endpoint.port())));

        raw.write(HsmsMessage.selectRequest(1, 1));
        assertThat(raw.read().controlStatus()).isZero();
        raw.writeInChunks(HsmsMessage.data(1, 1, 1, true, 2, SecsItem.ascii("SPLIT-ACROSS-PACKETS")), 4);

        track(accepted.get(3, TimeUnit.SECONDS));
        assertThat(arrived.await(3, TimeUnit.SECONDS)).isTrue();
        assertThat(received.get()).isEqualTo("SPLIT-ACROSS-PACKETS");
    }

    @Test
    @DisplayName("유휴 구간에서는 Linktest 를 주기로 보낸다")
    void linktestRepeatsWhileIdle() throws Exception {
        HsmsTimers timers = new HsmsTimers(Duration.ofMillis(500), Duration.ofMillis(100), Duration.ofSeconds(2),
                Duration.ofMillis(300), Duration.ofSeconds(2), Duration.ofMillis(150));
        ServerSocket listening = new ServerSocket(0);
        opened.add(listening::close);
        CompletableFuture<RawPeer> peer = CompletableFuture.supplyAsync(() -> {
            try {
                RawPeer raw = new RawPeer(listening.accept());
                HsmsMessage select = raw.read();
                raw.write(HsmsMessage.selectResponse(select.sessionId(), select.systemBytes(), 0));
                return raw;
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        });

        track(HsmsSession.connect("127.0.0.1", listening.getLocalPort(), 1, timers, request -> HsmsReply.none()));
        RawPeer raw = track(peer.get(3, TimeUnit.SECONDS));

        HsmsMessage first = raw.read();
        raw.write(HsmsMessage.linktestResponse(first.systemBytes()));
        HsmsMessage second = raw.read();

        assertThat(first.type()).isEqualTo(HsmsMessageType.LINKTEST_REQUEST);
        assertThat(second.type()).isEqualTo(HsmsMessageType.LINKTEST_REQUEST);
        assertThat(second.systemBytes()).isNotEqualTo(first.systemBytes());
    }

    @Test
    @DisplayName("상대가 Function 0 으로 중단하면 기한을 기다리지 않고 끝난다")
    void abortedTransactionFailsImmediately() throws Exception {
        Link link = link(briefTimers(), request -> HsmsReply.abort(), request -> HsmsReply.none());

        long startedAt = System.currentTimeMillis();
        assertThatThrownBy(() -> link.host.request(1, 1, SecsItem.ascii("LOT-0001")))
                .isInstanceOf(HsmsException.class)
                .hasMessageContaining("트랜잭션을 중단했다");

        assertThat(System.currentTimeMillis() - startedAt).isLessThan(400);
    }

    @Test
    @DisplayName("답하지 않기로 하면 요청한 쪽이 기한까지 기다린다")
    void silentReplyLeavesRequesterWaiting() throws Exception {
        Link link = link(briefTimers(), request -> HsmsReply.none(), request -> HsmsReply.none());

        assertThatThrownBy(() -> link.host.request(1, 1, SecsItem.ascii("LOT-0001")))
                .isInstanceOf(HsmsTimeoutException.class);
    }

    @Test
    @DisplayName("닫힌 세션으로는 데이터 메시지를 보낼 수 없다")
    void closedSessionRefusesData() throws Exception {
        Link link = link(briefTimers(), request -> HsmsReply.none(), request -> HsmsReply.none());

        link.host.close();

        assertThatThrownBy(() -> link.host.request(1, 1, SecsItem.ascii("LOT-0001")))
                .isInstanceOf(HsmsException.class)
                .hasMessageContaining("SELECTED 가 아니라");
    }

    private Link link(HsmsTimers timers, HsmsSessionListener equipmentListener, HsmsSessionListener hostListener)
            throws Exception {
        HsmsPassiveEndpoint endpoint = track(new HsmsPassiveEndpoint(0, 1, timers));
        CompletableFuture<HsmsSession> accepted =
                CompletableFuture.supplyAsync(() -> endpoint.accept(equipmentListener));
        HsmsSession host = track(HsmsSession.connect("127.0.0.1", endpoint.port(), 1, timers, hostListener));
        return new Link(host, track(accepted.get(3, TimeUnit.SECONDS)));
    }

    private void waitUntil(java.util.function.BooleanSupplier condition) {
        long deadline = System.currentTimeMillis() + 3000;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            sleep(20);
        }
        throw new AssertionError("기한 안에 조건이 성립하지 않았다");
    }

    private static void sleep(long millis){
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private record Link(HsmsSession host, HsmsSession equipment) {
    }

    /** 세션 구현을 거치지 않고 바이트를 직접 주고받는 상대. 조각난 전송과 비정상 순서를 만들어 내는 데 쓴다. */
    private static final class RawPeer implements AutoCloseable {

        private final Socket socket;
        private final DataInputStream input;
        private final DataOutputStream output;

        RawPeer(Socket socket) throws IOException {
            this.socket = socket;
            this.socket.setTcpNoDelay(true);
            this.input = new DataInputStream(socket.getInputStream());
            this.output = new DataOutputStream(socket.getOutputStream());
        }

        HsmsMessage read() throws IOException {
            byte[] message = new byte[input.readInt()];
            input.readFully(message);
            return HsmsMessage.decode(message);
        }

        void write(HsmsMessage message) throws IOException {
            byte[] encoded = message.encode();
            output.writeInt(encoded.length);
            output.write(encoded);
            output.flush();
        }

        void writeInChunks(HsmsMessage message, int firstChunk) throws IOException {
            byte[] encoded = message.encode();
            output.writeInt(encoded.length);
            output.flush();
            sleep(60);
            output.write(encoded, 0, firstChunk);
            output.flush();
            sleep(60);
            output.write(encoded, firstChunk, encoded.length - firstChunk);
            output.flush();
        }

        @Override
        public void close() throws IOException {
            socket.close();
        }
    }
}
