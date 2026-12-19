package com.elfmcys.yesstevemodel.core;

import com.elfmcys.yesstevemodel.lib.chacha20.XChaCha20;
import com.elfmcys.yesstevemodel.lib.cityhash.CityHash;
import com.elfmcys.yesstevemodel.lib.mt19937.MT19937;
import com.elfmcys.yesstevemodel.lib.zstd.ZstdUtil;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;

/**
 * 模型文件、缓存与同步报文的加密链
 * <p>
 * 解密链：魔改 XChaCha20 → MT19937 流密钥异或 → 随机填充 → 魔改 Zstd
 */
public final class CoreCrypt {
    // 报文校验
    public static final long SEED_PACKET_VERIFICATION = 0xEE6FA63D570BD77BL;
    // MT19937 种子派生
    public static final long SEED_KEY_DERIVATION = 0xD017CBBA7B5D3581L;
    // 模型文件完整性校验
    public static final long SEED_FILE_VERIFICATION = 0x9E5599DB80C67C29L;
    // 模型文件 XChaCha20 链式参数派生
    public static final long SEED_RES_VERIFICATION = 0xA62B1A2C43842BC3L;
    // 缓存 XChaCha20 链式参数派生
    public static final long SEED_CACHE_DECRYPTION = 0xD1C3D1D13A99752BL;
    // 缓存完整性校验
    public static final long SEED_CACHE_VERIFICATION = 0xF346451E53A22261L;

    // 同步握手的内置引导密钥
    public static final byte[] BOOTSTRAP_KEY = {
            0x0F, (byte) 0xC7, 0x7E, (byte) 0xF3, (byte) 0xF4, (byte) 0xB8, 0x35, 0x3A, (byte) 0xA2, (byte) 0xBA, 0x7F, (byte) 0xD3, 0x17, 0x79, 0x46, (byte) 0x8E,
            0x65, 0x42, (byte) 0xD0, (byte) 0x98, (byte) 0x8A, (byte) 0x9B, (byte) 0xB0, 0x19, (byte) 0x80, 0x4F, (byte) 0x81, 0x56, 0x36, 0x6A, 0x12, (byte) 0x62,
            (byte) 0xBE, 0x0E, (byte) 0xE5, (byte) 0xAD, 0x47, 0x01, (byte) 0xD4, 0x5E, (byte) 0xE4, (byte) 0xEB, (byte) 0xFB, 0x36, (byte) 0xCB, 0x47, 0x42, (byte) 0x98,
            (byte) 0xF9, (byte) 0xE5, 0x7A, 0x5C, 0x3C, (byte) 0xDB, 0x2C, 0x76
    };

    private static final SecureRandom RANDOM = new SecureRandom();

    public record EncryptedPacket(byte[] data, byte[] nextKey) {
    }

    public record CachePayload(byte[] data, int formatVersion) {
    }

    /**
     * 由模型 sha256 派生出缓存文件名与校验用的两个哈希值
     */
    public static long[] calculateModelHashes(String modelHash, byte[] serverKey) {
        byte[] data = modelHash.getBytes(StandardCharsets.UTF_8);
        byte[] xored = mt19937Xor(data, serverKey, SEED_KEY_DERIVATION);
        long hash1 = CityHash.hash64WithSeed(xored, SEED_CACHE_VERIFICATION);
        long hash2 = CityHash.hash64WithSeed(xored, SEED_CACHE_DECRYPTION);
        return new long[]{hash1, hash2};
    }

    public static byte[] encryptServerCache(byte[] clearText, byte[] serverKey, long hash1, long hash2) throws IOException {
        return encryptServerCache(clearText, 0, clearText.length, serverKey, hash1, hash2);
    }

