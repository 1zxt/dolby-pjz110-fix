// 给杜比 App 的“音频信息”通知提供系统状态。以 root 运行，一问一答，平时睡着不耗电。
// 只回答杜比 App 自己（按连接方的 uid 认人）；只会做下面这几件固定的事，不接受任意命令：
//   flinger / codecs / extractor / bluetooth / spatial / headpose  系统音频、空间音频与头部姿态状态
//   files <进程>                               该应用和系统播放服务在公共存储里开着的音频文件（只给编号，不给名字）
//   open <进程> <描述符> <编号>                 把其中一个文件以只读方式交给 App 去认格式
//   quiet                                      关掉“杜比后台服务”那条通知
//   spatial_bridge                             拉起 SpatialBridge 长连接：读系统头部姿态；按 App 指令回正、
//                                              或临时旋转耳机里的声场（setSpatializerGlobalTransform）。
//                                              这是唯一会改动系统声场的命令；断开、退出或被杀时自动清零复原。
#ifndef _GNU_SOURCE
#define _GNU_SOURCE
#endif
#include <ctype.h>
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/un.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>
#ifdef __ANDROID__
#include <sys/system_properties.h>
#endif

#ifndef SOCKET_NAME
#define SOCKET_NAME "dolby_pjz110_audioinfo"
#endif
#ifndef MUSIC
#define MUSIC "/storage/"
#endif
#ifndef APP_DATA
#define APP_DATA "/data/user_de/0/org.lunaris.dolby"
#endif
#ifndef DUMPSYS
#define DUMPSYS "/system/bin/dumpsys"
#endif
#ifndef APP_PROCESS
#define APP_PROCESS "/system/bin/app_process"
#endif
#define MAX_OUT (2 << 20)

static const char *dex;      // 关通知用的小程序

static long now_ms(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return t.tv_sec * 1000L + t.tv_nsec / 1000000;
}

// 运行固定命令，读它的输出；最多 limit 毫秒
static char *run(char *const argv[], char *const envp[], size_t *len, int limit) {
    int p[2];
    *len = 0;
    if (pipe2(p, O_CLOEXEC)) return NULL;
    pid_t pid = fork();
    if (pid < 0) { close(p[0]); close(p[1]); return NULL; }
    if (!pid) {
        int n = open("/dev/null", O_RDWR);
        if (n >= 0) { dup2(n, 0); dup2(n, 2); }
        dup2(p[1], 1);
        extern char **environ;
        execve(argv[0], argv, envp ? envp : environ);
        _exit(127);
    }
    close(p[1]);
    size_t cap = 256 << 10;
    char *b = malloc(cap + 1);
    long end = now_ms() + limit;
    while (b && *len < MAX_OUT) {
        long left = end - now_ms();
        struct pollfd f = {p[0], POLLIN, 0};
        if (left <= 0) break;
        int r = poll(&f, 1, (int)left);
        if (r < 0 && errno == EINTR) continue;
        if (r <= 0) break;
        if (*len == cap) {
            char *n = realloc(b, cap * 2 + 1);
            if (!n) break;
            b = n;
            cap *= 2;
        }
        ssize_t n = read(p[0], b + *len, cap - *len);
        if (n < 0 && errno == EINTR) continue;
        if (n <= 0) break;
        *len += (size_t)n;
    }
    close(p[0]);
    kill(pid, SIGKILL);
    while (waitpid(pid, NULL, 0) < 0 && errno == EINTR) {}
    // 蓝牙的状态文字里会夹着空字符，不换掉的话后面的就读不到了
    for (size_t i = 0; b && i < *len; i++) if (!b[i]) b[i] = ' ';
    if (b) b[*len] = 0;
    return b;
}

static char *dumpsys(const char *name, size_t *len) {
    char *argv[] = {DUMPSYS, "-t", "4", (char *)name, NULL};
    return run(argv, NULL, len, 5000);
}

