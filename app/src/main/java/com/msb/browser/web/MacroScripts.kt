package com.msb.browser.web

import com.msb.browser.model.MacroStep
import org.json.JSONObject
import kotlin.random.Random

object MacroScripts {

    private val firstNames = listOf(
        "alex", "john", "david", "michael", "james", "robert", "william",
        "richard", "thomas", "charles", "dan", "sam", "chris", "ryan",
        "kevin", "jason", "nick", "tom", "mark"
    )

    fun buildAutoFillEmailScript(email: String): String {
        val quoted = JSONObject.quote(email)
        return """
            (function() {
              const email = $quoted;
              if (!email) return 'empty';
              const selectors = [
                'input[type="email"]',
                'input[name="email"]',
                'input[name*="email" i]',
                'input[id*="email" i]',
                'input[placeholder*="email" i]',
                'input[placeholder*="mail" i]'
              ];
              let el = null;
              for (const sel of selectors) {
                const list = document.querySelectorAll(sel);
                for (const candidate of list) {
                  if (candidate.offsetParent !== null) { el = candidate; break; }
                }
                if (el) break;
              }
              if (!el) {
                const inputs = document.querySelectorAll('input[type="text"], input:not([type])');
                for (const i of inputs) {
                  const ph = (i.placeholder || '').toLowerCase();
                  const nm = (i.name || '').toLowerCase();
                  const id = (i.id || '').toLowerCase();
                  if (i.offsetParent !== null && (ph.includes('mail') || nm.includes('mail') || id.includes('mail'))) {
                    el = i;
                    break;
                  }
                }
              }
              if (!el) return 'not_found';
              const proto = window.HTMLInputElement.prototype;
              const setter = Object.getOwnPropertyDescriptor(proto, 'value')?.set;
              if (setter) setter.call(el, email); else el.value = email;
              el.focus();
              el.dispatchEvent(new Event('input', { bubbles: true }));
              el.dispatchEvent(new Event('change', { bubbles: true }));
              return 'filled';
            })();
        """.trimIndent()
    }

    fun buildDetectEmailScript(): String {
        return """
            (function() {
              const selectors = ['input[type="email"]', 'input[name="email"]', 'input[placeholder*="email" i]'];
              for (const s of selectors) {
                const el = document.querySelector(s);
                if (el && el.value && el.value.includes('@')) return el.value.trim();
              }
              const inputs = document.querySelectorAll('input');
              for (const i of inputs) {
                if (i.value && i.value.includes('@')) return i.value.trim();
              }
              return '';
            })();
        """.trimIndent()
    }

    fun buildRecorderScript(): String {
        return """
            (function() {
              if (window.__msbRecorderAttached) return;
              window.__msbRecorderAttached = true;

              function getSelector(el) {
                if (!el || el.nodeType !== 1) return '';
                if (el.id) return '#' + CSS.escape(el.id);
                if (el.name) return el.tagName.toLowerCase() + '[name="' + el.name + '"]';
                const parts = [];
                let curr = el;
                while (curr && curr.nodeType === 1 && parts.length < 4) {
                  let seg = curr.tagName.toLowerCase();
                  if (curr.className && typeof curr.className === 'string') {
                    const cls = curr.className.trim().split(/\s+/).slice(0, 2).join('.');
                    if (cls) seg += '.' + cls;
                  }
                  parts.unshift(seg);
                  curr = curr.parentElement;
                }
                return parts.join(' > ');
              }

              document.addEventListener('click', function(e) {
                if (!window.MSBBridge) return;
                const sel = getSelector(e.target);
                window.MSBBridge.onRecordedStep('click', sel, '', e.clientX, e.clientY);
              }, true);

              document.addEventListener('change', function(e) {
                if (!window.MSBBridge) return;
                const t = e.target;
                if (t && (t.tagName === 'INPUT' || t.tagName === 'TEXTAREA' || t.tagName === 'SELECT')) {
                  const sel = getSelector(t);
                  window.MSBBridge.onRecordedStep('input', sel, t.value || '', 0, 0);
                }
              }, true);
            })();
        """.trimIndent()
    }

    fun buildAndroidViewportFixScript(): String {
        return """
            (function() {
              try {
                let meta = document.querySelector('meta[name="viewport"]');
                if (!meta) {
                  meta = document.createElement('meta');
                  meta.name = 'viewport';
                  document.head && document.head.appendChild(meta);
                }
                if (meta) {
                  meta.content = 'width=device-width, initial-scale=1.0, maximum-scale=2.0';
                }
                if (!document.getElementById('__msb_android_bounds')) {
                  const style = document.createElement('style');
                  style.id = '__msb_android_bounds';
                  style.textContent = 'html, body { max-width: 100vw !important; overflow-x: hidden !important; box-sizing: border-box !important; }';
                  (document.head || document.documentElement).appendChild(style);
                }
              } catch (e) {}
            })();
        """.trimIndent()
    }

