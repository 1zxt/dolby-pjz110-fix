ENTRY(nuplayer_spat)
SECTIONS
{
    . = 0x17e580;
    .text : { *(.text) }
    /DISCARD/ : { *(.comment) *(.note .note.*) *(.data .bss) }
}
property_get_int32 = 0x17c650;