static void send_all(int s, const char *b, size_t n) {
    while (n) {
        ssize_t k = send(s, b, n, MSG_NOSIGNAL);
        if (k < 0 && errno == EINTR) continue;
        if (k <= 0) return;
        b += k;
        n -= (size_t)k;
    }
}

static void send_text(int s, const char *t) { send_all(s, t, strlen(t)); }

static void send_dump(int s, const char *name) {
    size_t n;
    char *b = dumpsys(name, &n);
    if (b) send_all(s, b, n);
    free(b);
}

static int service_pid(const char *svc) {
#ifdef __ANDROID__
    char k[96], v[PROP_VALUE_MAX] = "";
    snprintf(k, sizeof k, "init.svc_debug_pid.%s", svc);
    __system_property_get(k, v);
    return atoi(v);
#else
    char *v = getenv(svc);
    return v ? atoi(v) : 0;
#endif
}

// 在用的解码器：历史记录不要
static void codecs(int s) {
    size_t n;
    char *b = dumpsys("media.resource_manager", &n);
    if (!b) return;
    char *e = strstr(b, "Events logs");
    if (e) *e = 0;
    send_text(s, b);
    free(b);
}

// 最近拆的音频：去掉来源（里面可能有文件名）
static void extractor(int s) {
    size_t n;
    char *b = dumpsys("media.extractor", &n), head[40];
    snprintf(head, sizeof head, "mediaserver %d\n", service_pid("media"));
    send_text(s, head);
    if (!b) return;
    char *p = strstr(b, "Recent extractors");
    for (int i = 0; p && *p && i < 60; i++) {
        char *e = strchr(p, '\n');
        if (e) *e = 0;
        char *from = strstr(p, ", source "), *to = strstr(p, ", pid ");
        if (from && to) for (char *q = strstr(to + 1, ", pid "); q; q = strstr(q + 1, ", pid ")) to = q;
        if (from && to && from < to) { send_all(s, p, (size_t)(from - p)); send_text(s, to); }
        else if (strstr(p, "track {")) send_text(s, p);
        send_text(s, "\n");
        p = e ? e + 1 : NULL;
    }
    free(b);
}

static void bluetooth(int s) {
    size_t n;
    char *b = dumpsys("bluetooth_manager", &n);
    for (char *p = b; p && *p;) {
        char *e = strchr(p, '\n');
        if (e) *e = 0;
        char *m = strstr(p, "mCodecConfig:");
        if (m) { send_text(s, m); send_text(s, "\n"); }
        p = e ? e + 1 : NULL;
    }
    free(b);
}

static void spatial(int s) {
    size_t n;
    char *b = dumpsys("media.audio_policy", &n);
    if (!b) return;
    char *p = strstr(b, "Spatializer:");
    for (int i = 0; p && *p && i < 24; i++) {
        char *e = strchr(p, '\n');
        if (e) *e = 0;
        if (strstr(p, "CommandLog") || strstr(p, "SpatializerPoseController")) {
            p = e ? e + 1 : NULL;
            break;
        }
        send_text(s, p);
        send_text(s, "\n");
        p = e ? e + 1 : NULL;
    }
    // 顺带提取自动回正阈值与最近一次系统 recenter Head 时间戳，保持模型与系统声场严格同步
    char last_recenter[192] = "";
    int in_recenter = 0;
    while (p && *p) {
        char *e = strchr(p, '\n');
        if (e) *e = 0;
        if (strstr(p, "IAudioPolicyService")) break;
        if (strstr(p, "autoRecenterWindowDuration:") || strstr(p, "autoRecenterRotationalThreshold:")) {
            send_text(s, p);
            send_text(s, "\n");
        } else if (strstr(p, "ReCenterHistory:")) {
            in_recenter = 1;
        } else if (in_recenter) {
            if (strstr(p, "SensorPoseProvider:") || strstr(p, "Pose (")) {
                in_recenter = 0;
            } else if (strstr(p, "recenter Head")) {
                const char *t = p;
                while (*t == ' ' || *t == '\t') t++;
                snprintf(last_recenter, sizeof last_recenter, "%s", t);
            }
        }
        p = e ? e + 1 : NULL;
    }
    if (last_recenter[0]) {
        send_text(s, "LastRecenterHead: ");
        send_text(s, last_recenter);
        send_text(s, "\n");
    }
    free(b);
}