    public static byte[] encryptServerCache(byte[] clearText, int clearOffset, int clearLength, byte[] serverKey, long hash1, long hash2) throws IOException {
        byte[] zstdData = obfuscateZstd(ZstdUtil.compress(clearText, clearOffset, clearLength, 3));
        byte[] payloadToEncrypt = padRandom(zstdData);

        byte[] chachaKey = Arrays.copyOfRange(serverKey, 0, 32);
        byte[] chachaIv = Arrays.copyOfRange(serverKey, 32, 56);
        mt19937XorInPlace(payloadToEncrypt, serverKey, SEED_KEY_DERIVATION);
        byte[] encryptedPayload = chachaCrypt(true, payloadToEncrypt, 0, payloadToEncrypt.length, chachaKey, chachaIv, SEED_CACHE_DECRYPTION);

        try (CoreBuffer header = CoreBuffer.create()) {
            header.writeVarInt(1);
            header.writeVarInt(0);
            header.writeVarInt(0);
            header.writeVarInt(0);
            header.writeVarInt(32);
            header.writeVarInt(0);
            header.writeVarInt(0);
            header.writeVarInt(0);
            header.writeVarInt(0);

            byte[] headerBytes = header.toArray();
            int finalPayloadLen = headerBytes.length + encryptedPayload.length;
            ByteBuffer finalBuf = ByteBuffer.allocate(finalPayloadLen + 8).order(ByteOrder.LITTLE_ENDIAN);
            finalBuf.put(headerBytes);
            finalBuf.put(encryptedPayload);

            long calculatedHash = CityHash.hash64WithSeed(finalBuf.array(), 0, finalPayloadLen, SEED_CACHE_VERIFICATION);
            finalBuf.putLong(calculatedHash ^ hash1 ^ hash2);
            return finalBuf.array();
        }
    }

    public static boolean verifyServerCache(byte[] cacheData, long hash1, long hash2) {
        if (cacheData.length < 8) {
            return false;
        }
        int payloadEnd = cacheData.length - 8;
        long fileSignature = ByteBuffer.wrap(cacheData, payloadEnd, 8).order(ByteOrder.LITTLE_ENDIAN).getLong();
        long calculatedHash = CityHash.hash64WithSeed(cacheData, 0, payloadEnd, SEED_CACHE_VERIFICATION);
        return fileSignature == (calculatedHash ^ hash1 ^ hash2);
    }

    /**
     * 解密 V3 加密的 .ysm 模型文件
     */
    public static byte[] decryptYsmFile(byte[] fileData) throws IOException {
        if (fileData.length < 8 + 24 + 32 + 8) {
            throw new IOException("Invalid YSM file: File too short.");
        }

        int headerLength = 0;
        while (headerLength < fileData.length && fileData[headerLength] != 0x00) {
            headerLength++;
        }

        int tailOffset = fileData.length - 64;
        byte[] key = Arrays.copyOfRange(fileData, tailOffset, tailOffset + 32);
        byte[] iv = Arrays.copyOfRange(fileData, tailOffset + 32, tailOffset + 56);
        long fileHash = ByteBuffer.wrap(fileData, tailOffset + 56, 8).order(ByteOrder.LITTLE_ENDIAN).getLong();

        long calculatedHash = CityHash.hash64WithSeed(fileData, 0, fileData.length - 8, SEED_FILE_VERIFICATION);
        if (calculatedHash != fileHash) {
            throw new IOException("Corrupted YSM file: File hash mismatch.");
        }

        int dataOffset = headerLength + 1;
        int crypto = ByteBuffer.wrap(fileData, dataOffset, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
        if (crypto != 3) {
            throw new IOException("Invalid YSM file: Crypto version is not 3.");
        }
        dataOffset += 4;

        byte[] decrypted = chachaCrypt(false, fileData, dataOffset, tailOffset - dataOffset, key, iv, SEED_RES_VERIFICATION);
        mt19937XorInPlace(decrypted, joinKeyIv(key, iv), SEED_KEY_DERIVATION);
        return unpadAndDecompress(decrypted, 0, decrypted.length);
    }

    /**
     * 将明文模型数据打包为 V3 加密的 .ysm 文件
     */
    public static byte[] encryptYsmFile(byte[] rawClearText) throws IOException {
        byte[] key = new byte[32];
        byte[] iv = new byte[24];
        RANDOM.nextBytes(key);
        RANDOM.nextBytes(iv);

        byte[] payloadToEncrypt = padRandom(obfuscateZstd(ZstdUtil.compress(rawClearText, 0, rawClearText.length, 3)));
        mt19937XorInPlace(payloadToEncrypt, joinKeyIv(key, iv), SEED_KEY_DERIVATION);
        byte[] encryptedData = chachaCrypt(true, payloadToEncrypt, 0, payloadToEncrypt.length, key, iv, SEED_RES_VERIFICATION);

        // 文本头仅作展示用途，不参与解密，留空即可
        byte[] headerPrefix = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF, 0x59, 0x53, 0x47, 0x50};

        int totalSizeWithoutHash = headerPrefix.length + 1 + 4 + encryptedData.length + 56;
        ByteBuffer fileBuf = ByteBuffer.allocate(totalSizeWithoutHash + 8).order(ByteOrder.LITTLE_ENDIAN);
        fileBuf.put(headerPrefix);
        fileBuf.put((byte) 0x00);
        fileBuf.putInt(3);
        fileBuf.put(encryptedData);
        fileBuf.put(key);
        fileBuf.put(iv);

        long fileHash = CityHash.hash64WithSeed(fileBuf.array(), 0, totalSizeWithoutHash, SEED_FILE_VERIFICATION);
        fileBuf.putLong(fileHash);
        return fileBuf.array();
    }

