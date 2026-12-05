package com.flipcash.app.messenger.internal.screens.components

import androidx.compose.runtime.Composable
import com.getcode.ui.components.chat.ChatInputDefaults
import dev.chrisbanes.haze.blur.HazeBlurStyle

/**
 * The one glass material for the chat's floating surfaces over the transcript: the pin bar, the
 * join-requests card and the mention list. The composer itself is a tonal surface
 * (`ChatInputDefaults.TonalContainer`) and needs no glass. Layer `ChatInputDefaults.ContainerColor`
 * and `ChatInputDefaults.RimBrush` over it.
 */
@Composable
internal fun chatGlassMaterial(): HazeBlurStyle =
    ChatInputDefaults.glassMaterial()
