/* 在电脑上（WSL）检查 hook.c 的设备换算和调用顺序。gcc -O2 test_hook.c && ./a.out */
#include <stdio.h>
#include <string.h>
#include <stdlib.h>
#define LOCAL
#include <stdint.h>
const char dap_ctx_vtable[8];
static int orig_calls;
#include "hook.c"
int32_t orig_set_output_device(void *self, const struct dev_vec *v) { (void)self; (void)v; orig_calls++; return 7; }

static uint32_t got_code, got_size, got_dev; static int cmd_calls;
static int32_t fake_command(void *self, uint32_t code, uint32_t size, void *data, uint32_t *rs, void *r)
{ (void)self; (void)rs; (void)r; cmd_calls++; got_code = code; got_size = size; got_dev = *(uint32_t *)data; return 0; }
static struct effect_itf itf = { 0, fake_command };
static struct effect_itf *handle = &itf;

static void mk(struct aidl_dev *d, int type, const char *conn) {
    memset(d, 0, sizeof *d); d->type = type;
    size_t n = strlen(conn);
    if (n <= 22) { d->str[0] = (unsigned char)(n << 1); memcpy(d->str + 1, conn, n); }
    else { char *p = strdup(conn); size_t cap = 48 | 1; memcpy(d->str, &cap, 8); memcpy(d->str + 8, &n, 8); memcpy(d->str + 16, &p, 8); }
}
static unsigned char obj[0x200];
static int fails;
static void run(const char *name, int n, const int *types, const char **conns, uint32_t want, int as_dolby) {
    struct aidl_dev devs[4];
    for (int i = 0; i < n; i++) mk(&devs[i], types[i], conns[i]);
    struct dev_vec v = { devs, devs + n, devs + n };
    memset(obj, 0, sizeof obj);
    const void *vt = as_dolby ? (const void *)dap_ctx_vtable : (const void *)"x";
    memcpy(obj, &vt, 8);
    void *h = &handle; memcpy(obj + 0x1e0, &h, 8);
    orig_calls = cmd_calls = 0; got_dev = got_code = got_size = 0;
    int32_t r = hook_set_output_device(obj, &v);
    int ok = r == 7 && orig_calls == 1 && (want ? (cmd_calls == 1 && got_code == 9 && got_size == 4 && got_dev == want) : cmd_calls == 0);
    printf("%s  %-28s -> 0x%08x (calls %d)\n", ok ? "通过" : "失败", name, got_dev, cmd_calls);
    if (!ok) fails++;
}
int main(void) {
    run("扬声器", 1, (int[]){140}, (const char*[]){""}, 0x2, 1);
    run("听筒", 1, (int[]){141}, (const char*[]){""}, 0x1, 1);
    run("蓝牙 A2DP", 1, (int[]){133}, (const char*[]){"bt-a2dp"}, 0x80, 1);
    run("蓝牙耳机 A2DP", 1, (int[]){136}, (const char*[]){"bt-a2dp"}, 0x80, 1);
    run("蓝牙 LE 耳机", 1, (int[]){137}, (const char*[]){"bt-le"}, 0x80, 1);
    run("蓝牙通话 SCO", 1, (int[]){137}, (const char*[]){"bt-sco"}, 0x80, 1);
    run("有线耳机（带麦）", 1, (int[]){137}, (const char*[]){"analog"}, 0x4, 1);
    run("有线耳机", 1, (int[]){136}, (const char*[]){"analog"}, 0x8, 1);
    run("USB 耳机", 1, (int[]){137}, (const char*[]){"usb"}, 0x4000000, 1);
    run("USB 设备", 1, (int[]){133}, (const char*[]){"usb"}, 0x4000, 1);
    run("HDMI", 1, (int[]){133}, (const char*[]){"hdmi"}, 0x400, 1);
    run("投屏", 1, (int[]){143}, (const char*[]){"virtual"}, 0x8000, 1);
    run("长连接名（堆上字符串）", 1, (int[]){133}, (const char*[]){"bt-a2dp-a-very-long-name-xx"}, 0x80, 1);
    run("扬声器+蓝牙", 2, (int[]){140,133}, (const char*[]){"","bt-a2dp"}, 0x82, 1);
    run("未知设备", 1, (int[]){129}, (const char*[]){""}, 0, 1);
    run("空列表", 0, (int[]){0}, (const char*[]){""}, 0, 1);
    run("不是杜比对象", 1, (int[]){133}, (const char*[]){"bt-a2dp"}, 0, 0);
    /* 没有旧接口句柄时不调用 */
    { struct aidl_dev d; mk(&d, 133, "bt-a2dp"); struct dev_vec v = { &d, &d + 1, &d + 1 };
      memset(obj, 0, sizeof obj); const void *vt = dap_ctx_vtable; memcpy(obj, &vt, 8);
      cmd_calls = 0; int32_t r = hook_set_output_device(obj, &v);
      int ok = r == 7 && cmd_calls == 0; printf("%s  %-28s\n", ok ? "通过" : "失败", "没有句柄"); if (!ok) fails++; }
    printf("合计：失败 %d\n", fails);
    return fails != 0;
}
