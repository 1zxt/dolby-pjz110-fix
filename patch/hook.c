/*
 * 给 libswdapaidl.so 加一段代码：系统告诉杜比音效“声音换到哪个设备”时，
 * 除了原来的“记下来”，再把设备转告给杜比音效核心 libswdap.so
 * （旧接口的 EFFECT_CMD_SET_DEVICE）。核心收到后会换成该设备的调音，
 * 并告诉杜比管理服务当前设备。
 *
 * 只用相对寻址，链接到库里一段空白处（地址见 hook.ld）。
 */
#include <stddef.h>
#include <stdint.h>

/* aidl::android::media::audio::common::AudioDeviceDescription，32 字节 */
struct aidl_dev {
    int32_t type;            /* AudioDeviceType */
    int32_t pad;
    unsigned char str[24];   /* std::string connection（libc++ 布局） */
};
struct dev_vec { const struct aidl_dev *begin, *end, *cap; };

/* 旧接口 effect_interface_s */
struct effect_itf {
    int32_t (*process)(void *self, void *in, void *out);
    int32_t (*command)(void *self, uint32_t code, uint32_t size, void *data,
                       uint32_t *reply_size, void *reply);
};

/* 由 hook.ld 给出库里的原地址；hidden 让编译器只用相对寻址，不经全局偏移表 */
#ifndef LOCAL
#define LOCAL __attribute__((visibility("hidden")))
#endif
extern LOCAL int32_t orig_set_output_device(void *self, const struct dev_vec *v);
extern LOCAL const char dap_ctx_vtable[];

#define OUT_ACCESSORY 130
#define OUT_HEADSET 137
#define OUT_SPEAKER 140
#define OUT_SPEAKER_EARPIECE 141
#define OUT_SPEAKER_SAFE 142
#define OUT_TELEPHONY_TX 144
#define EFFECT_CMD_SET_DEVICE 9
#define CTX_LEGACY_HANDLE 0x1e0   /* DolbyDapContext 里旧接口句柄的位置 */

/* 新接口的设备描述 -> 旧接口设备号（只需分清杜比用到的几类） */
static uint32_t legacy_device(const struct aidl_dev *d)
{
    const unsigned char *s = d->str;
    size_t n;
    const char *p;
    if (s[0] & 1) {
        n = *(const size_t *)(s + 8);
        p = *(const char *const *)(s + 16);
    } else {
        n = s[0] >> 1;
        p = (const char *)(s + 1);
    }
    int32_t t = d->type;
    if (n == 0) {
        if (t == OUT_SPEAKER) return 0x2;
        if (t == OUT_SPEAKER_EARPIECE) return 0x1;
        if (t == OUT_SPEAKER_SAFE) return 0x400000;
        if (t == OUT_TELEPHONY_TX) return 0x10000;
        return 0;
    }
    switch (p[0]) {
    case 'b': return (n > 1 && p[1] == 't') ? 0x80 : 0x1000000; /* bt-a2dp/bt-le/bt-sco；bus */
    case 'u': return t == OUT_HEADSET ? 0x4000000 : (t == OUT_ACCESSORY ? 0x2000 : 0x4000);
    case 'a': return t == OUT_HEADSET ? 0x4 : 0x8;              /* 有线耳机 */
    case 'h': return 0x400;                                     /* hdmi */
    case 'v': return 0x8000;                                    /* 投屏 */
    case 'w': return 0x8000000;                                 /* 助听器 */
    case 's': return 0x80000;                                   /* spdif */
    case 'i': return 0x800000;                                  /* ip */
    }
    return 0;
}

int32_t hook_set_output_device(void *self, const struct dev_vec *v)
{
    int32_t ret = orig_set_output_device(self, v);
    if (*(const void *const *)self != (const void *)dap_ctx_vtable)
        return ret;                      /* 不是杜比音效的对象：只做原来的事 */
    uint32_t dev = 0;
    for (const struct aidl_dev *d = v->begin; d != v->end; ++d)
        dev |= legacy_device(d);
    if (dev == 0)
        return ret;
    struct effect_itf **h = *(struct effect_itf ***)((char *)self + CTX_LEGACY_HANDLE);
    if (h && *h && (*h)->command)
        (*h)->command(h, EFFECT_CMD_SET_DEVICE, sizeof dev, &dev, 0, 0);
    return ret;
}
