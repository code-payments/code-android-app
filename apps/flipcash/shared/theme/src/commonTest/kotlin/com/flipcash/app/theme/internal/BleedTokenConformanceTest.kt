package com.flipcash.app.theme.internal

import com.getcode.theme.bleed.BleedSettings
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Holds [BleedSettings]' defaults to the shared tokens' `bleed.settings`, the values iOS's
 * `BleedSettings` defaults to, for the dark and the light page.
 */
class BleedTokenConformanceTest {

    private val settings = Json.parseToJsonElement(readTokens()).jsonObject
        .getValue("bleed").jsonObject
        .getValue("settings").jsonObject

    /** How each token reads off [BleedSettings]. */
    private val readers: Map<String, (BleedSettings) -> Any> = mapOf(
        "BleedSettings.saturation" to { it.saturation },
        "BleedSettings.lightnessDark" to { it.lightnessDark },
        "BleedSettings.lightnessPull" to { it.lightnessPull },
        "BleedSettings.neutralWarmth" to { it.neutralWarmth },
        "BleedSettings.vibrantText" to { it.vibrantText },
        "BleedSettings.vibrantOpacity" to { it.vibrantOpacity },
        "BleedSettings.saturationLight" to { it.saturationLight },
        "BleedSettings.lightnessLight" to { it.lightnessLight },
        "BleedSettings.lightnessPullLight" to { it.lightnessPullLight },
        "BleedSettings.lightnessRangeLight" to { listOf(it.lightnessRangeLight.start, it.lightnessRangeLight.endInclusive) },
        "BleedSettings.chromaCeilingLight" to { it.chromaCeilingLight },
    )

    @Test
    fun `every Bleed setting defaults to its token`() {
        assertEquals(settings.keys, readers.keys, "settings without a reader, or readers without a token")
        for ((name, token) in settings) {
            assertEquals(expected(token.jsonObject.getValue("value")), readers.getValue(name)(BleedSettings.Default), name)
        }
    }

    private fun expected(value: JsonElement): Any = when {
        value is JsonArray -> value.map { it.jsonPrimitive.double }
        value.jsonPrimitive.isString -> value.jsonPrimitive.content
        value.jsonPrimitive.content == "true" || value.jsonPrimitive.content == "false" -> value.jsonPrimitive.boolean
        else -> value.jsonPrimitive.double
    }

    private fun readTokens(): String {
        val resource = javaClass.classLoader?.getResource("design-tokens.json")
        if (resource != null) return resource.readText()
        return File("src/commonTest/resources/design-tokens.json").readText()
    }
}