    /**
     * 解密同步报文，固定 30 轮，无链式更新
     */
    public static byte[] decryptPacket(byte[] packet, byte[] keyIv) throws IOException {
        if (packet.length <= 11) {
            throw new IOException("Packet too short!");
        }

        int payloadLen = packet.length - 8;
        long packetHash = ByteBuffer.wrap(packet, payloadLen, 8).order(ByteOrder.LITTLE_ENDIAN).getLong();
        long calculatedHash = CityHash.hash64WithSeed(packet, 0, payloadLen, SEED_PACKET_VERIFICATION);
        if (calculatedHash != packetHash) {
            throw new IOException("Corrupted packet: Packet hash mismatch.");
        }

        byte[] xoredData = mt19937Xor(packet, 0, payloadLen, keyIv, SEED_KEY_DERIVATION);
        byte[] chachaKey = Arrays.copyOfRange(keyIv, 0, 32);
        byte[] chachaIv = Arrays.copyOfRange(keyIv, 32, 56);
        XChaCha20 chacha = new XChaCha20(chachaKey, chachaIv, 30);
        chacha.processBytes(xoredData, 0, xoredData, 0, xoredData.length);
        return xoredData;
    }

    /**
     * 加密同步报文，appendNextKey 时在报文末尾附加 56 字节的轮换密钥
     */
    public static EncryptedPacket encryptPacket(byte[] payload, byte[] keyIv, boolean appendNextKey) {
        byte[] fullPlaintext;
        byte[] nextKeyIv = null;

        if (appendNextKey) {
            nextKeyIv = new byte[56];
            RANDOM.nextBytes(nextKeyIv);
            fullPlaintext = new byte[payload.length + 56];
            System.arraycopy(payload, 0, fullPlaintext, 0, payload.length);
            System.arraycopy(nextKeyIv, 0, fullPlaintext, payload.length, 56);
        } else {
            fullPlaintext = payload;
        }

        byte[] key = Arrays.copyOfRange(keyIv, 0, 32);
        byte[] iv = Arrays.copyOfRange(keyIv, 32, 56);
        byte[] encrypted = new XChaCha20(key, iv, 30).processBytes(fullPlaintext, 0, fullPlaintext.length);
        byte[] xored = mt19937Xor(encrypted, keyIv, SEED_KEY_DERIVATION);

        long hash = CityHash.hash64WithSeed(xored, SEED_PACKET_VERIFICATION);
        ByteBuffer finalPacket = ByteBuffer.allocate(xored.length + 8).order(ByteOrder.LITTLE_ENDIAN);
        finalPacket.put(xored);
        finalPacket.putLong(hash);
        return new EncryptedPacket(finalPacket.array(), nextKeyIv);
    }

