package com.msb.browser.data

import android.content.Context
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.reflect.TypeToken
import com.msb.browser.model.BrowserState
import com.msb.browser.model.FingerprintProfile
import com.msb.browser.model.MacroScript
import com.msb.browser.model.TabSession
import com.msb.browser.model.Workspace
import java.io.File

class StateRepository(private val context: Context) {
    private val gson: Gson = GsonBuilder().setPrettyPrinting().create()
    private val stateFile = File(context.filesDir, "sessions.json")
    private val stateBakFile = File(context.filesDir, "sessions.json.bak")
    private val macrosFile = File(context.filesDir, "macros.json")
    private val usedEmailsFile = File(context.filesDir, "used_emails.json")

    fun loadState(): BrowserState {
        for (candidate in listOf(stateFile, stateBakFile)) {
            if (!candidate.exists()) continue
            try {
                val raw = candidate.readText(Charsets.UTF_8).trimStart('\uFEFF')
                if (raw.isBlank()) continue
                val parsed = gson.fromJson(raw, BrowserState::class.java)
                if (parsed != null && parsed.workspaces.isNotEmpty()) {
                    return parsed
                }
            } catch (_: Exception) {
            }
        }
        return createDefaultState()
    }

    private fun createDefaultState(): BrowserState {
        val defaultWs = Workspace(id = "default", name = "Workspace 1", tabOrder = mutableListOf("tab-1"))
        val firstTab = TabSession(
            tabId = "tab-1",
            workspaceId = "default",
            sessionNum = 1,
            url = "https://www.google.com",
            title = "New Tab",
            colorIndex = 0
        )
        return BrowserState(
            tabs = mutableListOf(firstTab),
            workspaces = mutableListOf(defaultWs),
            profiles = mutableListOf(
                FingerprintProfile(
                    id = "prof-default",
                    name = "Android Balanced",
                    canvasNoise = true,
                    webglNoise = true,
                    webrtc = "disable",
                    timezone = "auto"
                )
            ),
            activeWorkspaceId = "default",
            activeTabId = "tab-1",
            tabCounter = 1
        )
    }

    fun saveState(state: BrowserState) {
        try {
            val json = gson.toJson(state)
            val tmp = File(context.filesDir, "sessions.json.tmp")
            tmp.writeText(json, Charsets.UTF_8)
            if (stateFile.exists()) {
                stateFile.copyTo(stateBakFile, overwrite = true)
            }
            tmp.renameTo(stateFile)
        } catch (_: Exception) {
        }
    }

    fun exportStateJson(state: BrowserState): String = gson.toJson(state)

    fun importStateJson(rawJson: String): BrowserState? {
        return try {
            val cleaned = rawJson.trimStart('\uFEFF')
            val parsed = gson.fromJson(cleaned, BrowserState::class.java) ?: return null
            if (parsed.workspaces.isEmpty() && parsed.tabs.isNotEmpty()) {
                parsed.workspaces.add(
                    Workspace(
                        id = "default",
                        name = "Imported",
                        tabOrder = parsed.tabs.map { it.tabId }.toMutableList()
                    )
                )
                parsed.activeWorkspaceId = "default"
            }
            if (parsed.activeTabId == null) {
                parsed.activeTabId = parsed.tabs.firstOrNull()?.tabId
            }
            // Convert desktop local newtab.html URLs to Google for Android WebView
            parsed.tabs.forEach { t ->
                if (t.url.startsWith("file:///") && t.url.contains("newtab.html")) {
                    t.url = "https://www.google.com"
                }
            }
            saveState(parsed)
            parsed
        } catch (_: Exception) {
            null
        }
    }

    fun loadMacros(): MutableList<MacroScript> {
        if (!macrosFile.exists()) return mutableListOf()
        return try {
            val type = object : TypeToken<MutableList<MacroScript>>() {}.type
            gson.fromJson(macrosFile.readText(Charsets.UTF_8), type) ?: mutableListOf()
        } catch (_: Exception) {
            mutableListOf()
        }
    }

    fun saveMacros(macros: List<MacroScript>) {
        try {
            macrosFile.writeText(gson.toJson(macros), Charsets.UTF_8)
        } catch (_: Exception) {
        }
    }

    fun loadUsedEmails(): MutableSet<String> {
        if (!usedEmailsFile.exists()) return mutableSetOf()
        return try {
            val type = object : TypeToken<MutableSet<String>>() {}.type
            gson.fromJson(usedEmailsFile.readText(Charsets.UTF_8), type) ?: mutableSetOf()
        } catch (_: Exception) {
            mutableSetOf()
        }
    }

    fun recordUsedEmail(email: String) {
        if (email.isBlank()) return
        val set = loadUsedEmails()
        set.add(email.trim().lowercase())
        try {
            usedEmailsFile.writeText(gson.toJson(set), Charsets.UTF_8)
        } catch (_: Exception) {
        }
    }
}
