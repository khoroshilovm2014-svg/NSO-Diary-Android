package ru.nsodiary.app

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout

/**
 * NSO Diary — дневник Новосибирской области.
 *
 * Приложение открывает сайт в WebView: так работает всё, что есть на сайте
 * (оценки, домашка, чаты, ИИ-агент), а в магазине появляется полноценное
 * приложение с иконкой.
 */
class MainActivity : AppCompatActivity() {

    companion object {
        private const val START_URL = "https://diary-nso.vercel.app/"
        private const val HOST = "diary-nso.vercel.app"
    }

    private lateinit var webView: WebView
    private lateinit var refresh: SwipeRefreshLayout

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        webView = findViewById(R.id.webView)
        refresh = findViewById(R.id.refresh)

        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            loadWithOverviewMode = true
            useWideViewPort = true
            mediaPlaybackRequiresUserGesture = false
            userAgentString = userAgentString
                // в приложении не должно быть пометки "; wv"
                .replace("; wv", "")
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: WebResourceRequest
            ): Boolean {
                val host = request.url.host ?: return false

                if (host.endsWith(HOST) || host.endsWith("onrender.com") ||
                    host.endsWith("school.nso.ru") || host.endsWith("esia.gosuslugi.ru")
                ) {
                    return false
                }

                // Внешние ссылки — в системный браузер
                startActivity(Intent(Intent.ACTION_VIEW, request.url))
                return true
            }

            override fun onPageFinished(view: WebView, url: String) {
                refresh.isRefreshing = false
            }
        }

        refresh.setOnRefreshListener { webView.reload() }
        refresh.setColorSchemeColors(0xFF0A84FF.toInt())

        webView.loadUrl(START_URL)
    }

    override fun onResume() {
        super.onResume()
        webView.onResume()
        webView.resumeTimers()
    }

    override fun onPause() {
        webView.onPause()
        webView.pauseTimers()
        super.onPause()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (webView.canGoBack()) {
            webView.goBack()
        } else {
            super.onBackPressed()
        }
    }

    fun retry(view: View) {
        webView.loadUrl(START_URL)
    }
}
