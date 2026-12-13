// Generated from docs/specs/appearance-tray-and-device-colors.md (flipcash-client-orchestrator),
// section "Vectors": its palettes, expected roles and repair notes for deriveAccentRoles. Only
// Android computes these roles, so this is not a test-vectors/ parity fixture. Change the spec's
// tables and regenerate; don't edit the hexes here by hand.
package com.getcode.theme

internal object AccentRoleFixtures {

    /** Palettes, T0 to T100, keyed by the spec's palette id. */
    val palettes: Map<String, List<Long>> = mapOf(
        "amber" to listOf(
            0xFF000000, 0xFF261A00, 0xFF3F2E00, 0xFF5B4300, 0xFF775A0B, 0xFF937225, 0xFFAF8C3D,
            0xFFCBA654, 0xFFE9C16C, 0xFFFFDF9E, 0xFFFFEFD4, 0xFFFFFBFF, 0xFFFFFFFF,
        ),
        "olive" to listOf(
            0xFF000000, 0xFF1D1D00, 0xFF323200, 0xFF494900, 0xFF616118, 0xFF7B7A2F, 0xFF959446,
            0xFFB0AF5E, 0xFFCBCB76, 0xFFE8E78F, 0xFFF6F59C, 0xFFFFFBFF, 0xFFFFFFFF,
        ),
        "neutral" to listOf(
            0xFF000000, 0xFF1B1B1B, 0xFF303030, 0xFF474747, 0xFF5E5E5E, 0xFF777777, 0xFF919191,
            0xFFABABAB, 0xFFC6C6C6, 0xFFE2E2E2, 0xFFF1F1F1, 0xFFFCFCFC, 0xFFFFFFFF,
        ),
        "pink" to listOf(
            0xFF000000, 0xFF3B0716, 0xFF561D2A, 0xFF71333F, 0xFF8E4957, 0xFFAB616F, 0xFFC97A88,
            0xFFE794A2, 0xFFFFB2BE, 0xFFFFD9DE, 0xFFFFECEE, 0xFFFFFBFF, 0xFFFFFFFF,
        ),
        "teal" to listOf(
            0xFF000000, 0xFF00201C, 0xFF003731, 0xFF005048, 0xFF006A60, 0xFF2C8479, 0xFF4A9E93,
            0xFF66B9AD, 0xFF82D5C8, 0xFF9EF2E4, 0xFFB4FFF2, 0xFFF2FFFB, 0xFFFFFFFF,
        ),
        "washed" to listOf(
            0xFF003258, 0xFF124470, 0xFF2B5784, 0xFF406B98, 0xFF557FAE, 0xFF6A94C4, 0xFF80A9DA,
            0xFF95BFF1, 0xFFB3D4FF, 0xFFDBE9FF, 0xFFEEF4FF, 0xFFFEFCFF, 0xFFFFFFFF,
        ),
        "flat" to listOf(
            0xFF808080, 0xFF808080, 0xFF808080, 0xFF808080, 0xFF808080, 0xFF808080, 0xFF808080,
            0xFF808080, 0xFF808080, 0xFF808080, 0xFF808080, 0xFF808080, 0xFF808080,
        ),
    )

    /** The role order of [AccentVector.roles], as the spec lists it. */
    val roleOrder: List<AccentRole> = listOf(
        AccentRole.Container, AccentRole.Content, AccentRole.SentFill, AccentRole.SentInset,
        AccentRole.SentText, AccentRole.SentMuted, AccentRole.PillFill, AccentRole.PillRing,
        AccentRole.PillCount, AccentRole.StripFill, AccentRole.StripRing,
    )

