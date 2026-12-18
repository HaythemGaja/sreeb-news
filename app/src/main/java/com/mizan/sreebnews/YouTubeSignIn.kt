package com.mizan.sreebnews

import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView

/** v1.24 optional YouTube sign-in. Real Google/YouTube pages in a
 *  WebView; the app contains no code that reads, stores, or logs
 *  credentials. Navigation is allowlisted to Google/YouTube HTTPS
 *  (S2) and the WebView is destroyed on exit.
 *  Session cookies persist in the system CookieManager on-device
 *  and are shared with the official embeds, which clears
 *  YouTube's "sign in to confirm you're not a bot" block.
 *  App works fully signed out. */
object YouTubeSession {
    const val SIGN_IN_URL =
        "https://accounts.google.com/ServiceLogin?service=youtube" +
        "&continue=https%3A%2F%2Fwww.youtube.com%2F"

    /** Signed-in = a Google session cookie NAME exists for
     *  youtube.com. Values are never read into logs/UI. */
    fun isSignedIn(): Boolean {
        val raw = try {
            CookieManager.getInstance().getCookie("https://www.youtube.com")
        } catch (_: Exception) { null } ?: return false
        val names = raw.split(';').map { it.substringBefore('=').trim() }
        return names.any { it in setOf("SAPISID", "__Secure-3PAPISID", "SID", "__Secure-1PSID") }
    }

    fun signOut(onDone: () -> Unit) {
        val cm = CookieManager.getInstance()
        cm.removeAllCookies {
            cm.flush()
            onDone()
        }
    }

    /** Embeds share the sign-in session. */
    fun prepareEmbed(web: WebView) {
        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(web, true)
    }
}

@Composable
fun YouTubeSignInScreen(onClose: () -> Unit) {
    var signedIn by remember { mutableStateOf(YouTubeSession.isSignedIn()) }
    Column(Modifier.fillMaxSize().background(Noir.Ink)
        .padding(horizontal = Noir.Margin, vertical = 10.dp)) {
        Text("Sign in to YouTube", fontFamily = Noir.Serif, fontSize = 26.sp,
            color = Noir.Ivory)
        Text(
            if (signedIn) "Signed in — Back to return to Settings."
            else "Sign in on Google's page below. Sreeb contains no " +
                "code that reads your password; the session " +
                "stays on this TV. " +
                "Back exits without signing in.",
            color = Noir.Muted, fontSize = 13.sp,
            modifier = Modifier.padding(vertical = 6.dp))
        AndroidView(
            factory = { ctx ->
                WebView(ctx).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.loadWithOverviewMode = true
                    settings.useWideViewPort = true
                    isFocusable = true
                    isFocusableInTouchMode = true
                    YouTubeSession.prepareEmbed(this)
                    webChromeClient = WebChromeClient()
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    settings.mixedContentMode =
                        android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(
                            view: WebView, request: WebResourceRequest,
                        ): Boolean {
                            val u = request.url
                            val h = u.host?.lowercase() ?: return true
                            val ok = u.scheme == "https" &&
                                (h == "google.com" || h.endsWith(".google.com") ||
                                 h == "youtube.com" || h.endsWith(".youtube.com") ||
                                 h == "googleusercontent.com" ||
                                 h.endsWith(".googleusercontent.com"))
                            return !ok // true = block navigation
                        }
                        override fun onPageFinished(view: WebView?, url: String?) {
                            CookieManager.getInstance().flush()
                            signedIn = YouTubeSession.isSignedIn()
                        }
                    }
                    loadUrl(YouTubeSession.SIGN_IN_URL)
                    requestFocus()
                }
            },
            modifier = Modifier.weight(1f).fillMaxWidth(),
            onRelease = { web ->
                web.stopLoading()
                (web.parent as? ViewGroup)?.removeView(web)
                web.destroy()
            },
        )
        Spacer(Modifier.height(10.dp))
        FanousButton("← Back to Settings", primary = true,
            focusName = "settings-youtube-back") { onClose() }
    }
}