static void headpose(int s) {
    size_t n;
    char *b = dumpsys("sensorservice", &n);
    if (!b) return;
    // 1) 找到 type: android.sensor.head_tracker(37) 那一行，提取传感器名字
    char name[128] = "";
    char *ht = strstr(b, "android.sensor.head_tracker(37)");
    if (ht) {
        char *ls = ht;
        while (ls > b && ls[-1] != '\n') ls--;
        char *rp = strchr(ls, ')');
        char *bar = strchr(ls, '|');
        if (rp && bar && rp < bar) {
            rp++;
            while (rp < bar && (*rp == ' ' || *rp == '\t')) rp++;
            while (bar > rp && (bar[-1] == ' ' || bar[-1] == '\t')) bar--;
            size_t len = (size_t)(bar - rp);
            if (len > 0 && len < sizeof name) {
                memcpy(name, rp, len);
                name[len] = 0;
            }
        }
    }
    if (!name[0]) { free(b); return; }
    char line[256];
    snprintf(line, sizeof line, "name=%s\n", name);
    send_text(s, line);

    // 2) 找到 "<name>: last " 区块，取最后一条事件（最新时间戳）
    char hdr[160];
    snprintf(hdr, sizeof hdr, "%s: last ", name);
    char *sec = strstr(b, hdr);
    if (sec) {
        char *p = strchr(sec, '\n');
        char *last = NULL;
        for (int i = 0; p && *p && i < 24; i++) {
            p++;
            if (*p != ' ' && *p != '\t') break;
            char *e = strchr(p, '\n');
            if (strstr(p, "ts=") && strchr(p, ')')) last = p;
            p = e;
        }
        if (last) {
            char *e = strchr(last, '\n');
            if (e) *e = 0;
            char *ts = strstr(last, "ts=");
            char *rp = strchr(last, ')');
            double tsv = ts ? strtod(ts + 3, NULL) : 0.0;
            if (rp) {
                float v[6] = {0};
                if (sscanf(rp + 1, " %f , %f , %f , %f , %f , %f",
                           &v[0], &v[1], &v[2], &v[3], &v[4], &v[5]) >= 3) {
                    snprintf(line, sizeof line, "pose=%.6f %.4f %.4f %.4f %.4f %.4f %.4f\n",
                             tsv, v[0], v[1], v[2], v[3], v[4], v[5]);
                    send_text(s, line);
                }
            }
        }
    }
    free(b);
}

static int audio_name(const char *path) {
    static const char *ext[] = {"flac", "mp3", "m4a", "m4b", "mp4", "mkv", "mka", "webm", "mov", "ts", "m2ts", "wav", "wave", "ec3", "eac3",
        "ac3", "ac4", "ogg", "oga", "opus", "aac", "ape", "dsf", "dff", "wv", "tta", "aif", "aiff", "caf", "alac", "wma", "mlp", "thd", "dts", "mp2", "amr", NULL};
    if (strncmp(path, MUSIC, sizeof MUSIC - 1) && (strncmp(path, "/mnt/", 5) || !strncmp(path, "/mnt/expand/", 12)) && strncmp(path, "/data/media/", 12)) return 0;
    const char *d = strrchr(path, '.');
    if (!d) return 0;
    for (int i = 0; ext[i]; i++) if (!strcasecmp(d + 1, ext[i])) return 1;
    return 0;
}

// 这个描述符是公共存储里的音频文件吗
static int audio_fd(int pid, int fd, struct stat *st, char link[64]) {
    char path[1024];
    snprintf(link, 64, "/proc/%d/fd/%d", pid, fd);
    ssize_t n = readlink(link, path, sizeof path - 1);
    if (n <= 0) return 0;
    path[n] = 0;
    return audio_name(path) && !stat(link, st) && S_ISREG(st->st_mode);
}

