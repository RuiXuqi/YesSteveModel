package com.elfmcys.yesstevemodel.lib.cityhash;

// YSM 使用的 CityHash 裁剪版，仅保留 64 位散列；常量为 YSM 魔改值，与官方 CityHash 不同，勿改
public final class CityHash {
    public static final long k0 = 0xE4986A230E5AAA17L;
    public static final long k1 = 0x91AF10802CAB25A5L;
    public static final long k2 = 0xAF29CE778879D9C7L;
    public static final long kMul = 0xDE0F6EE09BDBAB91L;

    private CityHash() {
    }

    public static long hash64(byte[] data) {
        return hash64(data, 0, data.length);
    }

    public static long hash64(byte[] data, int base, int len) {
        if (len <= 32) {
            if (len <= 16) {
                return hashLen0to16(data, base, len);
            } else {
                return hashLen17to32(data, base, len);
            }
        } else if (len <= 64) {
            return hashLen33to64(data, base, len);
        }

        // 超过 64 字节：先散列末尾，然后循环时保持 56 字节状态：v、w、x、y、z
        long x = fetch64(data, base + len - 40);
        long y = fetch64(data, base + len - 16) + fetch64(data, base + len - 56);
        long z = hashLen16(fetch64(data, base + len - 48) + len, fetch64(data, base + len - 24));

        long vLow, vHi;
        {
            long w0 = fetch64(data, base + len - 64);
            long x0 = fetch64(data, base + len - 56);
            long y0 = fetch64(data, base + len - 48);
            long z0 = fetch64(data, base + len - 40);
            long a = (long) len + w0;
            long b = rotate(z + a + z0, 21);
            long c = a;
            a += x0;
            a += y0;
            b += rotate(a, 44);
            vLow = a + z0;
            vHi = b + c;
        }
        long wLow, wHi;
        {
            long w0 = fetch64(data, base + len - 32);
            long x0 = fetch64(data, base + len - 24);
            long y0 = fetch64(data, base + len - 16);
            long z0 = fetch64(data, base + len - 8);
            long a = (y + k1) + w0;
            long b = rotate(x + a + z0, 21);
            long c = a;
            a += x0;
            a += y0;
            b += rotate(a, 44);
            wLow = a + z0;
            wHi = b + c;
        }
        x = x * k1 + fetch64(data, base);

        // 将 len 减到 64 的倍数，按 64 字节块处理
        int remaining = (len - 1) & ~63;
        int pos = base;
        do {
            x = rotate(x + y + vLow + fetch64(data, pos + 8), 37) * k1;
            y = rotate(y + vHi + fetch64(data, pos + 48), 42) * k1;
            x ^= wHi;
            y += vLow + fetch64(data, pos + 40);
            z = rotate(z + wLow, 33) * k1;
            // v = weakHashLen32WithSeeds(data, pos, vHi * k1, x + wLow)
            {
                long w0 = fetch64(data, pos);
                long x0 = fetch64(data, pos + 8);
                long y0 = fetch64(data, pos + 16);
                long z0 = fetch64(data, pos + 24);
                long a = (vHi * k1) + w0;
                long b = rotate((x + wLow) + a + z0, 21);
                long c = a;
                a += x0;
                a += y0;
                b += rotate(a, 44);
                vLow = a + z0;
                vHi = b + c;
            }
            // w = weakHashLen32WithSeeds(data, pos + 32, z + wHi, y + fetch64(data, pos + 16))
            {
                long w0 = fetch64(data, pos + 32);
                long x0 = fetch64(data, pos + 40);
                long y0 = fetch64(data, pos + 48);
                long z0 = fetch64(data, pos + 56);
                long a = (z + wHi) + w0;
                long b = rotate((y + fetch64(data, pos + 16)) + a + z0, 21);
                long c = a;
                a += x0;
                a += y0;
                b += rotate(a, 44);
                wLow = a + z0;
                wHi = b + c;
            }
            long swapValue = x;
            x = z;
            z = swapValue;
            pos += 64;
            remaining -= 64;
        } while (remaining != 0);
        return hashLen16(hashLen16(vLow, wLow) + shiftMix(y) * k1 + z,
                hashLen16(vHi, wHi) + x);
    }

    public static long hash64WithSeed(byte[] data, long seed) {
        return hashLen16(hash64(data) - k2, seed);
    }

