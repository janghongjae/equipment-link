package io.github.hjjang.equipmentlink.hsms;

import io.github.hjjang.equipmentlink.secs2.SecsItem;

import java.nio.ByteBuffer;
import java.util.Objects;

/**
 * HSMS 메시지 하나. 머리 10바이트와 선택적인 SECS-II 본문으로 이루어진다.
 *
 * <pre>
 * [ SessionID 2B ] [ Byte2 1B ] [ Byte3 1B ] [ PType 1B ] [ SType 1B ] [ SystemBytes 4B ] [ 본문 ]
 * </pre>
 *
 * <p>Byte2·Byte3은 메시지 성격에 따라 뜻이 달라진다.
 * 데이터 메시지에서는 W-bit·Stream·Function 이고, Select 응답에서는 처리 결과,
 * Reject 에서는 거절한 대상과 사유다. 그래서 두 바이트를 해석하지 않고 그대로 들고 다니며,
 * 꺼내 쓰는 쪽에서 성격에 맞는 접근자를 고른다.
 *
 * <p>SystemBytes 는 요청과 응답을 짝지어 주는 유일한 수단이다.
 * 같은 연결 위로 여러 트랜잭션이 겹쳐 흐르므로, 이 값이 겹치면 응답이 엉뚱한 요청에게 간다.
 *
 * @author hjjang
 */
public final class HsmsMessage {

    private final int sessionId;
    private final int byte2;
    private final int byte3;
    private final HsmsMessageType type;
    private final int systemBytes;
    private final SecsItem body;

    private HsmsMessage(int sessionId, int byte2, int byte3, HsmsMessageType type, int systemBytes, SecsItem body){
        this.sessionId = sessionId;
        this.byte2 = byte2;
        this.byte3 = byte3;
        this.type = type;
        this.systemBytes = systemBytes;
        this.body = body;
    }

    /**
     * SECS-II 본문을 싣는 데이터 메시지를 만든다.
     *
     * @param waitBit 응답을 요구하는지. 세워 두면 상대는 반드시 짝이 되는 함수로 답해야 한다.
     * @param body    본문이 없는 메시지면 null
     */
    public static HsmsMessage data(int sessionId, int stream, int function, boolean waitBit, int systemBytes, SecsItem body){
        if (stream < 0 || stream > 127) {
            throw new HsmsException("[HSMS] Stream 은 7비트에 담겨야 한다. stream=%d".formatted(stream));
        }
        if (function < 0 || function > 255) {
            throw new HsmsException("[HSMS] Function 이 한 바이트를 넘는다. function=%d".formatted(function));
        }
        return new HsmsMessage(sessionId, (waitBit ? 0x80 : 0x00) | stream, function, HsmsMessageType.DATA, systemBytes, body);
    }

    public static HsmsMessage selectRequest(int sessionId, int systemBytes){
        return new HsmsMessage(sessionId, 0, 0, HsmsMessageType.SELECT_REQUEST, systemBytes, null);
    }

    /** @param status 0이면 수락, 1이면 이미 선택됨, 2면 준비되지 않음 */
    public static HsmsMessage selectResponse(int sessionId, int systemBytes, int status){
        return new HsmsMessage(sessionId, 0, status, HsmsMessageType.SELECT_RESPONSE, systemBytes, null);
    }

    public static HsmsMessage deselectRequest(int sessionId, int systemBytes){
        return new HsmsMessage(sessionId, 0, 0, HsmsMessageType.DESELECT_REQUEST, systemBytes, null);
    }

    public static HsmsMessage deselectResponse(int sessionId, int systemBytes, int status){
        return new HsmsMessage(sessionId, 0, status, HsmsMessageType.DESELECT_RESPONSE, systemBytes, null);
    }

    /** Linktest 와 Reject 는 특정 세션에 속하지 않아 세션 ID 자리에 0xFFFF 를 둔다. */
    public static HsmsMessage linktestRequest(int systemBytes){
        return new HsmsMessage(0xFFFF, 0, 0, HsmsMessageType.LINKTEST_REQUEST, systemBytes, null);
    }

    public static HsmsMessage linktestResponse(int systemBytes){
        return new HsmsMessage(0xFFFF, 0, 0, HsmsMessageType.LINKTEST_RESPONSE, systemBytes, null);
    }

    public static HsmsMessage separateRequest(int sessionId, int systemBytes){
        return new HsmsMessage(sessionId, 0, 0, HsmsMessageType.SEPARATE_REQUEST, systemBytes, null);
    }

    /**
     * 해석할 수 없는 메시지를 돌려보낸다.
     *
     * @param rejected 거절한 메시지의 SType 또는 Function
     * @param reason   1=SType 미지원, 2=PType 미지원, 3=열리지 않은 트랜잭션, 4=선택되지 않은 상태
     */
    public static HsmsMessage rejectRequest(int systemBytes, int rejected, int reason){
        return new HsmsMessage(0xFFFF, rejected, reason, HsmsMessageType.REJECT_REQUEST, systemBytes, null);
    }

    public int sessionId(){
        return sessionId;
    }

    public HsmsMessageType type(){
        return type;
    }

    public int systemBytes(){
        return systemBytes;
    }

    public SecsItem body(){
        return body;
    }

    public int stream(){
        requireData();
        return byte2 & 0x7F;
    }

