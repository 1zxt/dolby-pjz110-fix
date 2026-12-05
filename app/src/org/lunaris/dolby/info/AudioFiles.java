package org.lunaris.dolby.info;

import java.util.ArrayList;
import java.util.List;

/** 从“开着的音频文件”里挑出正在放的那个。不依赖安卓类，可以在电脑上测试。 */
public final class AudioFiles {
    private AudioFiles() {}

    public static final class Entry {
        public int pid, fd;
        public long inode, size, pos;
        String key() { return pid + " " + fd + " " + inode; }
    }

    /** 每行：进程 描述符 编号 大小 读到哪里 */
    public static List<Entry> parse(String text) {
        List<Entry> out = new ArrayList<>();
        for (String line : text.split("\n")) {
            String[] f = line.trim().split(" ");
            if (f.length != 5) continue;
            try {
                Entry e = new Entry();
                e.pid = Integer.parseInt(f[0]);
                e.fd = Integer.parseInt(f[1]);
                e.inode = Long.parseLong(f[2]);
                e.size = Long.parseLong(f[3]);
                e.pos = Long.parseLong(f[4]);
                out.add(e);
            } catch (NumberFormatException ignored) { }
        }
        return out;
    }

    /**
     * 只有一个就是它；有好几个时，看哪个在往前读；都没动就保持上次的；还分不清就不猜。
     *
     * @param app 播放应用的进程号；应用自己没开文件时，才看系统播放服务开的
     */
    public static Entry pick(List<Entry> now, List<Entry> before, Entry last, int app) {
        List<Entry> c = new ArrayList<>();
        for (Entry e : now) if (e.pid == app) c.add(e);
        if (c.isEmpty()) c = now;
        if (c.isEmpty()) return null;
        boolean one = true;
        for (Entry e : c) if (e.inode != c.get(0).inode) one = false;
        if (one) return c.get(0);
        List<Entry> moved = new ArrayList<>();
        for (Entry e : c) for (Entry b : before) if (b.key().equals(e.key()) && b.pos != e.pos) moved.add(e);
        if (moved.size() == 1) return moved.get(0);
        if (last != null) {
            for (Entry e : moved.isEmpty() ? c : moved) if (e.inode == last.inode) return e;
        }
        return null;
    }
}