    /**
     * 将服务端下发的缓存数据转置为客户端本地缓存
     */
    public static byte[] transcodeServerToClientCache(byte[] serverData, byte[] serverKey, byte[] clientKey, long hash1, long hash2) throws IOException {
        try (CoreBuffer buf = new CoreBuffer(serverData)) {
            int headerStart = buf.offset();
            if (buf.readVarInt() != 1) {
                throw new IOException("Invalid YSM cache format");
            }
            buf.readVarInt();
            buf.readVarInt();
            buf.readVarInt();
            buf.readVarInt();
            buf.readVarInt();
            buf.readVarInt();
            buf.readVarInt();
            buf.readVarInt();
            int headerEnd = buf.offset();
            int payloadEnd = serverData.length - 8;
            if (payloadEnd <= headerEnd) {
                throw new IOException("Invalid server payload size!");
            }
            int headerLen = headerEnd - headerStart;

            byte[] chachaKeyS = Arrays.copyOfRange(serverKey, 0, 32);
            byte[] chachaIvS = Arrays.copyOfRange(serverKey, 32, 56);
            byte[] plainText = chachaCrypt(false, serverData, headerEnd, payloadEnd - headerEnd, chachaKeyS, chachaIvS, SEED_CACHE_DECRYPTION);
            mt19937XorInPlace(plainText, serverKey, SEED_KEY_DERIVATION);

            byte[] chachaKeyC = Arrays.copyOfRange(clientKey, 0, 32);
            byte[] chachaIvC = Arrays.copyOfRange(clientKey, 32, 56);
            mt19937XorInPlace(plainText, clientKey, SEED_KEY_DERIVATION);
            byte[] clientEncryptedPayload = chachaCrypt(true, plainText, 0, plainText.length, chachaKeyC, chachaIvC, SEED_CACHE_DECRYPTION);

            int finalPayloadLen = headerLen + clientEncryptedPayload.length;
            ByteBuffer finalBuf = ByteBuffer.allocate(finalPayloadLen + 8).order(ByteOrder.LITTLE_ENDIAN);
            finalBuf.put(serverData, headerStart, headerLen);
            finalBuf.put(clientEncryptedPayload);

            long calculatedHash = CityHash.hash64WithSeed(finalBuf.array(), 0, finalPayloadLen, SEED_CACHE_VERIFICATION);
            finalBuf.putLong(calculatedHash ^ hash1 ^ hash2);
            return finalBuf.array();
        }
    }

    /**
     * 读取缓存文件（服务端与客户端缓存结构一致，仅密钥不同）
     */
    public static CachePayload readCache(byte[] cacheFileData, byte[] key) throws IOException {
        return readCacheInPlace(cacheFileData.clone(), key);
    }

    public static CachePayload readCacheInPlace(byte[] cacheFileData, byte[] key) throws IOException {
        try (CoreBuffer buf = new CoreBuffer(cacheFileData)) {
            buf.readVarInt();
            buf.readVarInt();
            buf.readVarInt();
            buf.readVarInt();
            int format = buf.readVarInt();
            buf.readVarInt();
            buf.readVarInt();
            buf.readVarInt();
            buf.readVarInt();
            int headerEnd = buf.offset();

            int payloadEnd = cacheFileData.length - 8;
            if (payloadEnd <= headerEnd) {
                throw new IOException("Cache file is too small or corrupted!");
            }

            byte[] chachaKey = Arrays.copyOfRange(key, 0, 32);
            byte[] chachaIv = Arrays.copyOfRange(key, 32, 56);

            int payloadLength = payloadEnd - headerEnd;
            chachaCryptInPlace(cacheFileData, headerEnd, payloadLength, chachaKey, chachaIv, SEED_CACHE_DECRYPTION);
            mt19937XorInPlace(cacheFileData, headerEnd, payloadLength, key, SEED_KEY_DERIVATION);

            return new CachePayload(unpadAndDecompress(cacheFileData, headerEnd, payloadEnd), format);
        }
    }

    private static byte[] joinKeyIv(byte[] key, byte[] iv) {
        byte[] keyIv = new byte[56];
        System.arraycopy(key, 0, keyIv, 0, 32);
        System.arraycopy(iv, 0, keyIv, 32, 24);
        return keyIv;
    }

    /**
     * 在数据头部填充随机字节，即使明文相同密文也不一致
     */
    private static byte[] padRandom(byte[] data) {
        int paddingLength = 16 + RANDOM.nextInt(112);
        int randomTop6Bits = RANDOM.nextInt(64) << 10;
        int headerWord = (paddingLength & 0x3FF) | randomTop6Bits;
        byte[] result = new byte[2 + paddingLength + data.length];
        result[0] = (byte) (headerWord & 0xFF);
        result[1] = (byte) ((headerWord >> 8) & 0xFF);
        byte[] padding = new byte[paddingLength];
        RANDOM.nextBytes(padding);
        System.arraycopy(padding, 0, result, 2, paddingLength);
        System.arraycopy(data, 0, result, 2 + paddingLength, data.length);
        return result;
    }

    private static byte[] unpadAndDecompress(byte[] data, int offset, int end) throws IOException {
        int paddingLength = ((data[offset] & 0xFF) | ((data[offset + 1] & 0xFF) << 8)) & 0x3FF;
        int zstdOffset = offset + 2 + paddingLength;
        washZstdInPlace(data, zstdOffset, end - zstdOffset);
        return ZstdUtil.decompress(data, zstdOffset, end - zstdOffset);
    }

