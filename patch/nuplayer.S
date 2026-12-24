// 给 PKR110 的系统播放器（libmediaplayerservice.so）加一小段，只改内存，不改文件。
// 原来放 E-AC3 时，只有应用通知过“空间音频已打开”才要 12 声道；
// 这台手机用 OPPO 的空间音频，安卓不发这个通知。这里改成：
// 通知过，或者 spat.sh 的标记是 1 或 2（耳机空间音频开着），都算打开。
// PKR110 原厂库的 property_get_int32 在 PLT 0x17c4a8（见 nuplayer.ld）。
// x27 是播放器自己；结果放 w8，和被替换的那条指令一样。
    .text
    .globl nuplayer_spat
nuplayer_spat:
    stp x29, x30, [sp, #-16]!
    mov x29, sp
    adr x0, name
    mov w1, #0
    bl property_get_int32
    sub w8, w0, #1
    cmp w8, #2
    cset w8, lo
    ldrb w9, [x27, #0x241]
    orr w8, w8, w9
    ldp x29, x30, [sp], #16
    ret
name:
    .asciz "debug.mio.dolby.spat"
    .balign 4
