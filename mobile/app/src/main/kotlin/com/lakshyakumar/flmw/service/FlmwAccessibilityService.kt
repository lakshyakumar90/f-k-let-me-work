package com.lakshyakumar.flmw.service

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.lakshyakumar.flmw.FlmwApplication
import com.lakshyakumar.flmw.data.FocusRepository
import com.lakshyakumar.flmw.ui.screens.ShieldActivity

/**
 * Watches foreground window transitions and browser URL bars during an active focus session.
 * - Immediately sends blocked apps to Home before launching ShieldActivity so pressing Back
 *   cannot reveal the blocked app underneath.
 * - Inspects mobile browser URL bars to block configured websites with the full-screen
 *   "403 · Not Allowed · Come back in ..." shield even when DoH or Custom Private DNS is active.
 */
class FlmwAccessibilityService : AccessibilityService() {

    private var lastBlockedKey: String? = null
    private var lastShieldAt: Long = 0L
    private var lastContentCheckAt: Long = 0L

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val eventType = event.eventType
        if (eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
            eventType != AccessibilityEvent.TYPE_WINDOWS_CHANGED
        ) {
            return
        }

        val now = System.currentTimeMillis()
        if (eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
            (now - lastContentCheckAt) < CONTENT_CHECK_THROTTLE_MS
        ) {
            return
        }
        lastContentCheckAt = now

        val pkg = event.packageName?.toString()
            ?: rootInActiveWindow?.packageName?.toString()
            ?: return

        if (pkg == packageName) return
        if (IGNORED_PACKAGES.contains(pkg)) return

        val app = application as? FlmwApplication ?: return
        val state = app.repository.focusState.value
        if (!state.isEffectivelyActive(now)) {
            lastBlockedKey = null
            return
        }

        // 1. Check blocked apps first.
        if (state.blockedPackages.contains(pkg)) {
            val blockKey = "app:$pkg"
            if (blockKey == lastBlockedKey && (now - lastShieldAt) < RETRIGGER_COOLDOWN_MS) return
            lastBlockedKey = blockKey
            lastShieldAt = now

            val appLabel = runCatching {
                val info = packageManager.getApplicationInfo(pkg, 0)
                packageManager.getApplicationLabel(info).toString()
            }.getOrDefault(pkg)

            // Push the blocked app off the foreground first so it does not sit behind ShieldActivity.
            performGlobalAction(GLOBAL_ACTION_HOME)
            launchShield(
                label = appLabel,
                target = pkg,
                type = ShieldActivity.TYPE_APP
            )
            return
        }

        // 2. Check browser URL bar for blocked websites (works even with DoH / Private DNS).
        val urlBarIds = BROWSER_URL_BAR_IDS[pkg]
        if (urlBarIds != null && state.blockedSites.isNotEmpty()) {
            val root = rootInActiveWindow
            if (root != null) {
                val matchedDomain = findBlockedDomainInBrowser(root, pkg, urlBarIds, state.blockedSites)
                if (matchedDomain != null) {
                    val blockKey = "site:$pkg:$matchedDomain"
                    if (blockKey == lastBlockedKey && (now - lastShieldAt) < RETRIGGER_COOLDOWN_MS) return
                    lastBlockedKey = blockKey
                    lastShieldAt = now

                    // Navigate back out of the blocked page and go Home before presenting the shield.
                    performGlobalAction(GLOBAL_ACTION_BACK)
                    performGlobalAction(GLOBAL_ACTION_HOME)
                    launchShield(
                        label = matchedDomain,
                        target = matchedDomain,
                        type = ShieldActivity.TYPE_WEBSITE
                    )
                    return
                }
            }
        }

        // User switched to an allowed app or Home — reset cooldown so re-opening a blocked app triggers immediately.
        if (eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            lastBlockedKey = null
        }
    }

    private fun findBlockedDomainInBrowser(
        root: AccessibilityNodeInfo,
        pkg: String,
        urlBarIds: List<String>,
        blockedSites: List<String>
    ): String? {
        for (idName in urlBarIds) {
            val nodes = runCatching {
                root.findAccessibilityNodeInfosByViewId("$pkg:id/$idName")
            }.getOrNull().orEmpty()

            for (node in nodes) {
                // Do not interrupt while the user is actively typing in the address bar.
                if (node.isFocused) continue
                val rawText = node.text?.toString()
                    ?: node.contentDescription?.toString()
                    ?: continue
                val host = extractHost(rawText) ?: continue
                val matched = blockedSites.firstOrNull { site ->
                    val cleanSite = FocusRepository.normalizeDomain(site)
                    cleanSite.isNotEmpty() && (host == cleanSite || host.endsWith(".$cleanSite"))
                }
                if (matched != null) {
                    return host
                }
            }
        }
        return null
    }

    private fun extractHost(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.contains(' ')) return null
        val normalized = FocusRepository.normalizeDomain(trimmed)
        if (normalized.isEmpty() || !normalized.contains('.')) return null
        return normalized
    }

    private fun launchShield(label: String, target: String, type: String) {
        val shieldIntent = Intent(this, ShieldActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_NO_ANIMATION or
                    Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
            )
            putExtra(ShieldActivity.EXTRA_BLOCKED_LABEL, label)
            putExtra(ShieldActivity.EXTRA_BLOCKED_TARGET, target)
            putExtra(ShieldActivity.EXTRA_BLOCKED_TYPE, type)
        }
        startActivity(shieldIntent)
    }

    override fun onInterrupt() {
        // No-op
    }

    companion object {
        private const val CONTENT_CHECK_THROTTLE_MS = 150L
        private const val RETRIGGER_COOLDOWN_MS = 900L

        private val IGNORED_PACKAGES = setOf(
            "com.android.systemui",
            "android",
            "com.google.android.inputmethod.latin"
        )

        private val BROWSER_URL_BAR_IDS: Map<String, List<String>> = mapOf(
            "com.android.chrome" to listOf("url_bar", "location_bar_edit_text"),
            "com.chrome.beta" to listOf("url_bar"),
            "com.chrome.dev" to listOf("url_bar"),
            "com.chrome.canary" to listOf("url_bar"),
            "com.brave.browser" to listOf("url_bar"),
            "com.microsoft.emmx" to listOf("url_bar"),
            "com.vivaldi.browser" to listOf("url_bar"),
            "com.kiwibrowser.browser" to listOf("url_bar"),
            "com.opera.browser" to listOf("url_field", "url_bar"),
            "com.opera.gx" to listOf("url_field", "url_bar"),
            "com.opera.mini.native" to listOf("url_field", "url_bar"),
            "org.mozilla.firefox" to listOf("mozac_browser_toolbar_url_view"),
            "org.mozilla.firefox_beta" to listOf("mozac_browser_toolbar_url_view"),
            "org.mozilla.focus" to listOf("mozac_browser_toolbar_url_view"),
            "com.sec.android.app.sbrowser" to listOf("location_bar_edit_text"),
            "com.duckduckgo.mobile.android" to listOf("omnibarTextInput"),
            "company.thebrowser.arc" to listOf("url_bar"),
            "mark.via.gp" to listOf("url_bar", "url_text"),
            "com.mi.globalbrowser" to listOf("url_bar", "search_box_text"),
            "com.UCMobile.intl" to listOf("url_bar", "url_text")
        )
    }
}
