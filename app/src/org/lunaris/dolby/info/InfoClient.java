package org.lunaris.dolby.info;

import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import java.io.ByteArrayOutputStream;
import java.io.FileDescriptor;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** 向模块的后台小程序（audioinfo）要系统音频状态。每次一问一答。 */
final class InfoClient {
    private static final String NAME = "dolby_pjz110_audioinfo";
    private static final int MAX = 2 << 20;

    private InfoClient() {}

    static final class Answer {
        String text = "";
        FileDescriptor file;     // 只有问“打开的音频文件”时才有
    }

    static Answer ask(String request) throws IOException {
        Answer a = new Answer();
        try (LocalSocket s = new LocalSocket(LocalSocket.SOCKET_STREAM)) {
            s.connect(new LocalSocketAddress(NAME, LocalSocketAddress.Namespace.ABSTRACT));
            s.setSoTimeout(6000);
            s.getOutputStream().write((request + "\n").getBytes(StandardCharsets.US_ASCII));
            ByteArrayOutputStream out = new ByteArrayOutputStream(1 << 17);
            byte[] buf = new byte[1 << 15];
            InputStream in = s.getInputStream();
            List<FileDescriptor> fds = new ArrayList<>();
            int n;
            while ((n = in.read(buf)) > 0) {
                FileDescriptor[] got = s.getAncillaryFileDescriptors();
                if (got != null) for (FileDescriptor f : got) if (f != null) fds.add(f);
                out.write(buf, 0, n);
                if (out.size() > MAX) break;
            }
            for (int i = 0; i < fds.size(); i++) {
                if (i == 0) a.file = fds.get(0);
                else close(fds.get(i));
            }
            a.text = out.toString("UTF-8");
        }
        return a;
    }

    static void close(FileDescriptor f) {
        if (f == null) return;
        try { android.system.Os.close(f); } catch (Exception ignored) { }
    }
}
