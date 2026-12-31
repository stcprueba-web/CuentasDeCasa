package com.cuentasdecasa.app;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import java.io.File;
import java.io.FileOutputStream;
import android.util.Base64;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.cert.X509Certificate;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import org.json.JSONObject;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

public class MainActivity extends Activity {

    private WebView web;
    private ValueCallback<Uri[]> fileCb;
    private static final int PICK_FILE = 42;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(0xFF0A2540);
        getWindow().setNavigationBarColor(0xFF0A2540);

        web = new WebView(this);
        web.setBackgroundColor(0xFF0A2540);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);   // localStorage: aquí se guardan tus datos
        s.setDatabaseEnabled(true);
        s.setAllowFileAccess(true);
        s.setTextZoom(100);

        web.addJavascriptInterface(new Bridge(), "Android");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                if ("file".equals(u.getScheme())) return false;
                startActivity(new Intent(Intent.ACTION_VIEW, u));
                return true;
            }
        });

        // Selector de archivos para "Importar extracto"
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
                if (fileCb != null) fileCb.onReceiveValue(null);
                fileCb = cb;
                Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("*/*");
                try {
                    startActivityForResult(Intent.createChooser(i, "Elige el extracto"), PICK_FILE);
                } catch (Exception e) {
                    fileCb = null;
                    return false;
                }
                return true;
            }
        });

        setContentView(web);
        if (savedInstanceState != null) web.restoreState(savedInstanceState);
        else web.loadUrl("file:///android_asset/index.html");
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == PICK_FILE && fileCb != null) {
            fileCb.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(res, data));
            fileCb = null;
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        web.saveState(out);
    }

    @Override
    public void onBackPressed() {
        // Si hay una ventana abierta (editar, personalizar), la cierra; si no, sale.
        web.evaluateJavascript(
            "(window.__volver?window.__volver():0)",
            res -> { if (!"1".equals(res)) MainActivity.super.onBackPressed(); });
    }

    class Bridge {
        @JavascriptInterface
        public void copy(String text) {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("Cuentas de casa", text));
        }

        // ---- NAS Synology (WebDAV) ----
        // La contraseña se guarda solo aquí (almacenamiento privado de la app), nunca en la página.
        private SharedPreferences prefs() {
            return getSharedPreferences("nas", Context.MODE_PRIVATE);
        }

        @JavascriptInterface
        public long appVersion() {
            try {
                android.content.pm.PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
                return Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode;
            } catch (Exception e) {
                return 0;
            }
        }

        // Descarga el APK del NAS y abre el instalador. Respuesta: 200 instalador abierto, 1 falta permiso, otro = error.
        @JavascriptInterface
        public void nasInstall(final String id, final String file) {
            new Thread(() -> {
                int status = 0;
                String res = "";
                try {
                    if (!file.matches("[A-Za-z0-9._-]+\\.apk")) throw new IllegalArgumentException("nombre de archivo no válido");
                    if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
                        status = 1;
                        runOnUiThread(() -> {
                            try {
                                startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + getPackageName())));
                            } catch (Exception ignored) {
                            }
                        });
                    } else {
                        SharedPreferences p = prefs();
                        String base = p.getString("url", "");
                        if (!base.endsWith("/")) base += "/";
                        URL u = new URL(base + file);
                        File out = ApkProvider.apkFile(MainActivity.this);
                        status = download(u, out, p.getString("user", ""), p.getString("pass", ""), p.getBoolean("insecure", false));
                        if (status == 200) {
                            runOnUiThread(() -> {
                                Intent i = new Intent(Intent.ACTION_VIEW);
                                i.setDataAndType(Uri.parse("content://" + ApkProvider.AUTH + "/actualizacion.apk"), "application/vnd.android.package-archive");
                                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                                startActivity(i);
                            });
                        } else res = "No se pudo descargar " + u;
                    }
                } catch (Exception e) {
                    status = 0;
                    res = e.getClass().getSimpleName() + ": " + e.getMessage();
                }
                final String js = "window.__nasCb&&window.__nasCb(" + JSONObject.quote(id) + "," + status + "," + JSONObject.quote(res) + ")";
                runOnUiThread(() -> web.evaluateJavascript(js, null));
            }).start();
        }

        // ---- Actualizaciones desde GitHub (público: no se envía ningún usuario ni contraseña) ----
        @JavascriptInterface
        public String ghRepo() {
            try {
                android.os.Bundle b = getPackageManager().getApplicationInfo(getPackageName(), android.content.pm.PackageManager.GET_META_DATA).metaData;
                String r = b == null ? null : b.getString("ghRepo");
                return r != null && r.matches("[A-Za-z0-9._-]+/[A-Za-z0-9._-]+") ? r : "";
            } catch (Exception e) {
                return "";
            }
        }

        @JavascriptInterface
        public void ghCheck(final String id) {
            new Thread(() -> {
                int status = 0;
                String res = "";
                try {
                    HttpURLConnection c = open(new URL("https://github.com/" + ghRepo() + "/releases/latest/download/version.json"));
                    status = c.getResponseCode();
                    if (status == 200) res = readAll(c.getInputStream());
                    c.disconnect();
                } catch (Exception e) {
                    status = 0;
                    res = e.getClass().getSimpleName() + ": " + e.getMessage();
                }
                answer(id, status, res);
            }).start();
        }

        // Respuesta: 200 instalador abierto, 1 falta permiso, otro = error.
        @JavascriptInterface
        public void ghInstall(final String id, final String version) {
            new Thread(() -> {
                int status = 0;
                String res = "";
                try {
                    if (!version.matches("[0-9]{1,10}")) throw new IllegalArgumentException("versión no válida");
                    if (!getPackageManager().canRequestPackageInstalls()) {
                        status = 1;
                        runOnUiThread(() -> {
                            try {
                                startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + getPackageName())));
                            } catch (Exception ignored) {
                            }
                        });
                    } else {
                        HttpURLConnection c = open(new URL("https://github.com/" + ghRepo() + "/releases/download/v" + version + "/CuentasDeCasa.apk"));
                        status = c.getResponseCode();
                        if (status == 200) {
                            try (InputStream is = c.getInputStream(); FileOutputStream os = new FileOutputStream(ApkProvider.apkFile(MainActivity.this))) {
                                byte[] buf = new byte[65536];
                                int n;
                                while ((n = is.read(buf)) > 0) os.write(buf, 0, n);
                            }
                            runOnUiThread(() -> {
                                Intent i = new Intent(Intent.ACTION_VIEW);
                                i.setDataAndType(Uri.parse("content://" + ApkProvider.AUTH + "/actualizacion.apk"), "application/vnd.android.package-archive");
                                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                                startActivity(i);
                            });
                        } else res = "GitHub respondió " + status;
                        c.disconnect();
                    }
                } catch (Exception e) {
                    status = 0;
                    res = e.getClass().getSimpleName() + ": " + e.getMessage();
                }
                answer(id, status, res);
            }).start();
        }

        private HttpURLConnection open(URL u) throws Exception {
            HttpURLConnection c = (HttpURLConnection) u.openConnection();
            c.setConnectTimeout(8000);
            c.setReadTimeout(60000);
            c.setUseCaches(false);
            return c;
        }

        private void answer(String id, int status, String res) {
            final String js = "window.__nasCb&&window.__nasCb(" + JSONObject.quote(id) + "," + status + "," + JSONObject.quote(res) + ")";
            runOnUiThread(() -> web.evaluateJavascript(js, null));
        }

        @JavascriptInterface
        public String nasConfig() {
            SharedPreferences p = prefs();
            try {
                JSONObject o = new JSONObject();
                for (String k : new String[]{"url", "user", "host", "port", "folder"}) o.put(k, p.getString(k, ""));
                o.put("https", p.getBoolean("https", false));
                o.put("insecure", p.getBoolean("insecure", false));
                o.put("hasPass", !p.getString("pass", "").isEmpty());
                return o.toString();
            } catch (Exception e) {
                return "{}";
            }
        }

        @JavascriptInterface
        public void nasSave(String json) {
            try {
                JSONObject o = new JSONObject(json);
                SharedPreferences.Editor ed = prefs().edit();
                if (o.optBoolean("clear")) {
                    ed.clear().apply();
                    lastChallenge = null;
                    return;
                }
                for (String k : new String[]{"url", "user", "host", "port", "folder"}) ed.putString(k, o.optString(k));
                ed.putBoolean("https", o.optBoolean("https"));
                ed.putBoolean("insecure", o.optBoolean("insecure"));
                String pass = o.optString("pass");
                if (!pass.isEmpty()) ed.putString("pass", pass);
                ed.commit();
                lastChallenge = null;
            } catch (Exception ignored) {
            }
        }

        private volatile String lastChallenge = null;

        @JavascriptInterface
        public void nasReq(final String id, final String method, final String file, final String body) {
            new Thread(() -> {
                int status = 0;
                String res = "";
                try {
                    SharedPreferences p = prefs();
                    String base = p.getString("url", "");
                    if (!base.endsWith("/")) base += "/";
                    if (!file.matches("[A-Za-z0-9._-]+")) throw new IllegalArgumentException("nombre de archivo no válido");
                    URL u = new URL(base + file);
                    String user = p.getString("user", ""), pass = p.getString("pass", "");
                    boolean insecure = p.getBoolean("insecure", false);
                    String m = "PUT".equals(method) ? "PUT" : "GET";
                    byte[] data = "PUT".equals(m) ? body.getBytes(StandardCharsets.UTF_8) : null;

                    // 1er intento: Digest si el NAS ya lo pidió antes; si no, Basic.
                    String ch = lastChallenge;
                    Result r = send(u, m, data, ch != null ? digest(ch, user, pass, m, u) : basic(user, pass), insecure);
                    // Si el NAS pide Digest, repetir con Digest.
                    if (r.status == 401) {
                        String d = r.challenge("Digest");
                        if (d != null) {
                            lastChallenge = d;
                            r = send(u, m, data, digest(d, user, pass, m, u), insecure);
                        } else if (ch != null) {
                            lastChallenge = null;
                            r = send(u, m, data, basic(user, pass), insecure);
                        }
                    }
                    status = r.status;
                    res = r.body;
                    if (status == 401) {
                        res = "El NAS pide: " + r.allChallenges() + " · usuario enviado: \"" + user + "\" · contraseña guardada: " + pass.length() + " caracteres · " + u;
                    } else if (status >= 300 && status < 400) {
                        res = "Redirige a " + r.location + " (prueba a marcar HTTPS)";
                    } else if (status >= 400) {
                        res = "Dirección usada: " + u;
                    }
                } catch (Exception e) {
                    status = 0;
                    res = e.getClass().getSimpleName() + ": " + e.getMessage();
                }
                final String js = "window.__nasCb&&window.__nasCb(" + JSONObject.quote(id) + "," + status + "," + JSONObject.quote(res) + ")";
                runOnUiThread(() -> web.evaluateJavascript(js, null));
            }).start();
        }
    }

    static class Result {
        int status;
        String body = "";
        String location;
        java.util.List<String> challenges = new java.util.ArrayList<>();

        String challenge(String scheme) {
            for (String c : challenges) if (c.trim().regionMatches(true, 0, scheme, 0, scheme.length())) return c;
            return null;
        }

        String allChallenges() {
            return challenges.isEmpty() ? "(nada)" : String.join(" | ", challenges);
        }
    }

    private static Result send(URL u, String method, byte[] data, String auth, boolean insecure) throws Exception {
        HttpURLConnection c = (HttpURLConnection) u.openConnection();
        if (c instanceof HttpsURLConnection && insecure) trustAll((HttpsURLConnection) c);
        c.setConnectTimeout(8000);
        c.setReadTimeout(30000);
        c.setUseCaches(false);
        c.setInstanceFollowRedirects(false);
        c.setRequestMethod(method);
        c.setRequestProperty("Authorization", auth);
        if (data != null) {
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            try (OutputStream os = c.getOutputStream()) {
                os.write(data);
            }
        }
        Result r = new Result();
        r.status = c.getResponseCode();
        r.location = c.getHeaderField("Location");
        java.util.Map<String, java.util.List<String>> h = c.getHeaderFields();
        for (java.util.Map.Entry<String, java.util.List<String>> e : h.entrySet())
            if (e.getKey() != null && e.getKey().equalsIgnoreCase("WWW-Authenticate")) r.challenges.addAll(e.getValue());
        InputStream is = r.status < 400 ? c.getInputStream() : c.getErrorStream();
        if (is != null) r.body = readAll(is);
        c.disconnect();
        return r;
    }

    private static String basic(String user, String pass) {
        return "Basic " + Base64.encodeToString((user + ":" + pass).getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
    }

    private static String md5(String s) throws Exception {
        byte[] d = java.security.MessageDigest.getInstance("MD5").digest(s.getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        for (byte b : d) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    private static String param(String h, String k) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?i)(?:^|[\\s,])" + k + "=(\"([^\"]*)\"|([^,\\s]*))").matcher(h);
        if (!m.find()) return null;
        return m.group(2) != null ? m.group(2) : m.group(3);
    }

    private static String digest(String h, String user, String pass, String method, URL u) throws Exception {
        String realm = param(h, "realm"), nonce = param(h, "nonce"), qop = param(h, "qop"), opaque = param(h, "opaque"), alg = param(h, "algorithm");
        String uri = u.getPath() + (u.getQuery() != null ? "?" + u.getQuery() : "");
        String cnonce = Long.toHexString(Double.doubleToLongBits(Math.random())), nc = "00000001";
        String ha1 = md5(user + ":" + realm + ":" + pass);
        if (alg != null && alg.equalsIgnoreCase("MD5-sess")) ha1 = md5(ha1 + ":" + nonce + ":" + cnonce);
        String ha2 = md5(method + ":" + uri);
        boolean auth = qop != null && java.util.Arrays.asList(qop.split("\\s*,\\s*")).contains("auth");
        String resp = auth ? md5(ha1 + ":" + nonce + ":" + nc + ":" + cnonce + ":auth:" + ha2) : md5(ha1 + ":" + nonce + ":" + ha2);
        StringBuilder sb = new StringBuilder("Digest username=\"" + user + "\", realm=\"" + realm + "\", nonce=\"" + nonce + "\", uri=\"" + uri + "\", response=\"" + resp + "\"");
        if (auth) sb.append(", qop=auth, nc=").append(nc).append(", cnonce=\"").append(cnonce).append("\"");
        if (opaque != null) sb.append(", opaque=\"").append(opaque).append("\"");
        if (alg != null) sb.append(", algorithm=").append(alg);
        return sb.toString();
    }

    // Descarga un archivo del NAS a disco (Basic y, si el NAS lo pide, Digest).
    private static int download(URL u, File out, String user, String pass, boolean insecure) throws Exception {
        String auth = basic(user, pass);
        for (int intento = 0; intento < 2; intento++) {
            HttpURLConnection c = (HttpURLConnection) u.openConnection();
            if (c instanceof HttpsURLConnection && insecure) trustAll((HttpsURLConnection) c);
            c.setConnectTimeout(8000);
            c.setReadTimeout(60000);
            c.setRequestProperty("Authorization", auth);
            int st = c.getResponseCode();
            if (st == 401 && intento == 0) {
                String d = null;
                java.util.List<String> hs = c.getHeaderFields().get("WWW-Authenticate");
                if (hs == null) hs = c.getHeaderFields().get("www-authenticate");
                if (hs != null) for (String h : hs) if (h.trim().toLowerCase().startsWith("digest")) d = h;
                c.disconnect();
                if (d == null) return st;
                auth = digest(d, user, pass, "GET", u);
                continue;
            }
            if (st != 200) {
                c.disconnect();
                return st;
            }
            try (InputStream is = c.getInputStream(); FileOutputStream os = new FileOutputStream(out)) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = is.read(buf)) > 0) os.write(buf, 0, n);
            }
            c.disconnect();
            return 200;
        }
        return 0;
    }

    private static String readAll(InputStream is) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = is.read(buf)) > 0) out.write(buf, 0, n);
        is.close();
        return out.toString("UTF-8");
    }

    // Solo si marcas "certificado propio de Synology": acepta el certificado del NAS sin comprobarlo.
    private static void trustAll(HttpsURLConnection c) throws Exception {
        TrustManager[] tm = {new X509TrustManager() {
            public void checkClientTrusted(X509Certificate[] a, String b) {}
            public void checkServerTrusted(X509Certificate[] a, String b) {}
            public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        }};
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(null, tm, new java.security.SecureRandom());
        c.setSSLSocketFactory(ctx.getSocketFactory());
        c.setHostnameVerifier((h, s) -> true);
    }
}
