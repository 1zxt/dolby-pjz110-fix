/* 在电脑上（WSL）检查 hook_dms.c 的逻辑。gcc -O2 test_hook_dms.c && ./a.out */
#include <stdio.h>
#include <string.h>
#define LOCAL
#include "hook_dms.c"
void *g_hidl; uint32_t g_skip;
static char cfg_mem[0x100] __attribute__((aligned(8))); static const char *cfg; static const char *prop; static int prop_calls; static void *self_;
static int orig_calls, conn_calls, ask_calls, fails;
static int32_t orig_ret, ask_ret; static int64_t ask_val; static void *conn_obj, *asked_hal; static int32_t asked_key;
static int64_t aidl_vals[16]; static long aidl_n;
int32_t orig_get_int_params(void *self, const struct ivec *k, struct lvec *o)
{ (void)self; (void)k; orig_calls++; memcpy(o->begin, aidl_vals, sizeof(int64_t) * aidl_n); o->end = o->begin + aidl_n; return orig_ret; }
struct hal_ptr hidl_connect(void) { conn_calls++; struct hal_ptr p = { conn_obj, conn_obj, 0 }; return p; }
int32_t hidl_get_int_param(void *h, int32_t k, int64_t *o)
{ ask_calls++; asked_hal = h; asked_key = k; if (ask_ret == 0) *o = ask_val; return ask_ret; }

int sys_prop_get(const char *n, char *v) { prop_calls++; if (strcmp(n, "debug.mio.dolby.spat")) return 0; strcpy(v, prop); return (int)strlen(prop); }
#define SPKM KEY_SPKM
#define SPKP 0x53504b50
#define CHCT 0x43484354
static const int32_t share[8] = { SPKM, SPKP, KEY_ADEV, CHCT, 0x4441504f, 0x4445414d, 0x41504d4f, 0x53504141 };
static int64_t buf[16];
static char hal1, hal2;
static void reset(void)
{
    g_hidl = 0; g_skip = 0; orig_calls = conn_calls = ask_calls = 0; orig_ret = ask_ret = 0; ask_val = 0x80;
    conn_obj = &hal1; asked_hal = 0; asked_key = 0; aidl_n = 8;
    for (int i = 0; i < 16; i++) aidl_vals[i] = 100 + i;
    aidl_vals[2] = 2;
    memset(buf, 0, sizeof buf);
    self_ = (void *)0x500; prop = ""; prop_calls = 0; memset(cfg_mem, 0, sizeof cfg_mem); cfg = cfg_mem;
    *(void **)(cfg_mem + CFG_HAL) = self_; *(int32_t *)(cfg_mem + CFG_MAX_CH) = -1; *(int32_t *)(cfg_mem + CFG_TYPE) = 6;
}
static int32_t call(const int32_t *keys, int n)
{
    struct ivec k = { keys, keys + n, keys + n }; struct lvec o = { buf, buf, buf + 16 };
    return hook_body(self_, &k, &o, cfg);
}
/* 除了第 skip 格以外，答案都应与 AIDL 原样一致 */
static int same_but(int skip) { for (int i = 0; i < aidl_n; i++) if (i != skip && buf[i] != aidl_vals[i]) return 0; return 1; }
static void ok(const char *name, int c) { printf("%s  %s\n", c ? "通过" : "失败", name); if (!c) fails++; }

