package com.elfmcys.yesstevemodel.core;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;

import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * 二进制协议读写工具，统一使用小端序
 * <p>
 * VarInt、VarLong、字符串、字节数组的读写模式与 Minecraft 的 FriendlyByteBuf 一致
 */
public class CoreBuffer implements AutoCloseable {
    private final ByteBuf buf;

    public CoreBuffer(byte[] data) {
        this.buf = Unpooled.wrappedBuffer(data).order(ByteOrder.LITTLE_ENDIAN);
    }

    public CoreBuffer(ByteBuf buf) {
        this.buf = buf.order(ByteOrder.LITTLE_ENDIAN);
    }

    public static CoreBuffer create() {
        return new CoreBuffer(Unpooled.buffer());
    }

    public ByteBuf raw() {
        return buf;
    }

    public int offset() {
        return buf.readerIndex();
    }

    public void offset(int offset) {
        buf.readerIndex(offset);
    }

    public byte readByte() {
        return buf.readByte();
    }

    public void writeByte(byte value) {
        buf.writeByte(value);
    }

    public float readFloat() {
        return buf.readFloat();
    }

    public void writeFloat(float value) {
        buf.writeFloat(value);
    }

    public long readDword() {
        return buf.readUnsignedInt();
    }

    public void writeDword(int value) {
        buf.writeInt(value);
    }

    public int readVarInt() {
        int value = 0;
        int position = 0;
        while (true) {
            byte currentByte = buf.readByte();
            value |= (currentByte & 0x7F) << position;
            if ((currentByte & 0x80) == 0) {
                break;
            }
            position += 7;
            if (position >= 64) {
                throw new RuntimeException("VarInt too big");
            }
        }
        return value;
    }

    public void writeVarInt(int value) {
        while ((value & -128) != 0) {
            buf.writeByte(value & 127 | 128);
            value >>>= 7;
        }
        buf.writeByte(value);
    }

    public long readVarLong() {
        long value = 0L;
        int position = 0;
        while (true) {
            byte currentByte = buf.readByte();
            value |= (long) (currentByte & 0x7F) << position;
            if ((currentByte & 0x80) == 0) {
                break;
            }
            position += 7;
            if (position >= 64) {
                throw new RuntimeException("VarLong too big");
            }
        }
        return value;
    }

    public void writeVarLong(long value) {
        while ((value & -128L) != 0L) {
            buf.writeByte((int) (value & 127L) | 128);
            value >>>= 7;
        }
        buf.writeByte((int) value);
    }

    public byte[] readByteArray() {
        int len = readVarInt();
        if (len == 0) {
            return new byte[0];
        }
        byte[] bytes = new byte[len];
        buf.readBytes(bytes);
        return bytes;
    }

    public void writeByteArray(byte[] data) {
        if (data == null || data.length == 0) {
            writeVarInt(0);
            return;
        }
        writeVarInt(data.length);
        buf.writeBytes(data);
    }

    public String readString() {
        int len = readVarInt();
        if (len == 0) {
            return "";
        }
        byte[] bytes = new byte[len];
        buf.readBytes(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    public void writeString(String s) {
        if (s == null || s.isEmpty()) {
            writeVarInt(0);
            return;
        }
        byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
        writeVarInt(bytes.length);
        buf.writeBytes(bytes);
    }

    // 通讯报文的随机填充头，长度只取低 7 位
    public void skipGarbageHeader() {
        int garbageLen = buf.readByte() & 0x7F;
        buf.skipBytes(1);
        buf.skipBytes(garbageLen);
    }

    public void writeGarbageHeader(int garbageLen, byte[] garbageData) {
        buf.writeByte(garbageLen | 0x80);
        buf.writeByte(0x00);
        buf.writeBytes(garbageData);
    }

    public void skipBytes(int n) {
        buf.skipBytes(n);
    }

    public byte[] toArray() {
        byte[] bytes = new byte[buf.readableBytes()];
        buf.readBytes(bytes);
        return bytes;
    }

    public void release() {
        if (buf.refCnt() > 0) {
            buf.release();
        }
    }

    @Override
    public void close() {
        release();
    }
}
