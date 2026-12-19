package com.elfmcys.yesstevemodel.core;

import com.elfmcys.yesstevemodel.lib.cityhash.CityHash;
import com.elfmcys.yesstevemodel.lib.mt19937.MT19937;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 客户端本地缓存的工具类
 * <p>
 * 缓存文件名由模型哈希、随机种子与客户端密钥共同派生，拷贝到其他机器后无法解密
 */
public final class ClientCache {
    private static final SecureRandom RANDOM = new SecureRandom();

    public static String generateCacheFileName(long hash1, long hash2, byte[] clientKey) {
        if (clientKey == null || clientKey.length != 56) {
            return null;
        }
        int seed = RANDOM.nextInt();

        MT19937 mt = new MT19937(Integer.toUnsignedLong(seed));
        long m1 = hash1 ^ mt.nextLong();
        long m2 = hash2 ^ mt.nextLong();

        ByteBuffer buf = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(seed);
        buf.putLong(m1);
        buf.putLong(m2);
        byte[] bufArray = buf.array();

        for (int i = 0; i < bufArray.length; i++) {
            bufArray[i] ^= clientKey[i % clientKey.length];
        }

        StringBuilder sb = new StringBuilder(40);
        for (byte b : bufArray) {
            sb.append(String.format("%02x", b & 0xFF));
        }
        return sb.toString();
    }

    public static boolean verifyFileContent(Path cacheFile, long hash1, long hash2) {
        try {
            if (cacheFile == null || !Files.isRegularFile(cacheFile) || Files.size(cacheFile) <= 8) {
                return false;
            }
            byte[] fileData = Files.readAllBytes(cacheFile);
            return verifyFileContent(fileData, hash1, hash2);
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean verifyFileContent(byte[] fileData, long hash1, long hash2) {
        int payloadLen = fileData.length - 8;
        long realHash = ByteBuffer.wrap(fileData, payloadLen, 8).order(ByteOrder.LITTLE_ENDIAN).getLong();
        byte[] payload = Arrays.copyOfRange(fileData, 0, payloadLen);
        long calculatedHash = CityHash.hash64WithSeed(payload, CoreCrypt.SEED_CACHE_VERIFICATION);
        return (calculatedHash ^ hash1 ^ hash2) == realHash;
    }

    public static UUID getModelUuidFromFileName(String fileName, byte[] clientKey) {
        if (fileName == null || fileName.length() != 40 || clientKey == null || clientKey.length != 56) {
            return null;
        }
        try {
            byte[] buf = new byte[20];
            for (int i = 0; i < 20; i++) {
                int high = Character.digit(fileName.charAt(i * 2), 16);
                int low = Character.digit(fileName.charAt(i * 2 + 1), 16);
                if (high == -1 || low == -1) {
                    return null;
                }
                buf[i] = (byte) ((high << 4) | low);
            }

            for (int i = 0; i < buf.length; i++) {
                buf[i] ^= clientKey[i % clientKey.length];
            }

            ByteBuffer byteBuf = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
            int seed = byteBuf.getInt();
            long m1 = byteBuf.getLong();
            long m2 = byteBuf.getLong();

            MT19937 mt = new MT19937(Integer.toUnsignedLong(seed));
            long hash1 = m1 ^ mt.nextLong();
            long hash2 = m2 ^ mt.nextLong();
            return new UUID(hash1, hash2);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 扫描缓存目录，建立模型 UUID 到缓存文件的索引
     */
    public static Map<UUID, Path> buildCacheIndex(Path cacheDir, byte[] clientKey) {
        Map<UUID, Path> cacheIndex = new HashMap<>();
        if (cacheDir == null || !Files.isDirectory(cacheDir)) {
            return cacheIndex;
        }
        File[] files = cacheDir.toFile().listFiles();
        if (files == null) {
            return cacheIndex;
        }
        for (File file : files) {
            if (file.isFile()) {
                UUID modelUuid = getModelUuidFromFileName(file.getName(), clientKey);
                if (modelUuid != null) {
                    cacheIndex.put(modelUuid, file.toPath());
                }
            }
        }
        return cacheIndex;
    }
}
