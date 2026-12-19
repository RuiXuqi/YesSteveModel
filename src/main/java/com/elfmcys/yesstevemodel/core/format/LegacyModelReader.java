package com.elfmcys.yesstevemodel.core.format;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

import static com.elfmcys.yesstevemodel.YesSteveModel.LOGGER;

/**
 * V1/V2 旧版加密格式读取器，解密产物为内存文件 Map（文件名 → 明文内容），供 FolderModelReader 使用
 */
public final class LegacyModelReader {
    // 文件头 magic "YSGP"，按大端读取
    public static final int HEAD = 0x59534750;
    public static final int VERSION = 1;
    public static final int VERSION_II = 2;

    private LegacyModelReader() {
    }

    /**
     * BOM+YSGP 为 V3；YSGP + 大端版本号 1/2 为旧版；其它返回 -1
     */
    public static int getCryptoVersion(byte[] fileData) {
        if (fileData == null || fileData.length < 8) {
            return -1;
        }

        // EF BB BF YSGP
        if (fileData[0] == (byte) 0xEF && fileData[1] == (byte) 0xBB && fileData[2] == (byte) 0xBF
                && fileData[3] == 0x59 && fileData[4] == 0x53 && fileData[5] == 0x47 && fileData[6] == 0x50) {
            return 3;
        }

        if (fileData[0] == 0x59 && fileData[1] == 0x53 && fileData[2] == 0x47 && fileData[3] == 0x50) {
            int cryptoVersion = bytes2Int(fileData, 4);
            if (cryptoVersion == 2) {
                return 2;
            } else if (cryptoVersion == 1) {
                return 1;
            }
        }

        return -1;
    }

    /**
     * 解密 V1/V2 文件为内存文件 Map；文件不合法时返回空 Map
     */
    public static Map<String, byte[]> decryptToMemoryFiles(byte[] fileData) throws IOException {
        if (fileData == null || fileData.length < 24) {
            return Collections.emptyMap();
        }
        int head = bytes2Int(fileData, 0);
        int version = bytes2Int(fileData, 4);
        if (head != HEAD || (version != VERSION && version != VERSION_II)) {
            return Collections.emptyMap();
        }

        // data[8..24) 是数据区 data[24..] 的 MD5
        byte[] md5 = Arrays.copyOfRange(fileData, 8, 24);
        byte[] modelFilesData = Arrays.copyOfRange(fileData, 24, fileData.length);
        if (!Arrays.equals(md5, md5(modelFilesData))) {
            return Collections.emptyMap();
        }

        Map<String, byte[]> outputs = new HashMap<>();
        ByteArrayInputStream stream = new ByteArrayInputStream(modelFilesData);
        while (stream.available() > 0) {
            try {
                if (version == VERSION) {
                    readEntryV1(stream, outputs);
                } else {
                    readEntryV2(stream, outputs);
                }
            } catch (GeneralSecurityException | DataFormatException | IOException e) {
                // 单个条目失败不影响其它条目
                LOGGER.warn("Failed to decrypt legacy model entry", e);
            }
        }
        return outputs;
    }

    /**
     * V1 条目：名字 / 长度 / 16 字节 AES Key / 16 字节 IV / AES-CBC 加密的 zlib 数据
     */
    private static void readEntryV1(ByteArrayInputStream stream, Map<String, byte[]> outputs) throws IOException, GeneralSecurityException, DataFormatException {
        String name = readString(stream);
        int size = readInt(stream);

        byte[] keyBytes = new byte[16];
        byte[] ivBytes = new byte[16];
        stream.read(keyBytes);
        stream.read(ivBytes);

        byte[] fileData = new byte[size];
        stream.read(fileData);

        byte[] decrypted = aesDecrypt(keyBytes, ivBytes, fileData);
        outputs.put(name, inflate(decrypted));
    }

    /**
     * V2 条目：Base64 名字 / 数据长度 / 加密密钥长度 / 加密的 AES Key / IV / 加密数据
     */
    private static void readEntryV2(ByteArrayInputStream stream, Map<String, byte[]> outputs) throws IOException, GeneralSecurityException, DataFormatException {
        String fileName = readBase64String(stream);
        int fileSize = readInt(stream);
        int cipherKeySize = readInt(stream);

        byte[] cipherKey = new byte[cipherKeySize];
        byte[] ivBytes = new byte[16];
        byte[] fileData = new byte[fileSize];
        stream.read(cipherKey);
        stream.read(ivBytes);
        stream.read(fileData);

        // 用密文的 MD5 经 Java Random 派生出外层密钥，解密出条目的真实 AES Key
        byte[] outerKey = getKeyFromMd5(fileData);
        byte[] realKey = aesDecrypt(outerKey, ivBytes, cipherKey);
        byte[] decrypted = aesDecrypt(realKey, ivBytes, fileData);
        outputs.put(fileName, inflate(decrypted));
    }

    private static byte[] getKeyFromMd5(byte[] fileData) {
        byte[] md5 = md5(fileData);
        Random random = new Random(toLong(md5));
        byte[] keys = new byte[16];
        random.nextBytes(keys);
        return keys;
    }

    private static long toLong(byte[] bytes) {
        long value = 0;
        for (byte b : bytes) {
            value = (value << 8) + (b & 255);
        }
        return value;
    }

    private static byte[] aesDecrypt(byte[] keyBytes, byte[] ivBytes, byte[] input) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(keyBytes, "AES"), new IvParameterSpec(ivBytes));
        return cipher.doFinal(input);
    }

    private static byte[] inflate(byte[] input) throws DataFormatException {
        if (input.length == 0) {
            return new byte[0];
        }
        ByteArrayOutputStream stream = new ByteArrayOutputStream();
        byte[] buf = new byte[1024];
        Inflater inflater = new Inflater();
        inflater.setInput(input, 0, input.length);
        while (!inflater.finished()) {
            int len = inflater.inflate(buf);
            stream.write(buf, 0, len);
        }
        inflater.end();
        return stream.toByteArray();
    }

    private static String readString(ByteArrayInputStream stream) throws IOException {
        int size = readInt(stream);
        byte[] stringBytes = new byte[size];
        stream.read(stringBytes);
        return new String(stringBytes, StandardCharsets.UTF_8);
    }

    private static String readBase64String(ByteArrayInputStream stream) throws IOException {
        int size = readInt(stream);
        byte[] stringBytes = new byte[size];
        stream.read(stringBytes);
        return new String(Base64.getDecoder().decode(stringBytes), StandardCharsets.UTF_8);
    }

    // 条目内的整数均为大端序
    private static int readInt(ByteArrayInputStream stream) throws IOException {
        byte[] sizeBytes = new byte[4];
        stream.read(sizeBytes);
        return bytes2Int(sizeBytes, 0);
    }

    /**
     * 大端序读取 4 字节 int
     */
    private static int bytes2Int(byte[] b, int start) {
        int len = 4;
        int sum = 0;
        int end = start + len;
        for (int i = start; i < end; i++) {
            int n = b[i] & 0xff;
            n <<= (--len) * 8;
            sum += n;
        }
        return sum;
    }

    private static byte[] md5(byte[] input) {
        try {
            return MessageDigest.getInstance("MD5").digest(input);
        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException(e);
        }
    }
}