int main(void)
{
    static const int64_t good[6] = { 0x2, 0x8, 0x80, 0x400, 0x4000, 0x8000 };
    static const char *gn[6] = { "扬声器", "有线耳机", "蓝牙", "HDMI", "USB", "投屏" };
    char t[96];
    for (int i = 0; i < 6; i++) {
        reset(); ask_val = good[i]; int32_t r = call(share, 8);
        sprintf(t, "设备换成%s", gn[i]);
        ok(t, r == 0 && buf[2] == good[i] && same_but(2) && orig_calls == 1 && asked_key == KEY_ADEV && asked_hal == &hal1);
    }
    static const int64_t bad[6] = { 0, -1, 0x82, 0x1, 0x100000080LL, 0x40000000 };
    for (int i = 0; i < 6; i++) {
        reset(); ask_val = bad[i]; call(share, 8);
        sprintf(t, "不认识的设备 0x%llx：保持原答案", (unsigned long long)bad[i]);
        ok(t, buf[2] == 2 && same_but(-1));
    }
    /* AC4 启动要的 16 字节：两次单独问，不碰 HIDL */
    { reset(); int32_t k = 0x42425f48; aidl_n = 1; aidl_vals[0] = 0x1122334455667788; int32_t r = call(&k, 1);
      ok("AC4 启动数据（前一半）原样", r == 0 && buf[0] == 0x1122334455667788 && conn_calls == 0 && ask_calls == 0); }
    { reset(); int32_t k = 0x42425f4c; aidl_n = 1; aidl_vals[0] = -2; int32_t r = call(&k, 1);
      ok("AC4 启动数据（后一半）原样", r == 0 && buf[0] == -2 && conn_calls == 0 && ask_calls == 0); }
    { reset(); int32_t k = KEY_ADEV; aidl_n = 1; aidl_vals[0] = 2; call(&k, 1); ok("单独问设备也换", buf[0] == 0x80); }
    { reset(); int32_t k[3] = { SPKM, SPKP, CHCT }; aidl_n = 3; call(k, 3); ok("没问设备：不碰 HIDL", same_but(-1) && conn_calls == 0 && ask_calls == 0); }
    { reset(); aidl_n = 0; call(share, 0); ok("空问题：不碰 HIDL", conn_calls == 0 && ask_calls == 0); }
    { reset(); orig_ret = -19; int32_t r = call(share, 8); ok("AIDL 出错：原样返回", r == -19 && conn_calls == 0 && buf[2] == 2); }
    { reset(); aidl_n = 5; call(share, 8); ok("AIDL 答案个数不对：不改", same_but(-1) && conn_calls == 0); }
    { reset(); aidl_n = 0; call(share, 8); ok("AIDL 没有答案：不改", conn_calls == 0 && ask_calls == 0); }
    /* 只连一次 */
    { reset(); for (int i = 0; i < 100; i++) call(share, 8); ok("问 100 次只连 1 次", conn_calls == 1 && ask_calls == 100); }
    /* 连不上：每隔 500 次才重试，答案保持原样 */
    { reset(); conn_obj = 0; int good2 = 1;
      for (int i = 0; i < 501; i++) { call(share, 8); good2 &= buf[2] == 2 && same_but(-1); }
      int c1 = conn_calls; call(share, 8);
      ok("连不上：跳过 500 次再试", good2 && c1 == 1 && conn_calls == 2 && ask_calls == 0);
      conn_obj = &hal2; for (int i = 0; i < 501; i++) call(share, 8);
      ok("后来连上了：自动恢复", buf[2] == 0x80 && asked_hal == &hal2); }
    /* 服务断开再恢复 */
    { reset(); call(share, 8); ask_ret = (int32_t)0x80000002; int32_t r = call(share, 8);
      ok("服务断开：用原答案，不报错", r == 0 && buf[2] == 2 && same_but(-1) && g_hidl == 0);
      ask_ret = 0; conn_obj = &hal2; int c = conn_calls; for (int i = 0; i < 500; i++) call(share, 8);
      ok("断开后先等一会儿", conn_calls == c && buf[2] == 2);
      call(share, 8); ok("断开后自动重连", conn_calls == c + 1 && buf[2] == 0x80 && asked_hal == &hal2); }
    /* 空间音频 */
    struct { const char *n, *prop; int type, max; int64_t hidl, dev, spkm; } sp[] = {
        { "没有标记：照旧", "", 6, -1, 2, 2, 100 }, { "标记 0：照旧", "0", 6, -1, 2, 2, 100 },
        { "AC4，耳机正在处理：不加环绕", "2", 6, -1, 2, 2, 1 }, { "AC4，处理中但设备还是蓝牙：也不加", "2", 6, -1, 0x80, 2, 1 },
        { "AC4，扬声器正在处理：不加环绕", "3", 6, -1, 2, 2, 1 }, { "AC4，开着没处理：按耳机", "1", 6, -1, 2, 0x80, 100 },
        { "AC4，开着没处理，已是蓝牙：不变", "1", 6, -1, 0x80, 0x80, 100 }, { "AC4，开着没处理，USB：不变", "1", 6, -1, 0x4000, 0x4000, 100 },
        { "AC4，正在处理但接 HDMI：不动", "2", 6, -1, 0x400, 0x400, 100 }, { "AC4，正在处理但投屏：不动", "2", 6, -1, 0x8000, 0x8000, 100 },
        { "E-AC3 双声道（没说声道数）：不加环绕", "2", 1, -1, 2, 2, 1 }, { "E-AC3 双声道（要 2 声道）：不加环绕", "2", 1, 2, 2, 2, 1 },
        { "E-AC3 要 6 声道：不动", "2", 1, 6, 2, 2, 100 }, { "E-AC3 要 8 声道：不动", "2", 1, 8, 2, 2, 100 },
        { "E-AC3 要 12 声道，刚启动：不动", "2", 1, 12, 2, 2, 100 }, { "E-AC3 12 声道：不动", "2", 5, 12, 2, 2, 100 },
        { "E-AC3 12 声道，开着没处理：不动", "1", 5, 12, 2, 2, 100 }, { "别的类型 0", "2", 0, -1, 2, 2, 100 },
        { "别的类型 3", "2", 3, -1, 2, 2, 100 }, { "别的类型 -1", "2", -1, -1, 2, 2, 100 },
        { "标记 4：不认", "4", 6, -1, 2, 2, 100 }, { "标记 12：不认", "12", 6, -1, 2, 2, 100 }, { "标记 x：不认", "x", 6, -1, 2, 2, 100 } };
    for (unsigned i = 0; i < sizeof sp / sizeof *sp; i++) {
        reset(); prop = sp[i].prop; ask_val = sp[i].hidl;
        *(int32_t *)(cfg_mem + CFG_TYPE) = sp[i].type; *(int32_t *)(cfg_mem + CFG_MAX_CH) = sp[i].max;
        int32_t r = call(share, 8), same = 1;
        for (int k = 0; k < 8; k++) if (k != 0 && k != 2 && buf[k] != aidl_vals[k]) same = 0;
        ok(sp[i].n, r == 0 && same && buf[2] == sp[i].dev && buf[0] == sp[i].spkm);
    }
    { reset(); prop = "2"; conn_obj = 0; call(share, 8); ok("连不上 HIDL：空间音频照样处理", buf[2] == 2 && buf[0] == 1); }
    { reset(); prop = "2"; cfg = 0; call(share, 8); ok("没有解码器设置：不动", buf[0] == 100 && prop_calls == 0); }
    { reset(); prop = "2"; cfg = cfg_mem + 4; call(share, 8); ok("解码器设置没对齐：不动", buf[0] == 100 && prop_calls == 0); }
    { reset(); prop = "2"; self_ = (void *)0x508; call(share, 8); ok("解码器设置对不上：不动", buf[0] == 100 && prop_calls == 0); }
    { reset(); prop = "2"; int32_t k[2] = { KEY_ADEV, CHCT }; aidl_n = 2; aidl_vals[0] = 2; call(k, 2); ok("没问单声道：只换设备", buf[0] == 0x80 && buf[1] == aidl_vals[1] && prop_calls == 0); }
    { reset(); prop = "2"; int32_t k[2] = { SPKM, KEY_ADEV }; aidl_n = 2; call(k, 2); ok("顺序不同也行", buf[0] == 1 && buf[1] == 2); }
    { reset(); prop = "2"; orig_ret = -19; call(share, 8); ok("AIDL 出错：不查标记", prop_calls == 0); }
    printf("合计：失败 %d\n", fails);
    return fails != 0;
}
