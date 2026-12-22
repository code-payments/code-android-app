package com.flipcash.app.core.route

import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.chat.ChatStep
import com.getcode.navigation.NavMetadataKeys
import com.getcode.navigation.metadata
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Mute, Restrict and the encryption explainers are trays (redesign PR 11): sheets whose content
 * is a floating card, so the scene draws no surface of its own under it.
 */
class TrayRoutesTest {

    private val trays: List<KClass<*>> = listOf(
        AppRoute.Messaging.MuteChat::class,
        AppRoute.Messaging.MuteChats::class,
        AppRoute.Messaging.SilenceUser::class,
        AppRoute.Messaging.E2eeDmInfo::class,
        AppRoute.Messaging.E2eeGroupInfo::class,
        AppRoute.Messaging.E2eePrivateGroupInfo::class,
        ChatStep.RequestCreate::class,
    )

    @Test
    fun `each is a sheet drawn as a tray`() {
        val notTrays = trays.filterNot {
            val metadata = it.metadata()
            metadata[NavMetadataKeys.IsSheet.key] == true && metadata[NavMetadataKeys.IsTraySheet.key] == true
        }

        assertEquals(emptyList(), notTrays.map { it.simpleName })
    }
}
