package com.flipcash.app.featureflags.model

/** The appearance a debug build draws in, picked in Labs. Release builds follow the system. */
enum class AppearanceOverride(val label: String) {
    System("System"),
    Light("Light"),
    Dark("Dark"),
}
