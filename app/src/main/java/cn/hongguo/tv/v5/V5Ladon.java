package cn.hongguo.tv.v5;

/**
 * X-Ladon 头与 ladon 状态推进。
 *
 * 对应桌面端 vendor/XLadon.py（ladon_encrypt）与 phone_sdk_bootstrap_v5.advance_ladon。
 */
public final class V5Ladon {

    private V5Ladon() {}

    public static String ladonEncrypt(long timestamp, long licenseId, long aid, byte[] random) {
        String data = timestamp + "-" + licenseId + "-" + aid;
        byte[] dataBytes = data.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        byte[] aidBytes = Long.toString(aid).getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        byte[] keygen = new byte[random.length + aidBytes.length];
        System.arraycopy(random, 0, keygen, 0, random.length);
        System.arraycopy(aidBytes, 0, keygen, random.length, aidBytes.length);
        byte[] md5hex = hex(md5(keygen)).getBytes(java.nio.charset.StandardCharsets.US_ASCII);

        byte[] encrypted = encryptLadon(md5hex, dataBytes, dataBytes.length);
        byte[] output = new byte[encrypted.length + 4];
        System.arraycopy(random, 0, output, 0, 4);
        System.arraycopy(encrypted, 0, output, 4, encrypted.length);
        return V5Cipher.base64Encode(output);
    }

    /** 桌面端 advance_ladon。 */
    public static int advanceLadon(int previous, long allocation, int seconds) {
        long checksum = 0;
        for (byte value : "646637794".getBytes(java.nio.charset.StandardCharsets.US_ASCII)) {
            checksum ^= value & 0xFFL;
            for (int bit = 0; bit < 8; bit++) {
                checksum = (checksum >>> 1) ^ ((checksum & 1) != 0 ? 0x95AC9329AC4BC9B5L : 0L);
            }
        }
        long mixed = allocation ^ checksum ^ (seconds & 0xFFFFFFFFL);
        long rotated = (mixed << 4) | (mixed >>> 60);
        return (int) ((previous & 0xFFFFFFFFL) ^ (rotated & 0xFFFFFFFFL));
    }

    private static byte[] encryptLadon(byte[] md5hex, byte[] data, int size) {
        byte[] table = new byte[288];
        System.arraycopy(md5hex, 0, table, 0, 32);
        long[] queue = new long[2 + 0x22];
        int tail = 0;
        int head = 0;
        long bufferB0 = readLe64(table, 0);
        long bufferB8 = readLe64(table, 8);
        queue[tail++] = readLe64(table, 16);
        queue[tail++] = readLe64(table, 24);

        for (int i = 0; i < 0x22; i++) {
            long x9 = bufferB0;
            long x8 = bufferB8;
            x8 = ror(x8, 8);
            x8 = x8 + x9;
            x8 ^= i;
            queue[tail++] = x8;
            x8 = x8 ^ ror(x9, 61);
            writeLe64(table, (i + 1) * 8, x8);
            bufferB0 = x8;
            bufferB8 = queue[head++];
        }

        int padded = paddingSize(size);
        byte[] input = new byte[padded];
        System.arraycopy(data, 0, input, 0, size);
        int padByte = 16 - (size % 16);
        for (int i = 0; i < padByte; i++) input[size + i] = (byte) padByte;

        byte[] output = new byte[padded];
        for (int block = 0; block < padded / 16; block++) {
            byte[] chunk = new byte[16];
            System.arraycopy(input, block * 16, chunk, 0, 16);
            System.arraycopy(encryptLadonInput(table, chunk), 0, output, block * 16, 16);
        }
        return output;
    }

    private static byte[] encryptLadonInput(byte[] table, byte[] block) {
        long data0 = readLe64(block, 0);
        long data1 = readLe64(block, 8);
        for (int i = 0; i < 0x22; i++) {
            long hash = readLe64(table, i * 8);
            data1 = hash ^ (data0 + ror(data1, 8));
            data0 = data1 ^ ror(data0, 61);
        }
        byte[] output = new byte[16];
        writeLe64(output, 0, data0);
        writeLe64(output, 8, data1);
        return output;
    }

    private static int paddingSize(int size) {
        int mod = size % 16;
        return mod == 0 ? size : size + (16 - mod);
    }

    private static long ror(long value, int count) {
        int bits = count & 63;
        if (bits == 0) return value;
        return (value >>> bits) | (value << (64 - bits));
    }

    private static long readLe64(byte[] data, int offset) {
        long value = 0;
        for (int i = 7; i >= 0; i--) {
            value = (value << 8) | (data[offset + i] & 0xFFL);
        }
        return value;
    }

    private static void writeLe64(byte[] data, int offset, long value) {
        for (int i = 0; i < 8; i++) {
            data[offset + i] = (byte) ((value >>> (8 * i)) & 0xFF);
        }
    }

    private static byte[] md5(byte[] data) {
        try {
            return java.security.MessageDigest.getInstance("MD5").digest(data);
        } catch (Exception error) {
            throw new IllegalStateException(error);
        }
    }

    private static String hex(byte[] data) {
        StringBuilder text = new StringBuilder(data.length * 2);
        for (byte value : data) text.append(String.format("%02x", value));
        return text.toString();
    }
}