static void list_files(int s, int pid) {
    char dir[64], link[64];
    if (pid <= 1) return;
    snprintf(dir, sizeof dir, "/proc/%d/fd", pid);
    DIR *d = opendir(dir);
    if (!d) return;
    struct dirent *e;
    int count = 0;
    while (count < 32 && (e = readdir(d))) {
        if (!isdigit((unsigned char)e->d_name[0])) continue;
        struct stat st;
        int fd = atoi(e->d_name);
        if (!audio_fd(pid, fd, &st, link)) continue;
        long long pos = 0;
        char info[64], line[128];
        snprintf(info, sizeof info, "/proc/%d/fdinfo/%d", pid, fd);
        FILE *f = fopen(info, "re");
        if (f) { if (fscanf(f, "pos: %lld", &pos) != 1) pos = 0; fclose(f); }
        snprintf(line, sizeof line, "%d %d %llu %lld %lld\n", pid, fd, (unsigned long long)st.st_ino, (long long)st.st_size, pos);
        send_text(s, line);
        count++;
    }
    closedir(d);
}

static void give_file(int s, int pid, int fd, unsigned long long ino) {
    struct stat st;
    char link[64];
    if (pid <= 1 || fd < 0 || !audio_fd(pid, fd, &st, link) || (unsigned long long)st.st_ino != ino) { send_text(s, "gone\n"); return; }
    // 重新打开一份，读的位置和播放器互不影响
    int f = open(link, O_RDONLY | O_CLOEXEC | O_NONBLOCK);
    struct stat now;
    if (f < 0 || fstat(f, &now) || now.st_ino != st.st_ino || !S_ISREG(now.st_mode)) { if (f >= 0) close(f); send_text(s, "denied\n"); return; }
    char c[CMSG_SPACE(sizeof(int))] = {0}, ok[] = "ok\n";
    struct iovec v = {ok, 3};
    struct msghdr m = {.msg_iov = &v, .msg_iovlen = 1, .msg_control = c, .msg_controllen = sizeof c};
    struct cmsghdr *h = CMSG_FIRSTHDR(&m);
    h->cmsg_level = SOL_SOCKET;
    h->cmsg_type = SCM_RIGHTS;
    h->cmsg_len = CMSG_LEN(sizeof(int));
    memcpy(CMSG_DATA(h), &f, sizeof f);
    sendmsg(s, &m, MSG_NOSIGNAL);
    close(f);
}

static pid_t bridge_pid = 0;

static void reap_bridge(int kill_old) {
    if (bridge_pid <= 0) return;
    if (waitpid(bridge_pid, NULL, WNOHANG) > 0) {
        bridge_pid = 0;
        return;
    }
    if (kill_old) {
        kill(bridge_pid, SIGTERM);
        for (int i = 0; i < 20; i++) {
            if (waitpid(bridge_pid, NULL, WNOHANG) > 0) {
                bridge_pid = 0;
                return;
            }
            struct timespec ts = {0, 20000000};
            nanosleep(&ts, NULL);
        }
        kill(bridge_pid, SIGKILL);
        waitpid(bridge_pid, NULL, 0);
        bridge_pid = 0;
    }
}

static void spatial_bridge(int s) {
    reap_bridge(1);
    pid_t p = fork();
    if (p < 0) return;
    if (p == 0) {
        struct timeval z = {0, 0};
        setsockopt(s, SOL_SOCKET, SO_RCVTIMEO, &z, sizeof z);
        setsockopt(s, SOL_SOCKET, SO_SNDTIMEO, &z, sizeof z);
        int devnull = open("/dev/null", O_RDWR);
        dup2(s, STDIN_FILENO);
        dup2(s, STDOUT_FILENO);
        if (devnull >= 0) {
            dup2(devnull, STDERR_FILENO);
            close(devnull);
        }
        close(s);
        char cp[512];
        snprintf(cp, sizeof cp, "CLASSPATH=%s", dex);
        char *argv[] = {APP_PROCESS, "/system/bin", "org.lunaris.dolby.info.SpatialBridge", NULL};
        extern char **environ;
        char *env[64];
        int n = 0;
        for (char **e = environ; *e && n < 62; e++) if (strncmp(*e, "CLASSPATH=", 10)) env[n++] = *e;
        env[n++] = cp;
        env[n] = NULL;
        execve(argv[0], argv, env);
        _exit(127);
    }
    bridge_pid = p;
}

