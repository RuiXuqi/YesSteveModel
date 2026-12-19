package com.elfmcys.yesstevemodel.lib.chacha20;

public class XChaCha20 extends ChaCha20Base {

    public XChaCha20(byte[] key, byte[] nonce, int rounds) {
        if (key.length != 32) {
            throw new IllegalArgumentException("Key must be 32 bytes");
        }
        if (nonce.length != 24) {
            throw new IllegalArgumentException("Nonce must be 24 bytes");
        }

        this.rounds = rounds;
        keySetup(key, nonce);
    }

    private void keySetup(byte[] keyBytes, byte[] nonceBytes) {
        int[] key = toIntArray(keyBytes);
        int[] nonce = toIntArray(nonceBytes);
        // YSM 特性：hChaCha20 也用构造传入的轮数，而非固定 20 轮
        int[] subkey = hChaCha20(key, nonce, this.rounds);
        System.arraycopy(SIGMA, 0, this.state, 0, 4);
        System.arraycopy(subkey, 0, this.state, 4, 8);
        this.state[12] = 0;
        this.state[13] = 0;
        this.state[14] = nonce[4];
        this.state[15] = nonce[5];
    }

    private static int[] hChaCha20(int[] key, int[] nonce, int rounds) {
        int[] x = new int[16];
        System.arraycopy(SIGMA, 0, x, 0, 4);
        System.arraycopy(key, 0, x, 4, 8);
        x[12] = nonce[0];
        x[13] = nonce[1];
        x[14] = nonce[2];
        x[15] = nonce[3];

        shuffleState(x, rounds);

        return new int[]{x[0], x[1], x[2], x[3], x[12], x[13], x[14], x[15]};
    }

    public byte[] processBytes(byte[] in, int offset, int length) {
        byte[] out = new byte[length];
        processBytes(in, offset, out, 0, length);
        return out;
    }

    public void processBytes(byte[] in, int inOff, byte[] out, int outOff, int length) {
        int inIdx = inOff;
        int outIdx = outOff;
        int len = length;
        byte[] ks = keystreamBuf;

        while (len > 0) {
            processBlock(ks);
            int blockLen = Math.min(64, len);

            for (int i = 0; i < blockLen; i++) {
                out[outIdx + i] = (byte) (in[inIdx + i] ^ ks[i]);
            }
            incrementCounter();
            inIdx += blockLen;
            outIdx += blockLen;
            len -= blockLen;
        }
    }

    // YSM 链式状态更新：按哈希重设轮数并异或进 state[4..15]，返回下一块大小
    public int updateStateYsm(long hash) {
        int hashMod = (int) Long.remainderUnsigned(hash, 3);
        this.rounds = 10 * hashMod + 10;
        int lo = (int) (hash & 0xFFFFFFFFL);
        int hi = (int) ((hash >>> 32) & 0xFFFFFFFFL);
        for (int i = 4; i < 16; ++i) {
            if (i % 2 == 0) {
                this.state[i] ^= lo;
            } else {
                this.state[i] ^= hi;
            }
        }
        return (int) (((hash & 0x3FL) | 0x40L) << 6);
    }
}
