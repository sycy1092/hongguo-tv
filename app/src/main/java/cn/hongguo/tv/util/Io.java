package cn.hongguo.tv.util;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;

/** 逐块读文件的小工具。 */
public final class Io {
    private Io() {}

    /**
     * 读整个文件。
     *
     * <p>不用 {@code java.nio.file.Files.readAllBytes} / {@code File.toPath()}：
     * 那是 API 26 才有的，Android 5 的盒子上会 NoSuchMethodError。
     */
    public static byte[] readFile(File file) throws IOException {
        try (InputStream in = new FileInputStream(file)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(1024, (int) file.length()));
            byte[] block = new byte[8192];
            int count;
            while ((count = in.read(block)) > 0) out.write(block, 0, count);
            return out.toByteArray();
        }
    }
}