    /**
     * YSM 的链式 XChaCha20：每块的轮数与大小由前一块明文的哈希决定
     */
    private static byte[] chachaCrypt(boolean encrypt, byte[] data, int dataOff, int dataLen, byte[] key, byte[] iv, long seed) {
        long hash = CityHash.hash64WithSeed(joinKeyIv(key, iv), seed);
        int nextRoundSize = (int) (((hash & 0x3FL) | 0x40L) << 6);
        int rounds = (int) (10 * Long.remainderUnsigned(hash, 3) + 10);

        XChaCha20 ctx = new XChaCha20(key, iv, rounds);
        byte[] result = new byte[dataLen];
        int blockPointer = 0;

        while (blockPointer < dataLen) {
            if (blockPointer + nextRoundSize > dataLen) {
                nextRoundSize = dataLen - blockPointer;
            }
            ctx.processBytes(data, dataOff + blockPointer, result, blockPointer, nextRoundSize);
            blockPointer += nextRoundSize;

            if (blockPointer < dataLen) {
                // 加密时下一块参数由本次明文决定，解密时 result 段即为明文
                long resHash = CityHash.hash64WithSeed(encrypt ? data : result, encrypt ? dataOff + blockPointer - nextRoundSize : blockPointer - nextRoundSize, nextRoundSize, seed);
                nextRoundSize = ctx.updateStateYsm(resHash);
            }
        }
        return result;
    }

    private static void chachaCryptInPlace(byte[] data, int dataOff, int dataLen, byte[] key, byte[] iv, long seed) {
        long hash = CityHash.hash64WithSeed(joinKeyIv(key, iv), seed);
        int nextRoundSize = (int) (((hash & 0x3FL) | 0x40L) << 6);
        int rounds = (int) (10 * Long.remainderUnsigned(hash, 3) + 10);

        XChaCha20 ctx = new XChaCha20(key, iv, rounds);
        int blockPointer = 0;

        while (blockPointer < dataLen) {
            if (blockPointer + nextRoundSize > dataLen) {
                nextRoundSize = dataLen - blockPointer;
            }
            int blockOffset = dataOff + blockPointer;
            ctx.processBytes(data, blockOffset, data, blockOffset, nextRoundSize);
            blockPointer += nextRoundSize;

            if (blockPointer < dataLen) {
                long resHash = CityHash.hash64WithSeed(data, blockOffset, nextRoundSize, seed);
                nextRoundSize = ctx.updateStateYsm(resHash);
            }
        }
    }

    private static byte[] mt19937Xor(byte[] data, byte[] keyIv, long seedDerivation) {
        return mt19937Xor(data, 0, data.length, keyIv, seedDerivation);
    }

    private static byte[] mt19937Xor(byte[] data, int offset, int length, byte[] keyIv, long seedDerivation) {
        byte[] result = new byte[length];
        long mtSeed = CityHash.hash64WithSeed(keyIv, seedDerivation);
        MT19937 mt = new MT19937(mtSeed);
        int i = 0;
        while (i < length) {
            long rnd = mt.nextLong();
            for (int j = 0; j < 8 && i < length; ++j) {
                result[i] = (byte) (data[offset + i] ^ ((rnd >>> (j * 8)) & 0xFF));
                i++;
            }
        }
        return result;
    }

    private static void mt19937XorInPlace(byte[] data, byte[] keyIv, long seedDerivation) {
        mt19937XorInPlace(data, 0, data.length, keyIv, seedDerivation);
    }

    private static void mt19937XorInPlace(byte[] data, int offset, int length, byte[] keyIv, long seedDerivation) {
        long mtSeed = CityHash.hash64WithSeed(keyIv, seedDerivation);
        MT19937 mt = new MT19937(mtSeed);
        int i = 0;
        while (i < length) {
            long rnd = mt.nextLong();
            for (int j = 0; j < 8 && i < length; ++j) {
                data[offset + i] = (byte) (data[offset + i] ^ ((rnd >>> (j * 8)) & 0xFF));
                i++;
            }
        }
    }

