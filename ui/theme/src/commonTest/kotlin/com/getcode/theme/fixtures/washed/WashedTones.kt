// From docs/specs/appearance-tray-and-device-colors.md (flipcash-client-orchestrator), section
// "Vectors": the washed palette behind V12, whose dark column repairs sentMuted. Self-contained, with
// no imports, because :apps:flipcash:shared:chat-ui compiles this directory, and only this file, into
// its host tests as well.
package com.getcode.theme.fixtures.washed

/** The washed palette, T0 to T100, as ARGB. */
internal val WashedTones: List<Long> = listOf(
    0xFF003258, 0xFF124470, 0xFF2B5784, 0xFF406B98, 0xFF557FAE, 0xFF6A94C4, 0xFF80A9DA,
    0xFF95BFF1, 0xFFB3D4FF, 0xFFDBE9FF, 0xFFEEF4FF, 0xFFFEFCFF, 0xFFFFFFFF,
)