    public int function(){
        requireData();
        return byte3;
    }

    /** 응답을 요구하는 메시지인지. 데이터 메시지의 Byte2 최상위 비트다. */
    public boolean waitBit(){
        requireData();
        return (byte2 & 0x80) != 0;
    }

    /** 함수 번호가 짝수면 응답이다. SECS-II는 홀수를 요청, 짝수를 그 짝으로 쓴다. */
    public boolean isDataResponse(){
        return type == HsmsMessageType.DATA && byte3 % 2 == 0;
    }

    /** Select·Deselect 응답이 실어 오는 처리 결과. 0이 수락이다. */
    public int controlStatus(){
        if (type != HsmsMessageType.SELECT_RESPONSE && type != HsmsMessageType.DESELECT_RESPONSE) {
            throw new HsmsException("[HSMS] 제어 응답이 아니다. type=%s".formatted(type));
        }
        return byte3;
    }

    public int rejectReason(){
        if (type != HsmsMessageType.REJECT_REQUEST) {
            throw new HsmsException("[HSMS] Reject 메시지가 아니다. type=%s".formatted(type));
        }
        return byte3;
    }

    /**
     * 이 요청에 대한 응답 메시지를 만든다.
     *
     * <p>함수 번호를 하나 올려 짝을 맞추고, SystemBytes 를 그대로 물려 요청과 이어 붙인다.
     * 응답은 다시 응답을 요구하지 않으므로 W-bit 를 세우지 않는다.
     */
    public HsmsMessage replyWith(SecsItem replyBody){
        requireData();
        return data(sessionId, stream(), function() + 1, false, systemBytes, replyBody);
    }

    /**
     * 트랜잭션을 중단하는 응답을 만든다.
     *
     * <p>Function 0 은 "이 요청은 해석했지만 짝이 되는 응답을 줄 수 없다"는 뜻이다.
     * 상대를 기한이 다 찰 때까지 붙잡아 두지 않으려고 쓴다.
     */
    public HsmsMessage abortReply(){
        requireData();
        return data(sessionId, stream(), 0, false, systemBytes, null);
    }

    private void requireData(){
        if (type != HsmsMessageType.DATA) {
            throw new HsmsException("[HSMS] 데이터 메시지가 아니다. type=%s".formatted(type));
        }
    }

    /** 길이 접두사를 뺀 메시지 본체. 앞의 4바이트 길이는 보내는 쪽이 붙인다. */
    public byte[] encode(){
        byte[] encodedBody = body == null ? new byte[0] : body.encode();
        ByteBuffer buffer = ByteBuffer.allocate(10 + encodedBody.length);
        buffer.putShort((short) sessionId);
        buffer.put((byte) byte2);
        buffer.put((byte) byte3);
        buffer.put((byte) 0);
        buffer.put((byte) type.code());
        buffer.putInt(systemBytes);
        buffer.put(encodedBody);
        return buffer.array();
    }

    /**
     * 길이 접두사를 뺀 메시지 본체를 읽는다.
     *
     * @throws HsmsException 머리가 모자라거나, 쓰지 않는 PType 이거나, 제어 메시지에 본문이 붙은 경우
     */
    public static HsmsMessage decode(byte[] message){
        if (message.length < 10) {
            throw new HsmsException("[HSMS] 머리 10바이트에 못 미친다. length=%d".formatted(message.length));
        }
        ByteBuffer buffer = ByteBuffer.wrap(message);
        int sessionId = buffer.getShort() & 0xFFFF;
        int byte2 = buffer.get() & 0xFF;
        int byte3 = buffer.get() & 0xFF;
        int pType = buffer.get() & 0xFF;
        int sType = buffer.get() & 0xFF;
        int systemBytes = buffer.getInt();
        if (pType != 0) {
            throw new HsmsException("[HSMS] SECS-II 가 아닌 PType 이다. pType=%d".formatted(pType));
        }
        HsmsMessageType type = HsmsMessageType.of(sType);
        int bodyLength = message.length - 10;
        if (type.isControl() && bodyLength > 0) {
            throw new HsmsException("[HSMS] 제어 메시지에 본문이 붙었다. type=%s, bodyLength=%d".formatted(type, bodyLength));
        }
        SecsItem decodedBody = null;
        if (bodyLength > 0) {
            byte[] encodedBody = new byte[bodyLength];
            buffer.get(encodedBody);
            decodedBody = SecsItem.decode(encodedBody);
        }
        return new HsmsMessage(sessionId, byte2, byte3, type, systemBytes, decodedBody);
    }

    @Override
    public String toString(){
        if (type != HsmsMessageType.DATA) {
            return "%s(system=%d)".formatted(type, systemBytes);
        }
        return "S%dF%d%s(system=%d)".formatted(stream(), function(), waitBit() ? " W" : "", systemBytes);
    }

    @Override
    public boolean equals(Object other){
        if (this == other) {
            return true;
        }
        if (!(other instanceof HsmsMessage message)) {
            return false;
        }
        return sessionId == message.sessionId
                && byte2 == message.byte2
                && byte3 == message.byte3
                && type == message.type
                && systemBytes == message.systemBytes
                && Objects.equals(body, message.body);
    }

    @Override
    public int hashCode(){
        return Objects.hash(sessionId, byte2, byte3, type, systemBytes, body);
    }
}
