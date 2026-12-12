package com.latraque.app;

import android.app.Activity;
import android.os.Bundle;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Iterator;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {

    private WebView web;
    private final ExecutorService pool = Executors.newFixedThreadPool(4);

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        web = new WebView(this);
        web.setBackgroundColor(0xFF0E1820);
        setContentView(web);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true); // garde les clés et les réglages entre deux ouvertures et entre deux mises à jour
        s.setAllowFileAccess(true);

        web.addJavascriptInterface(new Bridge(), "NativeHttp");
        web.setWebViewClient(new WebViewClient());
        web.loadUrl("file:///android_asset/index.html");
    }

    @Override
    protected void onDestroy() {
        pool.shutdownNow();
        super.onDestroy();
    }

    /** Passerelle appelée par la page : requêtes réseau sans blocage CORS, et écran allumé. */
    private class Bridge {

        @JavascriptInterface
        public void get(int id, String url, String headers) {
            run(id, "GET", url, headers, null);
        }

        @JavascriptInterface
        public void req(int id, String method, String url, String headers, String body) {
            run(id, method, url, headers, body);
        }

        @JavascriptInterface
        public void keepOn(final boolean on) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    web.setKeepScreenOn(on);
                }
            });
        }

        private void run(final int id, final String method, final String url, final String headers, final String body) {
            pool.execute(new Runnable() {
                @Override
                public void run() {
                    int status = 0;
                    String out = "";
                    JSONObject rh = new JSONObject();
                    try {
                        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                        c.setRequestMethod(method);
                        c.setConnectTimeout(20000);
                        c.setReadTimeout(45000);
                        JSONObject hj = new JSONObject(headers == null || headers.isEmpty() ? "{}" : headers);
                        Iterator<String> keys = hj.keys();
                        while (keys.hasNext()) {
                            String k = keys.next();
                            c.setRequestProperty(k, hj.getString(k));
                        }
                        if (body != null && !body.isEmpty() && !"GET".equals(method)) {
                            c.setDoOutput(true);
                            OutputStream os = c.getOutputStream();
                            os.write(body.getBytes("UTF-8"));
                            os.close();
                        }
                        status = c.getResponseCode();
                        InputStream in = status >= 400 ? c.getErrorStream() : c.getInputStream();
                        if (in != null) {
                            ByteArrayOutputStream bo = new ByteArrayOutputStream();
                            byte[] buf = new byte[8192];
                            int n;
                            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
                            in.close();
                            out = new String(bo.toByteArray(), "UTF-8");
                        }
                        String sid = c.getHeaderField("Mcp-Session-Id");
                        if (sid != null) rh.put("mcp-session-id", sid);
                    } catch (Exception e) {
                        status = 0;
                        out = "Erreur réseau : " + e.getMessage();
                    }
                    final String js = "window.__native(" + id + "," + status + "," + JSONObject.quote(out) + "," + rh.toString() + ")";
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            web.evaluateJavascript(js, null);
                        }
                    });
                }
            });
        }
    }
}
