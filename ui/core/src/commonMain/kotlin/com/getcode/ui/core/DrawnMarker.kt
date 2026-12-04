package com.getcode.ui.core

import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement

/**
 * Writes an empty trace section named `Drawn:<name>` the first time this node draws after it
 * attaches. The screen-open benchmarks in `apps/flipcash/benchmark` time a screen from the tap that
 * opened it to the end of the frame holding this section, so [name] is part of their contract.
 *
 * Costs one boolean check per draw once it has fired, and nothing is written unless a trace is
 * being recorded.
 */
fun Modifier.drawnMarker(name: String): Modifier = this then DrawnMarkerElement(name)

private data class DrawnMarkerElement(val name: String) : ModifierNodeElement<DrawnMarkerNode>() {
    override fun create() = DrawnMarkerNode(name)

    override fun update(node: DrawnMarkerNode) {
        node.name = name
    }
}

private class DrawnMarkerNode(var name: String) : Modifier.Node(), DrawModifierNode {
    private var drawn = false

    override fun onAttach() {
        drawn = false
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        if (!drawn) {
            drawn = true
            traceDrawn(name)
        }
    }
}

internal expect fun traceDrawn(name: String)