    /** V1 to V14. [AccentVector.roles] is null where the spec expects the fixed blue set. */
    val vectors: List<AccentVector> = listOf(
        AccentVector(
            id = 1,
            palette = "amber",
            isDark = false,
            roles = listOf(
                0xFF775A0B, 0xFFFFFFFF, 0xFFFFDF9E, 0xFFFFEFD4, 0xFF261A00, 0xFF5B4300,
                0xFFFFDF9E, 0xFF775A0B, 0xFF5B4300, 0xFFFFDF9E, 0xFF775A0B,
            ),
            repair = AccentRepairNote.None,
            note = "none",
        ),
        AccentVector(
            id = 2,
            palette = "amber",
            isDark = true,
            roles = listOf(
                0xFFE9C16C, 0xFF3F2E00, 0xFF5B4300, 0xFF3F2E00, 0xFFFFDF9E, 0xFFE9C16C,
                0xFF3F2E00, 0xFFE9C16C, 0xFFE9C16C, 0xFF5B4300, 0xFFE9C16C,
            ),
            repair = AccentRepairNote.None,
            note = "none",
        ),
        AccentVector(
            id = 3,
            palette = "olive",
            isDark = false,
            roles = listOf(
                0xFF616118, 0xFFFFFFFF, 0xFFE8E78F, 0xFFF6F59C, 0xFF1D1D00, 0xFF494900,
                0xFFE8E78F, 0xFF616118, 0xFF494900, 0xFFE8E78F, 0xFF616118,
            ),
            repair = AccentRepairNote.None,
            note = "none",
        ),
        AccentVector(
            id = 4,
            palette = "olive",
            isDark = true,
            roles = listOf(
                0xFFCBCB76, 0xFF323200, 0xFF494900, 0xFF323200, 0xFFE8E78F, 0xFFCBCB76,
                0xFF323200, 0xFFCBCB76, 0xFFCBCB76, 0xFF494900, 0xFFCBCB76,
            ),
            repair = AccentRepairNote.None,
            note = "none",
        ),
        AccentVector(
            id = 5,
            palette = "neutral",
            isDark = false,
            roles = listOf(
                0xFF5E5E5E, 0xFFFFFFFF, 0xFFE2E2E2, 0xFFF1F1F1, 0xFF1B1B1B, 0xFF474747,
                0xFFE2E2E2, 0xFF5E5E5E, 0xFF474747, 0xFFE2E2E2, 0xFF5E5E5E,
            ),
            repair = AccentRepairNote.None,
            note = "none",
        ),
        AccentVector(
            id = 6,
            palette = "neutral",
            isDark = true,
            roles = listOf(
                0xFFC6C6C6, 0xFF303030, 0xFF474747, 0xFF303030, 0xFFE2E2E2, 0xFFC6C6C6,
                0xFF303030, 0xFFC6C6C6, 0xFFC6C6C6, 0xFF474747, 0xFFC6C6C6,
            ),
            repair = AccentRepairNote.None,
            note = "none",
        ),
        AccentVector(
            id = 7,
            palette = "pink",
            isDark = false,
            roles = listOf(
                0xFF8E4957, 0xFFFFFFFF, 0xFFFFD9DE, 0xFFFFECEE, 0xFF3B0716, 0xFF71333F,
                0xFFFFD9DE, 0xFF8E4957, 0xFF71333F, 0xFFFFD9DE, 0xFF8E4957,
            ),
            repair = AccentRepairNote.None,
            note = "none",
        ),
        AccentVector(
            id = 8,
            palette = "pink",
            isDark = true,
            roles = listOf(
                0xFFFFB2BE, 0xFF561D2A, 0xFF71333F, 0xFF561D2A, 0xFFFFD9DE, 0xFFFFB2BE,
                0xFF561D2A, 0xFFFFB2BE, 0xFFFFB2BE, 0xFF71333F, 0xFFFFB2BE,
            ),
            repair = AccentRepairNote.None,
            note = "none",
        ),
        AccentVector(
            id = 9,
            palette = "teal",
            isDark = false,
            roles = listOf(
                0xFF006A60, 0xFFFFFFFF, 0xFF9EF2E4, 0xFFB4FFF2, 0xFF00201C, 0xFF005048,
                0xFF9EF2E4, 0xFF006A60, 0xFF005048, 0xFF9EF2E4, 0xFF006A60,
            ),
            repair = AccentRepairNote.None,
            note = "none",
        ),
        AccentVector(
            id = 10,
            palette = "teal",
            isDark = true,
            roles = listOf(
                0xFF82D5C8, 0xFF003731, 0xFF005048, 0xFF003731, 0xFF9EF2E4, 0xFF82D5C8,
                0xFF003731, 0xFF82D5C8, 0xFF82D5C8, 0xFF005048, 0xFF82D5C8,
            ),
            repair = AccentRepairNote.None,
            note = "none",
        ),
        AccentVector(
            id = 11,
            palette = "washed",
            isDark = false,
            roles = listOf(
                0xFF406B98, 0xFFFFFFFF, 0xFFDBE9FF, 0xFFEEF4FF, 0xFF124470, 0xFF406B98,
                0xFFDBE9FF, 0xFF557FAE, 0xFF406B98, 0xFFDBE9FF, 0xFF557FAE,
            ),
            repair = AccentRepairNote.Moved(AccentRole.Container, toTone = 30),
            note = "container to T30",
        ),
        AccentVector(
            id = 12,
            palette = "washed",
            isDark = true,
            roles = listOf(
                0xFFB3D4FF, 0xFF2B5784, 0xFF406B98, 0xFF2B5784, 0xFFDBE9FF, 0xFFDBE9FF,
                0xFF2B5784, 0xFFB3D4FF, 0xFFB3D4FF, 0xFF406B98, 0xFFB3D4FF,
            ),
            repair = AccentRepairNote.Moved(AccentRole.SentMuted, toTone = 90),
            note = "sentMuted to T90",
        ),
        AccentVector(
            id = 13,
            palette = "flat",
            isDark = false,
            roles = null,
            repair = AccentRepairNote.Fallback(AccentRole.Container, AccentRole.Content),
            note = "fallback at container/content",
        ),
        AccentVector(
            id = 14,
            palette = "flat",
            isDark = true,
            roles = null,
            repair = AccentRepairNote.Fallback(AccentRole.Container, AccentRole.Content),
            note = "fallback at container/content",
        ),
    )
}

internal data class AccentVector(
    val id: Int,
    val palette: String,
    val isDark: Boolean,
    val roles: List<Long>?,
    val repair: AccentRepairNote,
    /** The spec's repair column, without backticks. */
    val note: String,
)

/** The spec's repair column, parsed. */
internal sealed interface AccentRepairNote {
    data object None : AccentRepairNote

    data class Moved(val role: AccentRole, val toTone: Int) : AccentRepairNote

    data class Fallback(val role: AccentRole, val against: AccentRole) : AccentRepairNote
}
