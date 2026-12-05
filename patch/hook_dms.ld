ENTRY(hook_get_int_params)
SECTIONS
{
    . = 0xf280;
    .text : { *(.text.hook_get_int_params) *(.text .text.*) *(.rodata .rodata.*) . = ALIGN(4); }
    /DISCARD/ : { *(.comment) *(.note .note.*) *(.eh_frame .eh_frame_hdr) *(.data .data.* .bss .bss.*) }
}
orig_get_int_params = 0x9250;
hidl_connect = 0xbafc;
hidl_get_int_param = 0xc508;
sys_prop_get = 0xf1f0;
g_hidl = 0x140b0;
g_skip = 0x140b8;
