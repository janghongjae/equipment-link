package io.github.hjjang.equipmentlink.secs2;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * SECS-II 메시지 본문을 이루는 항목 하나. SEMI E5의 자기기술형 구조를 그대로 옮긴다.
 *
 * <p>항목은 자료형과 길이를 스스로 들고 다니므로, 받는 쪽이 메시지 종류를 몰라도 구조는 읽어낼 수 있다.
 * 리스트가 리스트를 품는 재귀 구조이고, 깊이에 제한이 없다.
 *
 * <pre>
 * [ 머리 1B ] [ 길이 1~3B ] [ 본문 ]
 *      │            │
 *      │            └ 리스트면 원소 개수, 그 밖에는 본문 바이트 수
 *      └ 상위 6비트 포맷 코드, 하위 2비트 길이 필드가 몇 바이트인지
 * </pre>
 *
 * <p>값은 만들 때 바이트로 굳히고 읽을 때 꺼내 쓴다.
 * 받은 바이트열을 원본 그대로 보존해야 장비가 보낸 것을 그대로 되돌려 줄 수 있다.
 *
 * @author hjjang
 */
public final class SecsItem {

    private final SecsFormat format;
    private final byte[] body;
    private final List<SecsItem> items;

    private SecsItem(SecsFormat format, byte[] body){
        this.format = format;
        this.body = body;
        this.items = null;
    }

    private SecsItem(List<SecsItem> items){
        this.format = SecsFormat.LIST;
        this.body = null;
        this.items = List.copyOf(items);
    }

    public static SecsItem list(SecsItem... items){
        return new SecsItem(Arrays.asList(items));
    }

    public static SecsItem list(List<SecsItem> items){
        return new SecsItem(items);
    }