    public static long hash64WithSeed(byte[] data, int base, int len, long seed) {
        return hashLen16(hash64(data, base, len) - k2, seed);
    }

    private static long hashLen0to16(byte[] data, int base, int len) {
        if (len >= 8) {
            long mul = k2 + len * 2;
            long a = fetch64(data, base) + k2;
            long b = fetch64(data, base + len - 8);
            long c = rotate(b, 37) * mul + a;
            long d = (rotate(a, 25) + b) * mul;
            return hashLen16(c, d, mul);
        }
        if (len >= 4) {
            long mul = k2 + len * 2;
            long a = fetch32(data, base) & 0xffffffffL;
            return hashLen16(len + (a << 3), fetch32(data, base + len - 4) & 0xffffffffL, mul);
        }
        if (len > 0) {
            int a = data[base] & 0xff;
            int b = data[base + (len >>> 1)] & 0xff;
            int c = data[base + len - 1] & 0xff;
            int y = a + (b << 8);
            int z = len + (c << 2);
            return shiftMix(y * k2 ^ z * k0) * k2;
        }
        return k2;
    }

    private static long hashLen17to32(byte[] data, int base, int len) {
        long mul = k2 + len * 2;
        long a = fetch64(data, base) * k1;
        long b = fetch64(data, base + 8);
        long c = fetch64(data, base + len - 8) * mul;
        long d = fetch64(data, base + len - 16) * k2;
        return hashLen16(rotate(a + b, 43) + rotate(c, 30) + d,
                a + rotate(b + k2, 18) + c, mul);
    }

    private static long hashLen33to64(byte[] data, int base, int len) {
        long mul = k2 + len * 2;
        long a = fetch64(data, base) * k2;
        long b = fetch64(data, base + 8);
        long c = fetch64(data, base + len - 24);
        long d = fetch64(data, base + len - 32);
        long e = fetch64(data, base + 16) * k2;
        long f = fetch64(data, base + 24) * 9;
        long g = fetch64(data, base + len - 8);
        long h = fetch64(data, base + len - 16) * mul;
        long u = rotate(a + g, 43) + (rotate(b, 30) + c) * 9;
        long v = ((a + g) ^ d) + f + 1;
        long w = Long.reverseBytes((u + v) * mul) + h;
        long x = rotate(e + f, 42) + c;
        long y = (Long.reverseBytes((v + w) * mul) + g) * mul;
        long z = e + f + c;
        a = Long.reverseBytes((x + z) * mul + y) + b;
        b = shiftMix((z + a) * mul + d + h) * mul;
        return b + x;
    }

    // 小端序非对齐读取
    private static long fetch64(byte[] data, int start) {
        return ((long) (data[start] & 0xFF))
                | (((long) (data[start + 1] & 0xFF)) << 8)
                | (((long) (data[start + 2] & 0xFF)) << 16)
                | (((long) (data[start + 3] & 0xFF)) << 24)
                | (((long) (data[start + 4] & 0xFF)) << 32)
                | (((long) (data[start + 5] & 0xFF)) << 40)
                | (((long) (data[start + 6] & 0xFF)) << 48)
                | (((long) (data[start + 7] & 0xFF)) << 56);
    }

    private static int fetch32(byte[] data, int start) {
        return (data[start] & 0xFF)
                | ((data[start + 1] & 0xFF) << 8)
                | ((data[start + 2] & 0xFF) << 16)
                | ((data[start + 3] & 0xFF) << 24);
    }

    private static long rotate(long val, int shift) {
        return shift == 0 ? val : ((val >>> shift) | (val << (64 - shift)));
    }

    private static long hashLen16(long u, long v, long mul) {
        long a = (u ^ v) * mul;
        a ^= (a >>> 47);
        long b = (v ^ a) * mul;
        b ^= (b >>> 47);
        b *= mul;
        return b;
    }

    private static long hashLen16(long u, long v) {
        return hash128to64(u, v);
    }

    // YSM 魔改版：kMul * ShiftMix(kMul * (ShiftMix((low ^ high) * kMul) ^ low))，与官方实现不同
    private static long hash128to64(long low, long high) {
        long term1 = (low ^ high) * kMul;
        long term2 = (shiftMix(term1) ^ low) * kMul;
        return kMul * shiftMix(term2);
    }

    private static long shiftMix(long val) {
        return val ^ (val >>> 47);
    }
}
