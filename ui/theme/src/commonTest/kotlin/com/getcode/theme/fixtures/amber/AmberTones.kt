// From docs/specs/appearance-tray-and-device-colors.md (flipcash-client-orchestrator), section
// "Vectors": the amber palette behind V1 and V2. Self-contained, with no imports, because
// :apps:flipcash:shared:chat-ui compiles this directory, and only this file, into its host tests as well.
package com.getcode.theme.fixtures.amber

/** The amber palette, T0 to T100, as ARGB. */
internal val AmberTones: List<Long> = listOf(
    0xFF000000, 0xFF261A00, 0xFF3F2E00, 0xFF5B4300, 0xFF775A0B, 0xFF937225, 0xFFAF8C3D,
    0xFFCBA654, 0xFFE9C16C, 0xFFFFDF9E, 0xFFFFEFD4, 0xFFFFFBFF, 0xFFFFFFFF,
)
