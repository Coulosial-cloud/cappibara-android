package com.msb.browser.model

data class BrowserState(
    var tabs: MutableList<TabSession> = mutableListOf(),
    var workspaces: MutableList<Workspace> = mutableListOf(),
    var profiles: MutableList<FingerprintProfile> = mutableListOf(),
    var tabProfiles: MutableMap<String, String> = mutableMapOf(),
    var activeWorkspaceId: String = "default",
    var activeTabId: String? = null,
    var tabCounter: Int = 1
)

data class Workspace(
    val id: String,
    var name: String,
    val tabOrder: MutableList<String> = mutableListOf()
)

data class TabSession(
    val tabId: String,
    var workspaceId: String,
    val sessionNum: Int,
    var url: String = "https://www.google.com",
    var title: String = "New Tab",
    val colorIndex: Int = 0,
    var email: String = "",
    var incognito: Boolean = false
)

data class FingerprintProfile(
    val id: String,
    var name: String,
    var userAgent: String = "",
    var canvasNoise: Boolean = true,
    var webglNoise: Boolean = true,
    var webglVendor: String = "Google Inc. (ARM)",
    var webglRenderer: String = "ANGLE (ARM, Mali-G78, OpenGL ES 3.2)",
    var webrtc: String = "disable", // "default", "disable", "spoof"
    var timezone: String = "auto",
    var latitude: String = "",
    var longitude: String = ""
)

data class MacroStep(
    val type: String, // "click", "input", "scroll", "navigate", "wait"
    val selector: String = "",
    val value: String = "",
    val x: Float = 0f,
    val y: Float = 0f,
    val delayMs: Long = 500L
)

data class MacroScript(
    val name: String,
    val steps: MutableList<MacroStep> = mutableListOf(),
    val updatedAt: Long = System.currentTimeMillis()
)

object SessionColors {
    private val names = listOf(
        "Biru", "Hijau", "Oranye", "Pink", "Ungu",
        "Kuning", "Teal", "Sky", "Rose", "Lavender"
    )
    private val hexes = listOf(
        0xFF89B4FA.toInt(),
        0xFFA6E3A1.toInt(),
        0xFFFAB387.toInt(),
        0xFFF38BA8.toInt(),
        0xFFCBA6F7.toInt(),
        0xFFF9E2AF.toInt(),
        0xFF94E2D5.toInt(),
        0xFF74C7EC.toInt(),
        0xFFEBA0AC.toInt(),
        0xFFB4BEFE.toInt()
    )

    fun label(colorIndex: Int, sessionNum: Int): String {
        val name = names[Math.floorMod(colorIndex, names.size)]
        return "• $name - Session #$sessionNum"
    }

    fun colorInt(colorIndex: Int): Int {
        return hexes[Math.floorMod(colorIndex, hexes.size)]
    }
}
