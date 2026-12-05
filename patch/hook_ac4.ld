ENTRY(hook_entry)
SECTIONS
{
    . = 0x2e25c0;
    .text : { *(.text.entry) *(.text .text.*) . = ALIGN(4); *(.rodata.str*) *(.rodata .rodata.*) . = ALIGN(4); }
    /DISCARD/ : { *(.comment) *(.note .note.*) *(.eh_frame .eh_frame_hdr) *(.data .data.* .bss .bss.*) }
}
orig_query_mem = 0x2dc6c0;
orig_decode = 0x2dc730;
orig_get_oamd = 0x234164;
orig_processac4output = 0x2cf680;
log_print = 0x2dc550;
sys_prop_get = 0x2e2580;
client_open = 0x2cf384;
client_close = 0x2cf568;
memcpy = 0x2dcf00;
memset = 0x2dcf10;