    /**
     * 将 YSM 魔改的 Zstd 帧还原为标准帧：帧头清掉校验标记，块头重排为官方布局
     */
    private static void washZstdInPlace(byte[] data, int base, int length) {
        if (length < 5) {
            throw new IllegalArgumentException("Invalid zstd data length");
        }
        int magic = (data[base] & 0xFF)
                    | ((data[base + 1] & 0xFF) << 8)
                    | ((data[base + 2] & 0xFF) << 16)
                    | ((data[base + 3] & 0xFF) << 24);
        if (magic != 0xFD2FB528) {
            throw new IllegalArgumentException("Not a standard ZSTD Magic Number");
        }

        // 清掉帧头里的内容校验标记，解压时跳过校验
        byte frameHeaderDescriptor = data[base + 4];
        data[base + 4] = (byte) (frameHeaderDescriptor & 0xFB);

        int offset = base + 4 + zstdFrameHeaderSize(frameHeaderDescriptor);
        int end = base + length;

        while (offset + 3 <= end) {
            int b0 = data[offset] & 0xFF;
            int b1 = data[offset + 1] & 0xFF;
            int b2 = data[offset + 2] & 0xFF;
            int lastBlock = (b0 >> 7) & 1;
            int blockTypeYsm = (b0 >> 5) & 3;

            int rawSize = ((b0 & 0x1F) << 16) | b1 | (b2 << 8);
            int blockSize = rawSize ^ 0xD4E9;
            int blockTypeStd = switch (blockTypeYsm) {
                case 0 -> 2;
                case 1 -> 1;
                case 2 -> 3;
                case 3 -> 0;
                default -> throw new IllegalStateException("Unknown block type");
            };

            int stdHeader = lastBlock | (blockTypeStd << 1) | (blockSize << 3);
            data[offset] = (byte) (stdHeader & 0xFF);
            data[offset + 1] = (byte) ((stdHeader >> 8) & 0xFF);
            data[offset + 2] = (byte) ((stdHeader >> 16) & 0xFF);

            int blockDataSize = blockTypeStd == 1 ? 1 : blockSize;
            offset += 3 + blockDataSize;
            if (lastBlock == 1) {
                break;
            }
        }
    }

    /**
     * 与 washZstdInPlace 相反，将标准 Zstd 帧改写为 YSM 魔改布局
     */
    private static byte[] obfuscateZstd(byte[] data) {
        if (data == null || data.length < 5) {
            throw new IllegalArgumentException("Invalid zstd data length");
        }
        int magic = (data[0] & 0xFF)
                    | ((data[1] & 0xFF) << 8)
                    | ((data[2] & 0xFF) << 16)
                    | ((data[3] & 0xFF) << 24);
        if (magic != 0xFD2FB528) {
            throw new IllegalArgumentException("Not a standard ZSTD frame");
        }

        byte frameHeaderDescriptor = data[4];
        int offset = 4 + zstdFrameHeaderSize(frameHeaderDescriptor);

        while (offset + 3 <= data.length) {
            int b0 = data[offset] & 0xFF;
            int b1 = data[offset + 1] & 0xFF;
            int b2 = data[offset + 2] & 0xFF;
            int blockHeader = b0 | (b1 << 8) | (b2 << 16);

            int lastBlock = blockHeader & 1;
            int blockTypeStd = (blockHeader >> 1) & 3;
            int blockSize = blockHeader >> 3;
            int blockDataSize = blockTypeStd == 1 ? 1 : blockSize;

            int blockTypeYsm = switch (blockTypeStd) {
                case 0 -> 3;
                case 1 -> 1;
                case 2 -> 0;
                case 3 -> 2;
                default -> throw new IllegalStateException("Unknown block type");
            };

            int rawSize = blockSize ^ 0xD4E9;
            data[offset] = (byte) ((lastBlock << 7) | (blockTypeYsm << 5) | ((rawSize >> 16) & 0x1F));
            data[offset + 1] = (byte) (rawSize & 0xFF);
            data[offset + 2] = (byte) ((rawSize >> 8) & 0xFF);

            offset += 3 + blockDataSize;
            if (lastBlock == 1) {
                break;
            }
        }
        return data;
    }

    private static int zstdFrameHeaderSize(byte frameHeaderDescriptor) {
        boolean singleSegment = ((frameHeaderDescriptor >> 5) & 1) == 1;
        int dictIdSize = switch (frameHeaderDescriptor & 3) {
            case 1 -> 1;
            case 2 -> 2;
            case 3 -> 4;
            default -> 0;
        };
        int contentSizeBytes = switch ((frameHeaderDescriptor >> 6) & 3) {
            case 1 -> 2;
            case 2 -> 4;
            case 3 -> 8;
            default -> singleSegment ? 1 : 0;
        };
        int windowDescSize = singleSegment ? 0 : 1;
        return 1 + windowDescSize + dictIdSize + contentSizeBytes;
    }
}
