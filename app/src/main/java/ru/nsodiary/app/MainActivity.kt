package ru.nsodiary.app

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

/**
 * NSO Diary — дневник Новосибирской области.
 *
 * 1. Первый экран — вход (login.html?view=login). Если сессия уже есть,
 *    страница сама уводит в дневник.
 * 2. Кнопка «Подключить дневник» открывает school.nso.ru. Ученик входит
 *    через Госуслуги, приложение забирает cookies и отдаёт серверу.
 * 3. Сервер сам качает оценки и домашку — закладка больше не нужна.
 */
class MainActivity : AppCompatActivity() {

    companion object {
        private const val SITE = "https://diary-nso.vercel.app"
        private const val HOST = "diary-nso.vercel.app"

        // Первый экран — вход, а не главная страница сайта
        private const val START_URL = "$SITE/login.html?view=login"
        private const val DIARY_URL = "$SITE/diary.html"
        private const val MARKS_URL = "$SITE/marks.html"

        private const val PORTAL_URL = "https://school.nso.ru/journal-app"
        private const val API = "https://nso-diary-api-t3yd.onrender.com"
        private const val SYNC_WEEKS = 20
    }

    private lateinit var webView: WebView
    private lateinit var refresh: SwipeRefreshLayout
    private lateinit var portalBar: View
    private lateinit var status: TextView
    private lateinit var linkButton: View

    private val handler = Handler(Looper.getMainLooper())

    private var portalMode = false
    private var linking = false
    private var linkAttempts = 0
    private var portalUserId = "u.20"
    // Токен NSO Diary хранится в localStorage НАШЕГО сайта. После перехода
    // на school.nso.ru прочитать его оттуда уже нельзя (другой origin),
    // поэтому запоминаем токен до открытия портала.
    private var portalToken = ""

    // Каждые 5 секунд проверяем, не открылся ли уже дневник после входа.
    private val portalPoll = object : Runnable {
        override fun run() {
            if (!portalMode) return
            if (!linking) checkPortalNow()
            handler.postDelayed(this, 5000L)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val welcome = findViewById<View>(R.id.welcome)
        val prefs = getSharedPreferences("nso_app", MODE_PRIVATE)
        val showWelcome = !prefs.getBoolean("welcome_seen", false)

        webView = findViewById(R.id.webView)
        refresh = findViewById(R.id.refresh)
        portalBar = findViewById(R.id.portalBar)
        status = findViewById(R.id.status)
        linkButton = findViewById(R.id.linkButton)

        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            loadWithOverviewMode = true
            useWideViewPort = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            allowContentAccess = false
            // Убираем пометку "; wv" — иначе Госуслуги могут не пустить WebView
            userAgentString = userAgentString.replace("; wv", "")
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: WebResourceRequest
            ): Boolean {
                val uri = request.url
                val scheme = (uri.scheme ?: "").lowercase()

                if (scheme != "http" && scheme != "https") {
                    return openExternal(uri)
                }

                val host = (uri.host ?: "").lowercase()

                // В приложении «Синхронизация» — это нативное подключение
                // через Госуслуги, а не инструкция про закладку браузера.
                if (host == HOST && (uri.path ?: "").startsWith("/sync")) {
                    webView.post { startPortal() }
                    return true
                }

                if (isTrustedHost(host)) return false

                return openExternal(uri)
            }

            override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)