static void quiet(int s, unsigned uid) {
    char cp[512], id[16];
    snprintf(cp, sizeof cp, "CLASSPATH=%s", dex);
    snprintf(id, sizeof id, "%u", uid);
    char *argv[] = {APP_PROCESS, "/system/bin", "org.lunaris.dolby.info.QuietChannel", id, NULL};
    extern char **environ;
    char *env[64];
    int n = 0;
    for (char **e = environ; *e && n < 62; e++) if (strncmp(*e, "CLASSPATH=", 10)) env[n++] = *e;
    env[n++] = cp;
    env[n] = NULL;
    size_t len;
    char *b = run(argv, env, &len, 8000);
    if (b) send_all(s, b, len);
    free(b);
}

static void serve(int s) {
    struct ucred who;
    socklen_t wl = sizeof who;
    struct stat st;
    if (getsockopt(s, SOL_SOCKET, SO_PEERCRED, &who, &wl) || stat(APP_DATA, &st) || who.uid != st.st_uid) return;
    struct timeval t = {3, 0};
    setsockopt(s, SOL_SOCKET, SO_RCVTIMEO, &t, sizeof t);
    setsockopt(s, SOL_SOCKET, SO_SNDTIMEO, &t, sizeof t);
    char q[80];
    size_t n = 0;
    while (n < sizeof q - 1) {
        ssize_t k = recv(s, q + n, sizeof q - 1 - n, 0);
        if (k <= 0) return;
        n += (size_t)k;
        if (memchr(q, '\n', n)) break;
    }
    q[n] = 0;
    char *e = strchr(q, '\n');
    if (!e) return;
    *e = 0;
    int pid, fd;
    unsigned long long ino;
    char end;
    if (!strcmp(q, "flinger")) send_dump(s, "media.audio_flinger");
    else if (!strcmp(q, "codecs")) codecs(s);
    else if (!strcmp(q, "extractor")) extractor(s);
    else if (!strcmp(q, "bluetooth")) bluetooth(s);
    else if (!strcmp(q, "spatial")) spatial(s);
    else if (!strcmp(q, "headpose")) headpose(s);
    else if (!strcmp(q, "spatial_bridge")) spatial_bridge(s);
    else if (!strcmp(q, "quiet")) quiet(s, who.uid);
    else if (sscanf(q, "files %d%c", &pid, &end) == 1) {
        list_files(s, pid);
        list_files(s, service_pid("media"));
        list_files(s, service_pid("mediaextractor"));
    } else if (sscanf(q, "open %d %d %llu%c", &pid, &fd, &ino, &end) == 3) give_file(s, pid, fd, ino);
}

int main(int argc, char **argv) {
    dex = argc > 1 ? argv[1] : "/dev/null";
    signal(SIGPIPE, SIG_IGN);
    umask(077);
    int l = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
    struct sockaddr_un a = {.sun_family = AF_UNIX};
    size_t n = strlen(SOCKET_NAME);
    memcpy(a.sun_path + 1, SOCKET_NAME, n);       // 第一个字节是 0：抽象名字，不建文件
    if (l < 0 || bind(l, (struct sockaddr *)&a, (socklen_t)(offsetof(struct sockaddr_un, sun_path) + 1 + n)) || listen(l, 4)) {
        perror("socket");
        return 1;
    }
    for (;;) {
        reap_bridge(0);
        int s = accept4(l, NULL, NULL, SOCK_CLOEXEC);
        if (s < 0) {
            if (errno == EINTR || errno == ECONNABORTED) continue;
            perror("accept");
            return 1;
        }
        serve(s);
        close(s);
    }
}
