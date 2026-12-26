ENTRY(nuplayer16_spat)
SECTIONS
{
    . = 0x1819a0;
    .text : { *(.text) }
    /DISCARD/ : { *(.comment) *(.note .note.*) *(.data .bss) }
}
property_get_int32 = 0x17fa48;