                // SPA-портал меняет адрес через history API — ловим это сразу.
                if (portalMode && url != null) {
                    onPortalPage(url)
                }
            }

            override fun onPageFinished(view: WebView, url: String) {
                refresh.isRefreshing = false

                if (portalMode) {
                    onPortalPage(url)
                } else {
                    updateLinkButton(url)
                }
            }
        }

        refresh.setOnRefreshListener { webView.reload() }
        refresh.setColorSchemeColors(0xFF0A84FF.toInt())

        linkButton.setOnClickListener { startPortal() }
        findViewById<View>(R.id.cancelPortal).setOnClickListener { cancelPortal() }
        findViewById<View>(R.id.portalRefresh).setOnClickListener { manualPortalRefresh() }

        findViewById<View>(R.id.welcomeStart).setOnClickListener {
            prefs.edit().putBoolean("welcome_seen", true).apply()
            welcome.visibility = View.GONE
            webView.loadUrl(START_URL)
        }
        findViewById<View>(R.id.welcomeShare).setOnClickListener { shareApp() }

        if (showWelcome) {
            // Первый запуск: показываем нативный экран приветствия,
            // а не сразу страницу сайта.
            welcome.visibility = View.VISIBLE
            linkButton.visibility = View.GONE
        } else {
            welcome.visibility = View.GONE
            webView.loadUrl(START_URL)
        }
    }

    // ----------------------------------------------------------------------
    // Доверенные сайты: остаются в приложении
    // ----------------------------------------------------------------------

    private fun isTrustedHost(host: String): Boolean {
        return host == HOST ||
            host.endsWith(".vercel.app") ||
            host.endsWith("onrender.com") ||
            host == "nso.ru" ||
            host.endsWith(".nso.ru") ||
            host.contains("gosuslugi") ||
            host.contains("esia") ||
            host.endsWith("gov.ru") ||
            host.endsWith("sber.ru") ||
            host.endsWith("sberbank.ru") ||
            host.endsWith("gu-st.ru")
    }

    private fun openExternal(uri: Uri): Boolean {
        return try {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
            true
        } catch (error: Exception) {
            true
        }
    }

    // ----------------------------------------------------------------------
    // Кнопка «Подключить дневник»
    // ----------------------------------------------------------------------

    private fun updateLinkButton(url: String) {
        val uri = Uri.parse(url)
        val host = (uri.host ?: "").lowercase()
        val path = uri.path ?: ""

        // Кнопку показываем только в дневнике и оценках — чтобы не мешала
        // в чатах, профиле и на экране входа.
        val mainPage = path.startsWith("/diary") || path.startsWith("/marks")

        linkButton.visibility =
            if (host == HOST && mainPage && !portalMode) View.VISIBLE else View.GONE
    }

    private fun showStatus(text: String) {
        portalBar.visibility = View.VISIBLE
        status.text = text
    }

    private fun hidePortalBar() {
        portalBar.visibility = View.GONE
    }

    private fun startPortal() {
        webView.evaluateJavascript("localStorage.getItem('nso_token') || ''") { value ->
            val token = (value ?: "").trim('"')

            if (token.length < 20 || token == "null") {
                toast("Сначала войдите в NSO Diary")
                webView.loadUrl(START_URL)
                return@evaluateJavascript
            }

            portalMode = true
            linking = false
            linkAttempts = 0
            portalToken = token

            linkButton.visibility = View.GONE
            showStatus("Открываем портал… Войдите через Госуслуги")
            webView.loadUrl(PORTAL_URL)
            startPortalPolling()
        }
    }

    private fun cancelPortal() {
        stopPortalPolling()
        portalMode = false
        linking = false
        linkAttempts = 0
        portalToken = ""
        hidePortalBar()
        webView.loadUrl(DIARY_URL)
    }

    // ----------------------------------------------------------------------
    // Портал: ждём, когда откроется дневник после входа через Госуслуги
    // ----------------------------------------------------------------------

    private fun onPortalPage(url: String) {
        val uri = Uri.parse(url)
        val host = (uri.host ?: "").lowercase()

        val match = Regex("/journal-app/u\\.(\\d+)").find(url)

        if (match != null) {
            portalUserId = "u." + match.groupValues[1]

            if (!linking) {
                linkPortal()
            }
            return
        }

        if (host.contains("gosuslugi") || host.contains("esia")) {
            showStatus("Войдите через Госуслуги — после входа всё сохранится само")
            return
        }

        if (host == "nso.ru" || host.endsWith(".nso.ru")) {
            if (url.contains("/authorize") ||
                url.contains("/login") ||
                url.contains("/journal-app")
            ) {
                showStatus("Войдите через Госуслуги — после входа всё сохранится само")
            }
            return
        }

        if (host == HOST) {
            // Пользователь сам вернулся на сайт — выходим из режима привязки
            stopPortalPolling()
            portalMode = false
            linking = false
            hidePortalBar()
            updateLinkButton(url)
        }
    }

    private fun linkPortal(retry: Boolean = false) {
        if ((linking && !retry) || linkAttempts >= 2) return

        linking = true
        linkAttempts += 1

        val cookies = portalCookies()

        if (cookies.isEmpty()) {
            if (linkAttempts < 2) {
                // Возможно, cookie ещё не успели записаться — пробуем ещё раз.
                handler.postDelayed({
                    if (portalMode) linkPortal(true) else linking = false
                }, 1500L)
            } else {
                linking = false
                showStatus("Не удалось прочитать cookies — нажмите «Обновить» или «Отмена»")
            }
            return
        }

        showStatus("Проверяем доступ к порталу…")

        val token = portalToken

        if (token.length < 20 || token == "null") {
            linking = false
            portalMode = false
            stopPortalPolling()
            hidePortalBar()
            webView.loadUrl(START_URL)
            return
        }

        Thread {
            val body = JSONObject()
                .put("cookies", cookies)
                .put("user_id", portalUserId)
                .toString()

            val answer = post("/api/eljur/session", token, body)

            runOnUiThread {
                if (answer.contains("\"ok\":true")) {
                    linkAttempts = 0
                    showStatus("Портал подключён. Загружаем оценки…")
                    sync(token)
                } else if (linkAttempts < 2) {
                    // Возможно, cookie ещё не успели записаться — пробуем ещё раз.
                    handler.postDelayed({
                        if (portalMode) linkPortal(true) else linking = false
                    }, 1800L)
                } else {
                    linking = false
                    showStatus(
                        "Не получилось: " + shortError(answer) +
                            ". Нажмите «Обновить» или «Отмена»"
                    )
                }
            }
        }.start()
    }

    private fun sync(token: String) {
        showStatus("Скачиваем оценки и домашку…")

        Thread {
            val answer = post(
                "/api/eljur/sync",
                token,
                JSONObject().put("weeks", SYNC_WEEKS).toString(),
            )

            runOnUiThread {
                linking = false

                if (answer.contains("\"ok\":true")) {
                    portalMode = false
                    linkAttempts = 0
                    stopPortalPolling()

                    showStatus("Готово: оценки и домашка обновлены")

                    handler.postDelayed({
                        hidePortalBar()
                        webView.loadUrl(MARKS_URL)
                    }, 1800L)
                } else {
                    linkAttempts = 2
                    showStatus(
                        "Ошибка синхронизации: " + shortError(answer) +
                            ". Нажмите «Обновить» или «Отмена»"
                    )
                }
            }
        }.start()
    }

    // ----------------------------------------------------------------------
    // Автопроверка входа (каждые 5 секунд) и ручная кнопка «Обновить»
    // ----------------------------------------------------------------------

    private fun startPortalPolling() {
        handler.removeCallbacks(portalPoll)
        if (portalMode) handler.post(portalPoll)
    }

    private fun stopPortalPolling() {
        handler.removeCallbacks(portalPoll)
    }

    private fun checkPortalNow() {
        if (!portalMode || linking || linkAttempts >= 2) return

        // SPA-портал может менять адрес без onPageFinished, поэтому смотрим
        // и location.href, и сам документ: вдруг дневник уже открыт.
        val probe = """(function(){
  try {
    var html = document.documentElement.innerHTML || '';
    var m = location.href.match(/journal-app\/u\.(\d+)/);
    if (!m) { m = html.match(/journal-app\/u\.(\d+)/); }
    if (m) return 'u.' + m[1];
    if (document.querySelector('.dnevnik-day, .dnevnik-lesson, .dnevnik-mark')) return 'diary';
    return '';
  } catch (e) { return ''; }
})()"""

        webView.evaluateJavascript(probe) { raw ->
            if (!portalMode || linking || linkAttempts >= 2) return@evaluateJavascript

            val value = (raw ?: "").trim('"')

            if (value.startsWith("u.")) {
                portalUserId = value
                linkPortal()
            } else if (value == "diary") {
                linkPortal()
            }
        }
    }

    private fun portalCookies(): String {
        val manager = CookieManager.getInstance()
        val jar = LinkedHashMap<String, String>()

        // Собираем cookie со всех путей портала: часть cookie живёт
        // только на /journal-app, а часть — на всём school.nso.ru.
        val urls = listOf(
            "https://school.nso.ru/journal-app/$portalUserId/",
            "https://school.nso.ru/journal-app/",
            "https://school.nso.ru/"
        )

        for (url in urls) {
            val raw = manager.getCookie(url) ?: continue

            for (part in raw.split(";")) {
                val item = part.trim()
                val index = item.indexOf('=')

                if (index > 0) {
                    jar[item.substring(0, index).trim()] = item.substring(index + 1).trim()
                }
            }
        }

        return jar.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    private fun manualPortalRefresh() {
        if (!portalMode || linking) return

        linkAttempts = 0
        linking = false
        showStatus("Проверяем вход…")
        checkPortalNow()

        // Если вход не распознан — перезагружаем страницу портала.
        handler.postDelayed({
            if (portalMode && !linking && linkAttempts == 0) {
                showStatus("Обновляем страницу портала…")
                webView.reload()
            }
        }, 1500L)

        handler.postDelayed({
            if (portalMode && !linking) checkPortalNow()
        }, 3200L)
    }

    // ----------------------------------------------------------------------
    // HTTP и мелочи
    // ----------------------------------------------------------------------

    private fun post(path: String, bearer: String, json: String): String {
        var connection: HttpURLConnection? = null

        try {
            connection = URL(API + path).openConnection() as HttpURLConnection
            connection.requestMethod = "POST"
            connection.connectTimeout = 20000
            connection.readTimeout = 90000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("Authorization", "Bearer $bearer")

            OutputStreamWriter(connection.outputStream, "UTF-8").use { it.write(json) }

            val stream = if (connection.responseCode in 200..299) {
                connection.inputStream
            } else {
                connection.errorStream
            }

            return stream.bufferedReader().use { it.readText() }
        } catch (error: Exception) {
            return "{\"detail\":\"${error.message}\"}"
        } finally {
            connection?.disconnect()
        }
    }

    private fun shortError(answer: String): String {
        return try {
            val detail = JSONObject(answer).opt("detail")

            when (detail) {
                is String -> detail
                is JSONObject -> detail.optString("message", detail.toString())
                else -> answer.take(140)
            }
        } catch (error: Exception) {
            answer.take(140)
        }
    }

    private fun shareApp() {
        try {
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(
                    Intent.EXTRA_TEXT,
                    "NSO Diary — школьный дневник нового поколения: https://diary-nso.vercel.app"
                )
            }

            startActivity(Intent.createChooser(send, "Поделиться NSO Diary"))
        } catch (error: Exception) {
            toast("Не получилось открыть меню «Поделиться»")
        }
    }

    private fun toast(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    }

    override fun onResume() {
        super.onResume()
        webView.onResume()
        webView.resumeTimers()
        if (portalMode) startPortalPolling()
    }

    override fun onPause() {
        stopPortalPolling()
        webView.onPause()
        webView.pauseTimers()
        super.onPause()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (portalMode) {
            cancelPortal()
        } else if (webView.canGoBack()) {
            webView.goBack()
        } else {
            super.onBackPressed()
        }
    }
}