    /**
     * A 항목을 만든다.
     *
     * <p>이름은 ASCII지만 실제로는 바이트열이다. 7비트를 넘는 값을 보내는 장비가 있어
     * 바이트가 그대로 왕복되도록 Latin-1로 다룬다.
     *
     * @throws SecsFormatException 한 바이트로 담을 수 없는 문자가 섞인 경우
     */
    public static SecsItem ascii(String text){
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) > 0xFF) {
                throw new SecsFormatException("[SECS-II] A 항목에 한 바이트로 담을 수 없는 문자가 있다. index=%d".formatted(i));
            }
        }
        return new SecsItem(SecsFormat.ASCII, text.getBytes(StandardCharsets.ISO_8859_1));
    }

    public static SecsItem binary(byte... values){
        return new SecsItem(SecsFormat.BINARY, values.clone());
    }

    public static SecsItem bool(boolean... values){
        byte[] body = new byte[values.length];
        for (int i = 0; i < values.length; i++) {
            body[i] = (byte) (values[i] ? 1 : 0);
        }
        return new SecsItem(SecsFormat.BOOLEAN, body);
    }

    public static SecsItem i1(long... values){
        return integer(SecsFormat.I1, values);
    }

    public static SecsItem i2(long... values){
        return integer(SecsFormat.I2, values);
    }

    public static SecsItem i4(long... values){
        return integer(SecsFormat.I4, values);
    }

    public static SecsItem i8(long... values){
        return integer(SecsFormat.I8, values);
    }

    public static SecsItem u1(long... values){
        return integer(SecsFormat.U1, values);
    }

    public static SecsItem u2(long... values){
        return integer(SecsFormat.U2, values);
    }

    public static SecsItem u4(long... values){
        return integer(SecsFormat.U4, values);
    }

    /** U8은 64비트를 다 쓰므로 범위를 검사하지 않고 비트열 그대로 담는다. */
    public static SecsItem u8(long... values){
        return integer(SecsFormat.U8, values);
    }

    public static SecsItem f4(double... values){
        byte[] body = new byte[values.length * 4];
        for (int i = 0; i < values.length; i++) {
            writeBigEndian(body, i * 4, 4, Float.floatToIntBits((float) values[i]) & 0xFFFFFFFFL);
        }
        return new SecsItem(SecsFormat.F4, body);
    }

    public static SecsItem f8(double... values){
        byte[] body = new byte[values.length * 8];
        for (int i = 0; i < values.length; i++) {
            writeBigEndian(body, i * 8, 8, Double.doubleToLongBits(values[i]));
        }
        return new SecsItem(SecsFormat.F8, body);
    }

    private static SecsItem integer(SecsFormat format, long[] values){
        int elementSize = format.elementSize();
        byte[] body = new byte[values.length * elementSize];
        for (int i = 0; i < values.length; i++) {
            checkRange(format, values[i]);
            writeBigEndian(body, i * elementSize, elementSize, values[i]);
        }
        return new SecsItem(format, body);
    }

    private static void checkRange(SecsFormat format, long value){
        int bits = format.elementSize() * 8;
        if (bits == 64) {
            return;
        }
        long min = format.isSignedInteger() ? -(1L << (bits - 1)) : 0L;
        long max = format.isSignedInteger() ? (1L << (bits - 1)) - 1 : (1L << bits) - 1;
        if (value < min || value > max) {
            throw new SecsFormatException(
                    "[SECS-II] %s 범위를 벗어난 값이다. value=%d, 허용=%d~%d".formatted(format.sml(), value, min, max));
        }
    }

    private static void writeBigEndian(byte[] target, int offset, int size, long value){
        for (int i = 0; i < size; i++) {
            target[offset + i] = (byte) (value >>> ((size - 1 - i) * 8));
        }
    }

    public SecsFormat format(){
        return format;
    }

    /** 항목이 담은 값의 개수. 리스트는 하위 항목 수, 그 밖에는 값의 개수다. */
    public int size(){
        return format == SecsFormat.LIST ? items.size() : body.length / format.elementSize();
    }

    public List<SecsItem> items(){
        requireList();
        return items;
    }

    public SecsItem item(int index){
        requireList();
        return items.get(index);
    }

    public String asAscii(){
        requireNotList();
        return new String(body, StandardCharsets.ISO_8859_1);
    }

    public byte[] asBytes(){
        requireNotList();
        return body.clone();
    }

    public long asLong(int index){
        if (!format.isSignedInteger() && !format.isUnsignedInteger()) {
            throw new SecsFormatException("[SECS-II] 정수형이 아닌 항목에서 정수를 꺼낼 수 없다. format=%s".formatted(format.sml()));
        }
        return rawValueAt(index);
    }

    public long[] asLongs(){
        long[] values = new long[size()];
        for (int i = 0; i < values.length; i++) {
            values[i] = asLong(i);
        }
        return values;
    }

    public double asDouble(int index){
        if (!format.isFloat()) {
            throw new SecsFormatException("[SECS-II] 실수형이 아닌 항목에서 실수를 꺼낼 수 없다. format=%s".formatted(format.sml()));
        }
        long bits = rawValueAt(index);
        return format == SecsFormat.F4 ? Float.intBitsToFloat((int) bits) : Double.longBitsToDouble(bits);
    }

    public double[] asDoubles(){
        double[] values = new double[size()];
        for (int i = 0; i < values.length; i++) {
            values[i] = asDouble(i);
        }
        return values;
    }

    public boolean[] asBooleans(){
        if (format != SecsFormat.BOOLEAN) {
            throw new SecsFormatException("[SECS-II] BOOLEAN 항목이 아니다. format=%s".formatted(format.sml()));
        }
        boolean[] values = new boolean[body.length];
        for (int i = 0; i < body.length; i++) {
            values[i] = body[i] != 0;
        }
        return values;
    }

    /** 본문에서 값 하나를 꺼낸다. 부호 있는 자료형은 최상위 비트를 부호로 확장한다. */
    private long rawValueAt(int index){
        requireNotList();
        int elementSize = format.elementSize();
        int offset = index * elementSize;
        if (offset + elementSize > body.length) {
            throw new SecsFormatException(
                    "[SECS-II] 값 범위를 벗어난 접근이다. index=%d, size=%d".formatted(index, size()));
        }
        long raw = 0;
        for (int i = 0; i < elementSize; i++) {
            raw = (raw << 8) | (body[offset + i] & 0xFF);
        }
        if (format.isSignedInteger() && elementSize < 8) {
            int unusedBits = 64 - elementSize * 8;
            raw = (raw << unusedBits) >> unusedBits;
        }
        return raw;
    }

    private void requireList(){
        if (format != SecsFormat.LIST) {
            throw new SecsFormatException("[SECS-II] 리스트가 아닌 항목이다. format=%s".formatted(format.sml()));
        }
    }

    private void requireNotList(){
        if (format == SecsFormat.LIST) {
            throw new SecsFormatException("[SECS-II] 리스트에는 본문 바이트가 없다");
        }
    }

    public byte[] encode(){
        ByteArrayOutputStream encoded = new ByteArrayOutputStream();
        writeTo(encoded);
        return encoded.toByteArray();
    }

    private void writeTo(ByteArrayOutputStream encoded){
        int length = format == SecsFormat.LIST ? items.size() : body.length;
        int lengthBytes = lengthByteCount(length);
        encoded.write((format.code() << 2) | lengthBytes);
        for (int shift = (lengthBytes - 1) * 8; shift >= 0; shift -= 8) {
            encoded.write((int) ((length >>> shift) & 0xFF));
        }
        if (format == SecsFormat.LIST) {
            for (SecsItem item : items) {
                item.writeTo(encoded);
            }
            return;
        }
        encoded.write(body, 0, body.length);
    }

    /** 길이 필드를 담는 데 필요한 최소 바이트 수. 표준이 허용하는 최대는 3바이트다. */
    private static int lengthByteCount(int length){
        if (length > 0xFFFFFF) {
            throw new SecsFormatException("[SECS-II] 길이가 3바이트를 넘는다. length=%d".formatted(length));
        }
        if (length <= 0xFF) {
            return 1;
        }
        return length <= 0xFFFF ? 2 : 3;
    }

    /**
     * 바이트열 전체를 항목 하나로 읽는다.
     *
     * @throws SecsFormatException 바이트가 남거나 모자란 경우
     */
    public static SecsItem decode(byte[] encoded){
        ByteBuffer buffer = ByteBuffer.wrap(encoded);
        SecsItem item = read(buffer);
        if (buffer.hasRemaining()) {
            throw new SecsFormatException(
                    "[SECS-II] 항목 하나를 읽고 %d바이트가 남았다".formatted(buffer.remaining()));
        }
        return item;
    }

    /**
     * 버퍼의 현재 위치에서 항목 하나를 읽고 위치를 그만큼 옮긴다.
     *
     * <p>메시지 본문은 항목이 여러 개 이어질 수 있어, 읽는 쪽이 버퍼를 들고 반복 호출한다.
     */
    public static SecsItem read(ByteBuffer buffer){
        int header = nextByte(buffer, "머리 바이트");
        int lengthBytes = header & 0x03;
        if (lengthBytes == 0) {
            throw new SecsFormatException("[SECS-II] 길이 필드가 0바이트다. header=0x%02X".formatted(header));
        }
        SecsFormat format = SecsFormat.of(header >>> 2);
        int length = 0;
        for (int i = 0; i < lengthBytes; i++) {
            length = (length << 8) | nextByte(buffer, "길이 필드");
        }
        if (format == SecsFormat.LIST) {
            // 길이가 손상된 메시지에 속아 거대한 배열을 미리 잡지 않도록 용량을 지정하지 않는다.
            List<SecsItem> children = new ArrayList<>();
            for (int i = 0; i < length; i++) {
                children.add(read(buffer));
            }
            return new SecsItem(children);
        }
        if (length % format.elementSize() != 0) {
            throw new SecsFormatException(
                    "[SECS-II] 본문 길이가 값 크기의 배수가 아니다. format=%s, length=%d, elementSize=%d"
                            .formatted(format.sml(), length, format.elementSize()));
        }
        if (buffer.remaining() < length) {
            throw new SecsFormatException(
                    "[SECS-II] 본문이 모자란다. format=%s, 필요=%d, 남음=%d"
                            .formatted(format.sml(), length, buffer.remaining()));
        }
        byte[] body = new byte[length];
        buffer.get(body);
        return new SecsItem(format, body);
    }

    private static int nextByte(ByteBuffer buffer, String what){
        if (!buffer.hasRemaining()) {
            throw new SecsFormatException("[SECS-II] %s를 읽기 전에 바이트가 끝났다".formatted(what));
        }
        return buffer.get() & 0xFF;
    }

    /** SML 표기로 뽑는다. 로그와 테스트 실패 메시지에서 구조를 눈으로 확인하기 위한 것이다. */
    @Override
    public String toString(){
        StringBuilder sml = new StringBuilder();
        appendSml(sml, 0);
        return sml.toString();
    }

    private void appendSml(StringBuilder sml, int depth){
        String indent = "  ".repeat(depth);
        sml.append(indent).append('<').append(format.sml());
        if (format == SecsFormat.LIST) {
            sml.append(" [").append(items.size()).append(']');
            for (SecsItem item : items) {
                sml.append('\n');
                item.appendSml(sml, depth + 1);
            }
            if (!items.isEmpty()) {
                sml.append('\n').append(indent);
            }
            sml.append('>');
            return;
        }
        sml.append(' ').append(valuesAsSml()).append('>');
    }

    private String valuesAsSml(){
        if (format == SecsFormat.ASCII) {
            return '"' + asAscii() + '"';
        }
        if (format == SecsFormat.BOOLEAN) {
            StringBuilder flags = new StringBuilder();
            for (boolean value : asBooleans()) {
                flags.append(flags.isEmpty() ? "" : " ").append(value ? "T" : "F");
            }
            return flags.toString();
        }
        if (format.isFloat()) {
            StringBuilder numbers = new StringBuilder();
            for (double value : asDoubles()) {
                numbers.append(numbers.isEmpty() ? "" : " ").append(value);
            }
            return numbers.toString();
        }
        if (format.isSignedInteger() || format.isUnsignedInteger()) {
            StringBuilder numbers = new StringBuilder();
            for (long value : asLongs()) {
                numbers.append(numbers.isEmpty() ? "" : " ").append(value);
            }
            return numbers.toString();
        }
        StringBuilder hex = new StringBuilder();
        for (byte value : body) {
            hex.append(hex.isEmpty() ? "" : " ").append("0x%02X".formatted(value));
        }
        return hex.toString();
    }

    @Override
    public boolean equals(Object other){
        if (this == other) {
            return true;
        }
        if (!(other instanceof SecsItem item)) {
            return false;
        }
        return format == item.format
                && Arrays.equals(body, item.body)
                && Objects.equals(items, item.items);
    }

    @Override
    public int hashCode(){
        return Objects.hash(format, Arrays.hashCode(body), items);
    }
}
