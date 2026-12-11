package com.arcpocket.app

import android.annotation.SuppressLint
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {
    private lateinit var web: WebView

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = WebView(this)
        setContentView(web)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.webViewClient = WebViewClient()
        web.addJavascriptInterface(Bridge(), "NativeHttp")
        web.loadUrl("file:///android_asset/index.html")
    }

    // Relais réseau : fait les appels vers arctracker.io côté Android (pas de blocage CORS)
    inner class Bridge {
        @JavascriptInterface
        fun get(id: Int, url: String, headers: String) {
            thread {
                var status = 0
                var body = ""
                try {
                    val c = URL(url).openConnection() as HttpURLConnection
                    c.connectTimeout = 15000
                    c.readTimeout = 30000
                    val h = JSONObject(headers)
                    h.keys().forEach { c.setRequestProperty(it, h.getString(it)) }
                    status = c.responseCode
                    val s = if (status in 200..299) c.inputStream else c.errorStream
                    body = s?.bufferedReader()?.readText() ?: ""
                } catch (e: Exception) {
                    status = 0
                    body = e.toString()
                }
                runOnUiThread {
                    web.evaluateJavascript("window.__native($id,$status,${JSONObject.quote(body)})", null)
                }
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else super.onBackPressed()
    }
}
