package com.msb.browser.ai

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Coulosial AI Browser Agent for Cappibara Android.
 * API Key is intentionally left empty by default (stored only in user's SharedPreferences).
 */
class AiAgentManager(private val context: Context) {

    private val prefs = context.getSharedPreferences("coulosial_ai_agent", Context.MODE_PRIVATE)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val endpointUrl = "https://ai.coulosial.xyz/v1/chat/completions"
    private val sessionHistory = mutableListOf<JSONObject>()

    fun clearHistory() {
        synchronized(sessionHistory) { sessionHistory.clear() }
    }

    fun getApiKey(): String = prefs.getString("api_key", "")?.trim().orEmpty()
    fun setApiKey(key: String) {
        prefs.edit().putString("api_key", key.trim()).apply()
    }

    fun getModel(): String = prefs.getString("model", "coulosial-fusion")?.trim().orEmpty().ifEmpty { "coulosial-fusion" }
    fun setModel(model: String) {
        prefs.edit().putString("model", model.trim().ifEmpty { "coulosial-fusion" }).apply()
    }

    fun runAgentPrompt(
        userPrompt: String,
        webViewProvider: () -> WebView?,
        onStatus: (String) -> Unit,
        onComplete: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        val apiKey = getApiKey()
        if (apiKey.isBlank()) {
            mainHandler.post { onError("API Key Coulosial masih kosong. Silakan isi API Key Anda terlebih dahulu.") }
            return
        }

        Thread {
            try {
                val messages = JSONArray().apply {
                    put(
                        JSONObject()
                            .put("role", "system")
                            .put(
                                "content",
                                "Anda adalah Coulosial AI Browser Agent di dalam Cappibara Browser Android. " +
                                    "Jika user hanya menyapa atau bertanya umum, jawab singkat dalam Bahasa Indonesia tanpa memanggil tool. " +
                                    "Jika user meminta membaca halaman, mengklik tombol, mengisi form, membuka URL, atau scroll di browser, gunakan tools yang tersedia secara berurutan. " +
                                    "Jangan pernah mem-bypass CAPTCHA atau pembayaran otomatis."
                            )
                    )
                    synchronized(sessionHistory) {
                        for (m in sessionHistory.takeLast(12)) put(m)
                    }
                    put(JSONObject().put("role", "user").put("content", userPrompt))
                }

                val tools = buildBrowserToolsSchema()
                var finalAnswer = ""

                for (step in 1..8) {
                    mainHandler.post { onStatus("AI sedang berpikir (langkah $step)...") }
                    val responseJson = callChatCompletions(apiKey, getModel(), messages, tools)
                    val choices = responseJson.optJSONArray("choices")
                    if (choices == null || choices.length() == 0) {
                        throw IllegalStateException("Respons AI kosong.")
                    }
                    val msg = choices.getJSONObject(0).getJSONObject("message")
                    val toolCalls = msg.optJSONArray("tool_calls")

                    if (toolCalls != null && toolCalls.length() > 0) {
                        messages.put(msg)
                        for (i in 0 until toolCalls.length()) {
                            val tc = toolCalls.getJSONObject(i)
                            val tcId = tc.optString("id", "call_$i")
                            val fn = tc.getJSONObject("function")
                            val fnName = fn.optString("name", "")
                            val fnArgs = try {
                                JSONObject(fn.optString("arguments", "{}"))
                            } catch (_: Exception) {
                                JSONObject()
                            }

                            mainHandler.post { onStatus("Menjalankan: $fnName...") }
                            val toolResult = executeBrowserTool(fnName, fnArgs, webViewProvider)
                            messages.put(
                                JSONObject()
                                    .put("role", "tool")
                                    .put("tool_call_id", tcId)
                                    .put("content", toolResult.take(8000))
                            )
                        }
                        continue
                    }

                    finalAnswer = msg.optString("content", "").trim()
                    break
                }

                if (finalAnswer.isBlank()) {
                    finalAnswer = "Tugas selesai dijalankan."
                }
                synchronized(sessionHistory) {
                    sessionHistory.add(JSONObject().put("role", "user").put("content", userPrompt))
                    sessionHistory.add(JSONObject().put("role", "assistant").put("content", finalAnswer))
                    while (sessionHistory.size > 20) sessionHistory.removeAt(0)
                }
                mainHandler.post { onComplete(finalAnswer) }
            } catch (e: Exception) {
                mainHandler.post { onError("Gagal: ${e.message ?: e.javaClass.simpleName}") }
            }
        }.start()
    }

    private fun callChatCompletions(
        apiKey: String,
        model: String,
        messages: JSONArray,
        tools: JSONArray
    ): JSONObject {
        val conn = (URL(endpointUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 20000
            readTimeout = 45000
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Authorization", "Bearer $apiKey")
        }

        val payload = JSONObject()
            .put("model", model)
            .put("messages", messages)
            .put("tools", tools)
            .put("tool_choice", "auto")
            .put("stream", false)

        OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(payload.toString()) }

        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
        val body = BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
        conn.disconnect()

        if (code !in 200..299) {
            val errMsg = try {
                JSONObject(body).optJSONObject("error")?.optString("message")
            } catch (_: Exception) {
                null
            }
            throw IllegalStateException(errMsg ?: "HTTP $code: ${body.take(200)}")
        }
        return JSONObject(body)
    }

    private fun executeBrowserTool(
        name: String,
        args: JSONObject,
        webViewProvider: () -> WebView?
    ): String {
        val wv = webViewProvider() ?: return """{"ok":false,"error":"Tidak ada tab WebView aktif"}"""
        return when (name) {
            "read_page" -> evalJsSync(
                wv,
                """
                (function() {
                  var els = Array.from(document.querySelectorAll('a,button,input,textarea,select,[role="button"]')).slice(0, 40).map(function(el, idx) {
                    return {
                      i: idx,
                      tag: el.tagName.toLowerCase(),
                      id: el.id || '',
                      name: el.name || '',
                      type: el.type || '',
                      placeholder: el.placeholder || '',
                      text: (el.innerText || el.value || '').trim().slice(0, 60)
                    };
                  });
                  return JSON.stringify({
                    ok: true,
                    url: location.href,
                    title: document.title,
                    text: (document.body ? document.body.innerText : '').trim().slice(0, 2500),
                    elements: els
                  });
                })();
                """.trimIndent()
            )
            "click_element" -> {
                val selector = JSONObject.quote(args.optString("selector", ""))
                val text = JSONObject.quote(args.optString("text", ""))
                evalJsSync(
                    wv,
                    """
                    (function() {
                      var sel = $selector;
                      var txt = ($text || '').toLowerCase().trim();
                      var el = sel ? document.querySelector(sel) : null;
                      if (!el && txt) {
                        var list = Array.from(document.querySelectorAll('button,a,[role="button"],input[type="submit"]'));
                        el = list.find(function(x){ return (x.innerText || x.value || '').toLowerCase().includes(txt); });
                      }
                      if (!el) return JSON.stringify({ ok: false, error: 'Elemen tidak ditemukan' });
                      el.scrollIntoView({ behavior: 'smooth', block: 'center' });
                      el.click();
                      return JSON.stringify({ ok: true, clicked: (el.innerText || el.tagName).trim().slice(0, 60) });
                    })();
                    """.trimIndent()
                )
            }
            "fill_input" -> {
                val selector = JSONObject.quote(args.optString("selector", ""))
                val value = JSONObject.quote(args.optString("value", ""))
                evalJsSync(
                    wv,
                    """
                    (function() {
                      var el = document.querySelector($selector);
                      if (!el) return JSON.stringify({ ok: false, error: 'Input tidak ditemukan' });
                      el.focus();
                      el.value = $value;
                      el.dispatchEvent(new Event('input', { bubbles: true }));
                      el.dispatchEvent(new Event('change', { bubbles: true }));
                      return JSON.stringify({ ok: true, filled: $selector });
                    })();
                    """.trimIndent()
                )
            }
            "navigate" -> {
                val targetUrl = args.optString("url", "").trim()
                if (targetUrl.isBlank()) return """{"ok":false,"error":"URL kosong"}"""
                val normalized = if (targetUrl.startsWith("http://") || targetUrl.startsWith("https://")) targetUrl else "https://$targetUrl"
                mainHandler.post { wv.loadUrl(normalized) }
                Thread.sleep(1500)
                """{"ok":true,"navigated":"$normalized"}"""
            }
            "scroll" -> {
                val dir = args.optString("direction", "down")
                val delta = if (dir == "up") -550 else 550
                evalJsSync(wv, "(function(){ window.scrollBy({top:$delta,behavior:'smooth'}); return JSON.stringify({ok:true,scrolled:'$dir'}); })();")
            }
            else -> """{"ok":false,"error":"Tool '$name' tidak dikenal"}"""
        }
    }

    private fun evalJsSync(wv: WebView, script: String): String {
        val latch = CountDownLatch(1)
        val result = AtomicReference("""{"ok":false,"error":"Timeout"}""")
        mainHandler.post {
            wv.evaluateJavascript(script) { raw ->
                val cleaned = if (raw != null && raw.startsWith("\"") && raw.endsWith("\"")) {
                    try {
                        JSONObject("{\"v\":$raw}").getString("v")
                    } catch (_: Exception) {
                        raw
                    }
                } else {
                    raw ?: """{"ok":true}"""
                }
                result.set(cleaned)
                latch.countDown()
            }
        }
        latch.await(8, TimeUnit.SECONDS)
        return result.get()
    }

    private fun buildBrowserToolsSchema(): JSONArray = JSONArray().apply {
        put(toolDef("read_page", "Membaca URL, judul, teks halaman, dan daftar tombol/input yang sedang terbuka di browser.", JSONObject()))
        put(
            toolDef(
                "click_element",
                "Mengklik tombol atau link di halaman aktif berdasarkan CSS selector atau teks tombol.",
                JSONObject()
                    .put("selector", JSONObject().put("type", "string").put("description", "CSS selector opsional"))
                    .put("text", JSONObject().put("type", "string").put("description", "Teks tombol/link jika selector tidak diketahui"))
            )
        )
        put(
            toolDef(
                "fill_input",
                "Mengisi input teks atau textarea di halaman aktif.",
                JSONObject()
                    .put("selector", JSONObject().put("type", "string").put("description", "CSS selector input"))
                    .put("value", JSONObject().put("type", "string").put("description", "Teks yang akan diisi")),
                listOf("selector", "value")
            )
        )
        put(
            toolDef(
                "navigate",
                "Membuka URL tertentu di tab browser aktif.",
                JSONObject().put("url", JSONObject().put("type", "string")),
                listOf("url")
            )
        )
        put(
            toolDef(
                "scroll",
                "Menggulir halaman ke atas atau ke bawah.",
                JSONObject().put("direction", JSONObject().put("type", "string").put("enum", JSONArray().put("down").put("up")))
            )
        )
    }

    private fun toolDef(
        name: String,
        desc: String,
        props: JSONObject,
        required: List<String> = emptyList()
    ): JSONObject {
        val params = JSONObject().put("type", "object").put("properties", props)
        if (required.isNotEmpty()) {
            params.put("required", JSONArray(required))
        }
        return JSONObject()
            .put("type", "function")
            .put(
                "function",
                JSONObject()
                    .put("name", name)
                    .put("description", desc)
                    .put("parameters", params)
            )
    }
}
