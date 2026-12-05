package br.davi.xadrez;

import android.app.Activity;
import android.content.ContentValues;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

public class MainActivity extends Activity {
    // O app so mostra o site do Analisador (GitHub Pages). Melhorias no site chegam ao app
    // sem precisar gerar outro APK.
    static final String SITE = "https://davissribeiro.github.io/analisador-xadrez/";
    static final String SITE_HOST = "davissribeiro.github.io";
    static final int REQ_ARQUIVO = 7001;
    static final String COR = "#161513";

    private WebView web;
    private ValueCallback<Uri[]> seletor;
    // PGN recebido pelo "Compartilhar" que a pagina ainda nao confirmou. Fica aqui e e reenviado
    // a cada carga da pagina, porque o multi-thread recarrega a pagina uma vez na primeira abertura.
    private volatile String pgnPendente;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setStatusBarColor(Color.parseColor(COR));
        getWindow().setNavigationBarColor(Color.parseColor(COR));
        criarWeb();
        String txt = textoDoIntent(getIntent());
        if (txt != null) pgnPendente = txt;
        web.loadUrl(SITE);
    }

    private void criarWeb() {
        web = new WebView(this);
        web.setBackgroundColor(Color.parseColor(COR));
        setContentView(web, new ViewGroup.LayoutParams(-1, -1));

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);                  // localStorage e IndexedDB (historico)
        s.setMediaPlaybackRequiresUserGesture(false);  // deixa os sons de lance tocarem
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setTextZoom(100);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);

        web.addJavascriptInterface(new Ponte(), "AndroidApp");

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                if (!r.isForMainFrame()) return false;
                Uri u = r.getUrl();
                if (SITE_HOST.equals(u.getHost())) return false;
                abrirNoNavegador(u);
                return true;
            }

            @Override
            public void onPageFinished(WebView v, String url) {
                entregarPgn();
            }

            @Override
            public boolean onRenderProcessGone(WebView v, RenderProcessGoneDetail d) {
                // Falta de memoria ou queda do motor: reabre a tela em vez de fechar o app.
                runOnUiThread(() -> {
                    Toast.makeText(MainActivity.this, "O Analisador foi reiniciado.", Toast.LENGTH_LONG).show();
                    if (web != null) {
                        ViewGroup p = (ViewGroup) web.getParent();
                        if (p != null) p.removeView(web);
                        web.destroy();
                        web = null;
                    }
                    recreate();
                });
                return true;
            }
        });

        // Botao "Importar" (escolher o arquivo .json ou .pgn)
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
                if (seletor != null) seletor.onReceiveValue(null);
                seletor = cb;
                try {
                    startActivityForResult(p.createIntent(), REQ_ARQUIVO);
                } catch (Exception e) {
                    seletor = null;
                    return false;
                }
                return true;
            }
        });
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        if (req == REQ_ARQUIVO) {
            if (seletor != null) {
                seletor.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(res, data));
                seletor = null;
            }
            return;
        }
        super.onActivityResult(req, res, data);
    }

    // ---- Compartilhar > Analisador -------------------------------------------------------------

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        setIntent(i);
        String txt = textoDoIntent(i);
        if (txt != null) {
            pgnPendente = txt;
            entregarPgn();
        }
    }

    private String textoDoIntent(Intent i) {
        if (i == null || !Intent.ACTION_SEND.equals(i.getAction())) return null;
        CharSequence cs = i.getCharSequenceExtra(Intent.EXTRA_TEXT);
        if (cs != null && cs.toString().trim().length() > 0) return cs.toString();
        Uri u = i.getParcelableExtra(Intent.EXTRA_STREAM);   // o app tambem pode mandar um arquivo .pgn
        if (u != null) return lerUri(u);
        return null;
    }

    private String lerUri(Uri u) {
        try (InputStream in = getContentResolver().openInputStream(u)) {
            if (in == null) return null;
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            int total = 0;
            while ((n = in.read(buf)) > 0 && total < 2000000) {
                bo.write(buf, 0, n);
                total += n;
            }
            return new String(bo.toByteArray(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
    }

    /** Entrega o PGN pendente para a pagina. Roda na thread principal. */
    private void entregarPgn() {
        String t = pgnPendente;
        if (t == null || web == null) return;
        web.evaluateJavascript("if (window.receberPgn) window.receberPgn(" + JSONObject.quote(t) + ");", null);
    }

    // ---- Ponte com a pagina (window.AndroidApp) -----------------------------------------------

    class Ponte {
        /** Salva um texto na pasta Downloads. Devolve onde salvou, ou "" se nao conseguiu. */
        @JavascriptInterface
        public String salvarArquivo(String nome, String mime, String texto) {
            try {
                return gravar(nome, mime, texto);
            } catch (Exception e) {
                return "";
            }
        }

        /** Mantem a tela ligada enquanto a analise roda (a tela apagando pararia o motor). */
        @JavascriptInterface
        public void manterTelaLigada(boolean ligar) {
            runOnUiThread(() -> {
                if (ligar) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            });
        }

        /** A pagina avisa que recebeu o PGN; so entao o app para de reenviar. */
        @JavascriptInterface
        public void confirmarPgn() {
            pgnPendente = null;
        }
    }

    private String gravar(String nome, String mime, String texto) throws Exception {
        String seguro = nome.replaceAll("[\\\\/:*?\"<>|]", "_");
        byte[] bytes = texto.getBytes(StandardCharsets.UTF_8);
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues v = new ContentValues();
            v.put(MediaStore.MediaColumns.DISPLAY_NAME, seguro);
            v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
            v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
            v.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
            if (uri == null) return "";
            try (OutputStream o = getContentResolver().openOutputStream(uri)) {
                o.write(bytes);
            }
            ContentValues pronto = new ContentValues();
            pronto.put(MediaStore.MediaColumns.IS_PENDING, 0);
            getContentResolver().update(uri, pronto, null, null);
            String final_ = seguro;   // o Android pode ter acrescentado "(1)" ao nome
            try (Cursor c = getContentResolver().query(uri, new String[]{MediaStore.MediaColumns.DISPLAY_NAME}, null, null, null)) {
                if (c != null && c.moveToFirst()) final_ = c.getString(0);
            }
            return "Downloads/" + final_;
        }
        File dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
        if (dir == null) return "";
        dir.mkdirs();
        File f = new File(dir, seguro);
        try (OutputStream o = new FileOutputStream(f)) {
            o.write(bytes);
        }
        return f.getAbsolutePath();
    }

    // ---- Resto -----------------------------------------------------------------------------------

    private void abrirNoNavegador(Uri u) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, u));
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) web.goBack();
        else super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        if (web != null) {
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }
}

