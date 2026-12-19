package com.latraque.app;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Iterator;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {
    private static final String SITE_HOME = "https://arctracker.io/";
    // Lit l'état du bouton de synchro du site (en cours / prêt) et le message affiché à droite du bouton (texte, couleur, icône).
    private static final String STATE_JS =
            "(function(){try{"
            + "var n=function(s){return (s||'').replace(/\\s+/g,' ').trim()};"
            + "var all=document.querySelectorAll('button,[role=button],a'),b=null,i,t,st='none';"
            + "for(i=0;i<all.length;i++){t=n(all[i].innerText).toLowerCase();"
            + "if(t.indexOf('synchronisation en cours')>-1){b=all[i];st='running';break}"
            + "if(t.indexOf('synchroniser maintenant')>-1||t.indexOf('resynchroniser dans')>-1){b=all[i];st='idle';break}}"
            + "if(!b)return JSON.stringify({st:'none'});"
            + "var r=b.getBoundingClientRect(),w=document.createTreeWalker(document.body,NodeFilter.SHOW_TEXT),x,p,q,rg,cand=[];"
            + "while((x=w.nextNode())){"
            + "if(!n(x.nodeValue))continue;"
            + "p=x.parentElement;if(!p||b.contains(p))continue;"
            + "rg=document.createRange();rg.selectNodeContents(x);q=rg.getBoundingClientRect();"
            + "if(q.width<=0||q.height<=0)continue;"
            + "if(q.left>=r.right-2&&q.top<r.bottom&&q.bottom>r.top)cand.push({x:x,p:p,l:q.left,rt:q.right});"
            + "}"
            + "if(!cand.length)return JSON.stringify({st:st});"
            + "cand.sort(function(a,c){return a.l-c.l});"
            + "var txt=n(cand[0].x.nodeValue),end=cand[0].rt,k;"
            + "for(k=1;k<cand.length;k++){if(cand[k].l<=end+24){txt+=' '+n(cand[k].x.nodeValue);end=Math.max(end,cand[k].rt)}else break}"
            + "var col=getComputedStyle(cand[0].p).color,sv='',sl=cand[0].l,svs=document.querySelectorAll('svg'),best=null,bl=-1;"
            + "for(k=0;k<svs.length;k++){q=svs[k].getBoundingClientRect();"
            + "if(q.width<=0||b.contains(svs[k]))continue;"
            + "if(q.left>=r.right-2&&q.right<=sl+6&&q.top<r.bottom&&q.bottom>r.top&&q.left>bl){best=svs[k];bl=q.left}}"
            + "if(best)sv=best.outerHTML.slice(0,3000);"
            + "return JSON.stringify({st:st,t:txt,c:col,s:sv});"
            + "}catch(e){return JSON.stringify({st:'none'})}})()";

    private WebView web;   // l'appli (avec la passerelle NativeHttp)
    private WebView site;  // le site arctracker.io (sans passerelle), posé sous l'appli ou par-dessus
    private boolean siteOn = false;
    private boolean clearHist = false;
    private volatile boolean manualFlag = false; // modification manuelle détectée par l'appli
    private boolean bannerPending = false; // cadre rouge à poser sur le site à chaque ouverture
    private static final String BANNER_JS = "(function(){if(document.getElementById('lt-mf'))return;"
            + "var d=document.createElement('div');d.id='lt-mf';"
            + "d.style.cssText='position:fixed;bottom:8px;left:8px;right:8px;z-index:2147483647;background:#3a0d0d;"
            + "border:2px solid #e23b3b;color:#fff;border-radius:10px;padding:10px 40px 10px 12px;"
            + "font:14px/1.3 sans-serif;box-shadow:0 2px 10px rgba(0,0,0,.5)';"
            + "d.textContent='Modifications manuelles détectées, allez dans Paramètres / Réinitialiser la progression';"
            + "var x=document.createElement('button');x.textContent='×';x.setAttribute('aria-label','Fermer');"
            + "x.style.cssText='position:absolute;top:2px;right:4px;width:34px;height:34px;background:none;border:0;"
            + "color:#fff;font-size:26px;line-height:1';"
            + "x.onclick=function(){d.remove()};d.appendChild(x);document.documentElement.appendChild(d)})();";
    // 0 = rien à surveiller, 1 = site ouvert : on attend « Synchronisation en cours », 2 = appli au premier plan : on attend la fin
    private int phase = 0;
    private long phaseT0 = 0;
    private final Runnable watcher = new Runnable() {
        @Override
        public void run() {
            watch();
        }
    };
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService pool = Executors.newFixedThreadPool(4);

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF0E1820);

        // Le site : en dessous au départ, il passe au premier plan quand on l'ouvre.
        site = new WebView(this);
        site.setBackgroundColor(0xFF0E1820);
        WebSettings ss = site.getSettings();
        ss.setJavaScriptEnabled(true);
        ss.setDomStorageEnabled(true);
        ss.setAllowFileAccess(false);
        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(site, true);
        site.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, String url) {
                return !(url.startsWith("https://") || url.startsWith("http://"));
            }

            @Override
            public void onPageFinished(WebView v, String url) {
                if (clearHist) {
                    clearHist = false;
                    v.clearHistory();
                }
                if (bannerPending && url != null && url.startsWith(SITE_HOME)) {
                    bannerPending = false;
                    v.evaluateJavascript(BANNER_JS, null);
                }
            }
        });
        root.addView(site, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        // L'appli : au premier plan.
        web = new WebView(this);
        web.setBackgroundColor(0xFF0E1820);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true); // garde les clés et les réglages entre deux ouvertures et entre deux mises à jour
        s.setAllowFileAccess(true);
        web.addJavascriptInterface(new Bridge(), "NativeHttp");
        web.setWebViewClient(new WebViewClient());
        root.addView(web, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        setContentView(root);
        web.loadUrl("file:///android_asset/index.html");
    }

    /** Affiche le site par-dessus l'appli, qui continue de tourner dessous. */
    private void showSite(String url) {
        if (url == null || !url.startsWith(SITE_HOME)) url = SITE_HOME + "fr";
        clearHist = true;
        bannerPending = manualFlag;
        site.loadUrl(url);
        siteOn = true;
        site.bringToFront();
        site.requestFocus();
        phase = 1;
        phaseT0 = SystemClock.uptimeMillis();
        ui.removeCallbacks(watcher);
        ui.postDelayed(watcher, 800);
    }

    /** Décode la valeur renvoyée par evaluateJavascript (chaîne JSON) en texte brut. */
    private String decode(String v) {
        if (v == null) return "";
        try {
            Object o = new JSONTokener(v).nextValue();
            return o instanceof String ? (String) o : "";
        } catch (Exception e) {
            return "";
        }
    }

    /** Surveille la page du site : « Synchronisation en cours » -> retour à l'appli ; fin de synchro -> on prévient l'appli. */
    private void watch() {
        if (phase == 0) return;
        if (SystemClock.uptimeMillis() - phaseT0 > 180000) { // 3 minutes maximum
            if (phase == 2) notifyDone();
            phase = 0;
            return;
        }
        site.evaluateJavascript(STATE_JS, new ValueCallback<String>() {
            @Override
            public void onReceiveValue(String v) {
                onState(decode(v));
            }
        });
    }

    private void onState(String json) {
        String st = "none";
        try {
            st = new JSONObject(json).optString("st", "none");
        } catch (Exception e) {
            // page pas encore chargée
        }
        if (phase == 1 && siteOn && "running".equals(st)) {
            phase = 2;
            siteOn = false;
            web.bringToFront();
            web.requestFocus();
            web.evaluateJavascript("window.__siteRunning&&window.__siteRunning()", null);
        } else if (phase == 2 && "idle".equals(st)) {
            phase = 0;
            ui.postDelayed(new Runnable() {
                @Override
                public void run() {
                    notifyDone();
                }
            }, 700);
            return;
        }
        if (phase == 1) ui.postDelayed(watcher, 400);
        else if (phase == 2) ui.postDelayed(watcher, 1000);
    }

    /** La synchro du site est finie : on lit son message et on prévient l'appli. */
    private void notifyDone() {
        site.evaluateJavascript(STATE_JS, new ValueCallback<String>() {
            @Override
            public void onReceiveValue(String v) {
                web.evaluateJavascript("window.__siteDone&&window.__siteDone(" + (v == null ? "null" : v) + ")", null);
            }
        });
    }

    /** Retour manuel (touche Retour) : l'appli passe au premier plan, on lit le message du site et on prévient l'appli. */
    private void hideSite(final boolean clicked) {
        if (!siteOn) return;
        siteOn = false;
        phase = 0;
        ui.removeCallbacks(watcher);
        web.bringToFront();
        web.requestFocus();
        site.evaluateJavascript(STATE_JS, new ValueCallback<String>() {
            @Override
            public void onReceiveValue(String v) {
                web.evaluateJavascript("window.__siteClosed&&window.__siteClosed(" + clicked + ","
                        + (v == null ? "null" : v) + ")", null);
            }
        });
    }

    @Override
    public void onBackPressed() {
        if (siteOn) {
            if (site.canGoBack()) site.goBack();
            else hideSite(false);
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onDestroy() {
        phase = 0;
        ui.removeCallbacks(watcher);
        pool.shutdownNow();
        site.destroy();
        super.onDestroy();
    }

    /** Passerelle appelée par la page : requêtes réseau sans blocage CORS, écran allumé, ouverture du site. */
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

        @JavascriptInterface
        public void setManual(boolean manual) {
            manualFlag = manual;
        }

        @JavascriptInterface
        public void openSite(final String url) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    showSite(url);
                }
            });
        }

        @JavascriptInterface
        public void closeSite() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (siteOn) hideSite(false);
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
