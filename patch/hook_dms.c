/*
 * 给 libdmshal_dolby.so 加一段代码，解码器问设置时改两处答案：
 *
 * 1. 问“现在用什么设备”：答案改从杜比音效用的那个管理服务（HIDL）取，因为只有它知道换了设备。
 *    问不到，或答案不认识，就用 AIDL 服务原来的答案。
 * 2. 手机自带的空间音频开着、解码器只输出两个声道时（AC4，或没要多声道的 E-AC3）：
 *    - 空间音频正在处理：让解码器不加环绕，免得加两遍。借用解码器自带的“单声道扬声器不加环绕”。
 *    - 空间音频开着但没处理这路声音：按耳机算。否则杜比音效退回扬声器，解码器会错按扬声器算。
 *    输出多声道时不动，交给空间音频处理。
 *
 * 其余问题（包括 AC4 启动要的那 16 字节）照旧由 AIDL 服务回答。
 * 只用相对寻址，链接到库里一段空白处（地址见 hook_dms.ld）。
 */
#include <stddef.h>
#include <stdint.h>

#ifndef LOCAL
#define LOCAL __attribute__((visibility("hidden")))
#endif

struct ivec { const int32_t *begin, *end, *cap; };   /* std::vector<int> */
struct lvec { int64_t *begin, *end, *cap; };         /* std::vector<long> */

/* connectService() 返回 std::shared_ptr（两个指针，经 x8 写回）；多留一格让编译器也用 x8 */
struct hal_ptr { void *obj, *ctl, *unused; };

extern LOCAL int32_t orig_get_int_params(void *self, const struct ivec *keys, struct lvec *out);
extern LOCAL struct hal_ptr hidl_connect(void);
extern LOCAL int32_t hidl_get_int_param(void *hal, int32_t key, int64_t *out);
extern LOCAL int sys_prop_get(const char *name, char *value);
extern LOCAL void *g_hidl;        /* 连好后一直留着，不释放 */
extern LOCAL uint32_t g_skip;     /* 连不上时，先跳过这么多次再试 */

#define KEY_ADEV 0x41444556       /* 'ADEV'：当前设备 */
#define KEY_SPKM 0x53504b4d       /* 'SPKM'：扬声器是不是单声道 */
#define RETRY_AFTER 500

/* 只有 DecDynamicConfig::checkShareConfig 会调用这里，它把自己（解码器的设置）放在 x19 */
#define CFG_MAX_CH 0x14           /* 播放器要的最多声道数；没说是 -1 */
#define CFG_TYPE   0x70           /* 1 是 E-AC3 双声道，5 是 E-AC3 多声道，6 是 AC4 */
#define CFG_HAL    0x88           /* 就是 self，用来确认 x19 没认错 */

/* 解码器里备有设置的设备，别的值一律不采用 */
static int known_device(int64_t d)
{
    return d == 0x2 || d == 0x8 || d == 0x80 || d == 0x400 || d == 0x4000 || d == 0x8000;
}

static int64_t hidl_device(void)
{
    void *hal = __atomic_load_n(&g_hidl, __ATOMIC_ACQUIRE);
    if (!hal) {
        uint32_t skip = __atomic_load_n(&g_skip, __ATOMIC_RELAXED);
        if (skip) {
            __atomic_store_n(&g_skip, skip - 1, __ATOMIC_RELAXED);
            return 0;
        }
        struct hal_ptr p = hidl_connect();
        hal = p.obj;
        if (!hal) {
            __atomic_store_n(&g_skip, RETRY_AFTER, __ATOMIC_RELAXED);
            return 0;
        }
        __atomic_store_n(&g_hidl, hal, __ATOMIC_RELEASE);
    }
    int64_t dev = 0;
    if (hidl_get_int_param(hal, KEY_ADEV, &dev) != 0) {   /* 服务断了：过一会儿重连 */
        __atomic_store_n(&g_skip, RETRY_AFTER, __ATOMIC_RELAXED);
        __atomic_store_n(&g_hidl, (void *)0, __ATOMIC_RELEASE);
        return 0;
    }
    return dev;
}

static int two_channel(const void *self, const char *cfg)
{
    if (!cfg || ((uintptr_t)cfg & 7) || *(const void *const *)(cfg + CFG_HAL) != self)
        return 0;
    int32_t type = *(const int32_t *)(cfg + CFG_TYPE);
    return type == 6 || (type == 1 && *(const int32_t *)(cfg + CFG_MAX_CH) <= 2);
}

/* spat.sh 写的标记：1 耳机空间音频开着但没在处理，2 耳机正在处理，3 扬声器正在处理 */
static int spat_state(void)
{
    char v[92];      /* PROP_VALUE_MAX */
    if (sys_prop_get("debug.mio.dolby.spat", v) != 1)
        return 0;
    return v[0] >= '1' && v[0] <= '3' ? v[0] - '0' : 0;
}

LOCAL int32_t hook_body(void *self, const struct ivec *keys, struct lvec *out, const char *cfg)
{
    int32_t ret = orig_get_int_params(self, keys, out);
    if (ret != 0)
        return ret;
    ptrdiff_t n = keys->end - keys->begin, spkm = -1, adev = -1;
    if (out->end - out->begin != n)
        return ret;
    for (ptrdiff_t i = 0; i < n; i++) {
        if (keys->begin[i] == KEY_ADEV)
            adev = i;
        else if (keys->begin[i] == KEY_SPKM)
            spkm = i;
    }
    if (adev < 0)
        return ret;
    int64_t *dev = &out->begin[adev];
    int64_t d = hidl_device();
    if (known_device(d))
        *dev = d;
    if (spkm < 0 || !two_channel(self, cfg))
        return ret;
    int spat = spat_state();
    if (spat == 0 || *dev == 0x400 || *dev == 0x8000)
        return ret;
    if (spat == 1) {
        if (*dev == 0x2)
            *dev = 0x80;
    } else {
        *dev = 0x2;
        out->begin[spkm] = 1;
    }
    return ret;
}

#ifdef __aarch64__
__attribute__((naked)) int32_t hook_get_int_params(void *self, const struct ivec *keys, struct lvec *out)
{
    __asm__("mov x3, x19\n\tb hook_body");
}
#endif