    fun buildExecuteStepScript(step: MacroStep): String {
        val sel = JSONObject.quote(step.selector)
        val valQuoted = JSONObject.quote(step.value)
        val rippleHelper = """
            function __msbRipple(x, y, color) {
              try {
                const d = document.createElement('div');
                d.style.cssText = 'position:fixed;left:' + (x - 18) + 'px;top:' + (y - 18) + 'px;width:36px;height:36px;border-radius:50%;border:3px solid ' + color + ';background:rgba(166,227,161,0.28);pointer-events:none;z-index:2147483647;transform:scale(0.4);opacity:1;transition:transform 0.45s ease-out,opacity 0.45s ease-out;';
                document.body.appendChild(d);
                requestAnimationFrame(() => { d.style.transform = 'scale(1.6)'; d.style.opacity = '0'; });
                setTimeout(() => d.remove(), 500);
              } catch (e) {}
            }
        """.trimIndent()
        return when (step.type) {
            "click" -> """
                (function() {
                  $rippleHelper
                  let el = $sel ? document.querySelector($sel) : null;
                  if (!el && (${step.x} > 0 || ${step.y} > 0)) {
                    el = document.elementFromPoint(${step.x}, ${step.y});
                  }
                  if (el) {
                    el.scrollIntoView({ behavior: 'instant', block: 'center' });
                    const r = el.getBoundingClientRect();
                    __msbRipple(r.left + r.width / 2, r.top + r.height / 2, '#a6e3a1');
                    el.click();
                    return 'ok';
                  }
                  if (${step.x} > 0 || ${step.y} > 0) {
                    __msbRipple(${step.x}, ${step.y}, '#f38ba8');
                  }
                  return 'not_found';
                })();
            """.trimIndent()
            "input" -> """
                (function() {
                  $rippleHelper
                  const el = $sel ? document.querySelector($sel) : null;
                  if (!el) return 'not_found';
                  const r = el.getBoundingClientRect();
                  __msbRipple(r.left + r.width / 2, r.top + r.height / 2, '#89b4fa');
                  const proto = el.tagName === 'TEXTAREA' ? window.HTMLTextAreaElement.prototype : window.HTMLInputElement.prototype;
                  const setter = Object.getOwnPropertyDescriptor(proto, 'value')?.set;
                  if (setter) setter.call(el, $valQuoted); else el.value = $valQuoted;
                  el.dispatchEvent(new Event('input', { bubbles: true }));
                  el.dispatchEvent(new Event('change', { bubbles: true }));
                  return 'ok';
                })();
            """.trimIndent()
            "scroll" -> """
                (function() {
                  window.scrollBy(0, ${step.y});
                  return 'ok';
                })();
            """.trimIndent()
            else -> "'noop'"
        }
    }

    private fun generateUnique12Digits(): String {
        val num = Random.nextLong(100_000_000_000L, 1_000_000_000_000L)
        return num.toString()
    }

    /**
     * Matches PC main.js generateEmailForTab():
     * - Gmail or empty -> gmailUser+12digits@gmail.com (defaults to lolipopblog7@gmail.com)
     * - Custom domain -> randomName12digits@domain
     */
    fun generateEmailLikePC(customInput: String, usedEmails: Set<String>): String {
        val clean = customInput.trim()
        if (clean.isBlank()) return ""
        val randomName = firstNames.random()

        return if (clean.lowercase().contains("gmail.com") || !clean.contains("@")) {
            val gmailUser = clean.substringBefore("@").substringBefore("+").replace(".", "").trim()
            if (gmailUser.isBlank()) return ""
            var candidate = ""
            for (attempt in 0 until 500) {
                val digits = generateUnique12Digits()
                candidate = "$gmailUser+$digits@gmail.com"
                if (!usedEmails.contains(candidate.lowercase())) break
            }
            candidate
        } else {
            val domainPart = clean.removePrefix("@").substringAfter("@").ifBlank { "gmail.com" }
            var candidate = ""
            for (attempt in 0 until 500) {
                val digits = generateUnique12Digits()
                candidate = "$randomName$digits@$domainPart"
                if (!usedEmails.contains(candidate.lowercase())) break
            }
            candidate
        }
    }
}
