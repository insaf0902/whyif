package com.insaf0902.whyif;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Insets;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.system.Os;
import android.system.OsConstants;
import android.util.Base64;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Collections;
import java.util.UUID;

/** Hosts the Whyif web app (assets/index.html) and gives it file picking, saving and sharing. */
public class MainActivity extends Activity {
    private static final String TAG = "Whyif";
    // A virtual https origin: the page needs a secure context for the WebCodecs H.264 encoder.
    private static final String HOST = "appassets.whyif.local";
    private static final String PAGE = "https://" + HOST + "/index.html";
    private static final int REQ_PICK = 1;
    private static final int REQ_STORAGE = 2;
    private static final long KEEP_CACHE_MS = 24L * 60 * 60 * 1000;

    private FrameLayout root;
    private WebView web;
    private boolean dark;
    private boolean pageReady;
    private ValueCallback<Uri[]> chooser;
    private Uri incoming;          // shared into the app, not yet handed to the page
    private String incomingToken;  // names the incoming file in the page's URL

    static File exportDir(Context c) { return new File(c.getCacheDir(), "export"); }
    private File pickDir() { return new File(getCacheDir(), "picked"); }

    // ------------------------------------------------------------------ lifecycle

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        root = new FrameLayout(this);
        // The content view must exist before anything touches the system bars: on Android 11+
        // Window.getInsetsController() throws a NullPointerException until it does.
        setContentView(root);
        root.setOnApplyWindowInsetsListener((v, insets) -> { applyInsets(v, insets); return insets; });
        int night = getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
        applyTheme(night == android.content.res.Configuration.UI_MODE_NIGHT_YES);

        new Thread(() -> { prune(exportDir(this)); prune(pickDir()); }).start();
        // After a rotation or process restart the launch intent is old news
        if (state == null) readShareIntent(getIntent());
        startWebView();
    }

    private void startWebView() {
        pageReady = false;
        try {
            web = new WebView(this);
        } catch (RuntimeException e) { // WebView disabled or mid-update
            Log.e(TAG, "WebView unavailable", e);
            web = null;
            TextView msg = new TextView(this);
            msg.setText("Whyif needs Android System WebView.\n\nPlease enable or update it in the Play Store, then reopen Whyif.");
            msg.setTextSize(17);
            msg.setGravity(Gravity.CENTER);
            msg.setPadding(64, 64, 64, 64);
            root.addView(msg);
            return;
        }
        web.setBackgroundColor(barColor());
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(false);
        s.setSupportZoom(false);
        s.setTextZoom(100);
        web.addJavascriptInterface(new Bridge(), "WhyifAndroid");
        web.setWebViewClient(new Client());
        web.setWebChromeClient(new Chrome());
        root.addView(web, new FrameLayout.LayoutParams(-1, -1));
        web.loadUrl(PAGE);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        readShareIntent(intent);
        deliverIncoming();
    }

    @Override protected void onPause() {
        super.onPause();
        // Stop preview playback, but keep timers so a conversion can finish in the background
        if (web != null) web.evaluateJavascript("document.querySelectorAll('video').forEach(function(v){v.pause()})", null);
    }

    @Override protected void onDestroy() {
        if (chooser != null) { chooser.onReceiveValue(null); chooser = null; }
        dropWebView();
        super.onDestroy();
    }

    private void dropWebView() {
        if (web == null) return;
        root.removeView(web);
        web.destroy();
        web = null;
        pageReady = false;
    }

    @SuppressWarnings("deprecation")
    @Override public void onBackPressed() {
        if (web == null || !pageReady) { super.onBackPressed(); return; }
        web.evaluateJavascript("!!(window.__whyifBack && window.__whyifBack())", handled -> {
            if (!"true".equals(handled) && !isFinishing()) finish();
        });
    }

    // ------------------------------------------------------------------ looks

    private int barColor() { return Color.parseColor(dark ? "#111110" : "#F3EFE6"); }

    @SuppressWarnings("deprecation")
    private void applyTheme(boolean toDark) {
        dark = toDark;
        int color = barColor();
        Window w = getWindow();
        root.setBackgroundColor(color); // shows behind the bars where Android draws edge to edge
        if (web != null) web.setBackgroundColor(color);
        w.setStatusBarColor(color);
        // Before Android 8 navigation buttons are always white, so keep that bar dark there
        w.setNavigationBarColor(dark || Build.VERSION.SDK_INT >= 26 ? color : Color.BLACK);
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController c = w.getInsetsController();
            int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                    | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            if (c != null) c.setSystemBarsAppearance(dark ? 0 : mask, mask);
        } else {
            int mask = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                    | (Build.VERSION.SDK_INT >= 26 ? View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR : 0);
            View decor = w.getDecorView();
            int flags = decor.getSystemUiVisibility();
            decor.setSystemUiVisibility(dark ? flags & ~mask : flags | mask);
        }
    }

    /** Android 15+ draws apps under the system bars; keep the page clear of them. */
    private void applyInsets(View v, WindowInsets insets) {
        if (Build.VERSION.SDK_INT < 35) return; // older versions already lay out inside the bars
        Insets i = insets.getInsets(WindowInsets.Type.systemBars()
                | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
        v.setPadding(i.left, i.top, i.right, i.bottom);
    }

    private void toast(String text) { Toast.makeText(this, text, Toast.LENGTH_LONG).show(); }

    // ------------------------------------------------------------------ page + file chooser

    private final class Client extends WebViewClient {
        @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest req) {
            Uri uri = req.getUrl();
            if (!HOST.equalsIgnoreCase(uri.getHost())) return null;
            String path = String.valueOf(uri.getPath());
            try {
                if ("/index.html".equals(path)) {
                    return new WebResourceResponse("text/html", "utf-8", getAssets().open("index.html"));
                }
                Uri shared = incoming;
                if (shared != null && path.equals("/incoming/" + incomingToken)) {
                    InputStream in = getContentResolver().openInputStream(shared);
                    if (in != null) return new WebResourceResponse("application/octet-stream", null, in);
                }
            } catch (IOException | RuntimeException e) {
                Log.w(TAG, "Could not serve " + path, e);
            }
            return new WebResourceResponse("text/plain", "utf-8", 404, "Not Found",
                    Collections.<String, String>emptyMap(), new ByteArrayInputStream(new byte[0]));
        }

        @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) {
            Uri uri = req.getUrl();
            if (HOST.equalsIgnoreCase(uri.getHost())) return false;
            try { startActivity(new Intent(Intent.ACTION_VIEW, uri)); } catch (RuntimeException ignored) { }
            return true;
        }

        /** The page's process died, usually out of memory. Without this Android kills the whole app. */
        @Override public boolean onRenderProcessGone(WebView v, RenderProcessGoneDetail detail) {
            if (chooser != null) chooser = null;
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            dropWebView();
            startWebView();
            toast("That was too much for this phone's memory. Try a smaller width or a shorter clip.");
            return true;
        }
    }

    private final class Chrome extends WebChromeClient {
        @Override public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams params) {
            if (chooser != null) chooser.onReceiveValue(null);
            chooser = cb;
            if (!openPicker(Intent.ACTION_OPEN_DOCUMENT) && !openPicker(Intent.ACTION_GET_CONTENT)) {
                chooser = null;
                cb.onReceiveValue(null);
                toast("No file picker app was found on this phone.");
            }
            return true;
        }
    }

    private boolean openPicker(String action) {
        Intent i = new Intent(action)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*")
                .putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"image/gif", "video/*"})
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivityForResult(i, REQ_PICK);
            return true;
        } catch (ActivityNotFoundException | SecurityException e) {
            return false;
        }
    }

    @Override protected void onActivityResult(int req, int result, Intent data) {
        super.onActivityResult(req, result, data);
        if (req != REQ_PICK) return;
        final Uri uri = result == RESULT_OK && data != null ? data.getData() : null;
        final ValueCallback<Uri[]> cb = chooser;
        chooser = null;
        if (cb == null) {
            // Android closed Whyif while the picker was open; open the pick in the reloaded page.
            if (uri != null) { setIncoming(uri); deliverIncoming(); }
            return;
        }
        if (uri == null) { cb.onReceiveValue(null); return; }
        new Thread(() -> {
            Uri usable = null;
            try { usable = makeSeekable(uri); }
            catch (IOException | RuntimeException e) { Log.w(TAG, "Pick failed", e); }
            final Uri done = usable;
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                if (done == null) toast("Could not read that file. If it is in the cloud, download it first.");
                cb.onReceiveValue(done == null ? null : new Uri[]{done});
            });
        }).start();
    }

    /**
     * The page reads picked files at random positions. Local files support that; cloud providers
     * (Drive, some galleries) may only stream, so those are copied into the cache first.
     */
    private Uri makeSeekable(Uri uri) throws IOException {
        try (ParcelFileDescriptor fd = getContentResolver().openFileDescriptor(uri, "r")) {
            if (fd != null && fd.getStatSize() > 0) {
                Os.lseek(fd.getFileDescriptor(), 0, OsConstants.SEEK_SET);
                return uri;
            }
        } catch (Exception notSeekable) {
            Log.i(TAG, "Copying picked file: " + notSeekable);
        }
        File dir = new File(pickDir(), UUID.randomUUID().toString());
        if (!dir.mkdirs()) throw new IOException("No cache space");
        File out = new File(dir, safeName(displayName(uri)));
        try (InputStream in = getContentResolver().openInputStream(uri); OutputStream os = new FileOutputStream(out)) {
            if (in == null) throw new IOException("Empty stream");
            copy(in, os);
        }
        return Uri.fromFile(out);
    }

    // ------------------------------------------------------------------ files shared into Whyif

    @SuppressWarnings("deprecation")
    private void readShareIntent(Intent intent) {
        if (intent == null || !Intent.ACTION_SEND.equals(intent.getAction())) return;
        Uri uri = null;
        try { uri = intent.getParcelableExtra(Intent.EXTRA_STREAM); } catch (RuntimeException ignored) { }
        ClipData clip = intent.getClipData();
        if (uri == null && clip != null && clip.getItemCount() > 0) uri = clip.getItemAt(0).getUri();
        // content: only. A file: link could point another app's request at Whyif's private files.
        if (uri != null && ContentResolver.SCHEME_CONTENT.equals(uri.getScheme())) setIncoming(uri);
    }

    private void setIncoming(Uri uri) {
        incomingToken = UUID.randomUUID().toString();
        incoming = uri;
        undelivered = true;
    }

    private boolean undelivered;

    private void deliverIncoming() {
        if (!undelivered || !pageReady || web == null) return;
        undelivered = false;
        String mime = null;
        try { mime = getContentResolver().getType(incoming); } catch (RuntimeException ignored) { }
        web.evaluateJavascript("window.__whyifReceive("
                + JSONObject.quote("https://" + HOST + "/incoming/" + incomingToken) + ","
                + JSONObject.quote(displayName(incoming)) + ","
                + JSONObject.quote(mime == null ? "" : mime) + ")", null);
    }

    private String displayName(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst() && c.getString(0) != null) return c.getString(0);
        } catch (RuntimeException ignored) { }
        String last = uri.getLastPathSegment();
        return last == null ? "media" : last;
    }

    // ------------------------------------------------------------------ calls from the page

    /** Methods run on WebView's bridge thread, never the main thread. */
    private final class Bridge {
        @JavascriptInterface public void pageReady() {
            runOnUiThread(() -> { pageReady = true; deliverIncoming(); });
        }

        @JavascriptInterface public void setTheme(String mode) {
            runOnUiThread(() -> { if (!isDestroyed()) applyTheme("dark".equals(mode)); });
        }

        @JavascriptInterface public void setBusy(boolean busy) {
            runOnUiThread(() -> {
                if (busy) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            });
        }

        /** Starts a file in the export cache. Returns "id/name", or "" on failure. */
        @JavascriptInterface public String beginFile(String name) {
            try {
                File dir = new File(exportDir(MainActivity.this), UUID.randomUUID().toString());
                if (!dir.mkdirs()) return "";
                File f = new File(dir, safeName(name));
                return f.createNewFile() ? dir.getName() + "/" + f.getName() : "";
            } catch (IOException e) {
                Log.w(TAG, "beginFile", e);
                return "";
            }
        }

        @JavascriptInterface public boolean appendChunk(String id, String base64) {
            try (OutputStream os = new FileOutputStream(exported(id), true)) {
                os.write(Base64.decode(base64, Base64.DEFAULT));
                return true;
            } catch (IOException | RuntimeException e) {
                Log.w(TAG, "appendChunk", e);
                return false;
            }
        }

        /** "OK", "PERMISSION" (asked; page is called back when granted) or an error message. */
        @JavascriptInterface public String saveFile(String id) {
            if (Build.VERSION.SDK_INT < 29 && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    != PackageManager.PERMISSION_GRANTED) {
                runOnUiThread(() -> requestPermissions(
                        new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_STORAGE));
                return "PERMISSION";
            }
            try {
                String where = saveToGallery(exported(id));
                runOnUiThread(() -> toast("Saved to " + where));
                return "OK";
            } catch (IOException | RuntimeException e) {
                Log.w(TAG, "saveFile", e);
                return "Could not save the file. Check that the phone has free storage.";
            }
        }

        @JavascriptInterface public String shareFile(String id) {
            try {
                File f = exported(id);
                Uri uri = ShareProvider.uriFor(f);
                Intent send = new Intent(Intent.ACTION_SEND)
                        .setType(ShareProvider.mimeOf(f.getName()))
                        .putExtra(Intent.EXTRA_STREAM, uri)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                send.setClipData(ClipData.newRawUri(f.getName(), uri)); // carries the read grant
                startActivity(Intent.createChooser(send, "Send with"));
                return "OK";
            } catch (IOException | RuntimeException e) {
                Log.w(TAG, "shareFile", e);
                return "Could not open the share menu.";
            }
        }
    }

    @Override public void onRequestPermissionsResult(int req, String[] perms, int[] results) {
        super.onRequestPermissionsResult(req, perms, results);
        if (req != REQ_STORAGE) return;
        if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
            if (web != null) web.evaluateJavascript("window.__whyifStorageGranted && window.__whyifStorageGranted()", null);
        } else {
            toast("Whyif needs storage access to save into your gallery.");
        }
    }

    // ------------------------------------------------------------------ files

    private File exported(String id) throws IOException {
        File dir = exportDir(this).getCanonicalFile();
        File f = new File(dir, id).getCanonicalFile();
        if (!f.getPath().startsWith(dir.getPath() + File.separator) || !f.isFile()) throw new IOException("Unknown file");
        return f;
    }

    @SuppressWarnings("deprecation")
    private String saveToGallery(File src) throws IOException {
        String name = src.getName();
        String mime = ShareProvider.mimeOf(name);
        boolean gif = mime.equals("image/gif");
        String folder = (gif ? Environment.DIRECTORY_PICTURES : Environment.DIRECTORY_MOVIES) + "/Whyif";

        if (Build.VERSION.SDK_INT >= 29) {
            ContentResolver cr = getContentResolver();
            ContentValues v = new ContentValues();
            v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
            v.put(MediaStore.MediaColumns.RELATIVE_PATH, folder);
            v.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri item = cr.insert(gif
                    ? MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                    : MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), v);
            if (item == null) throw new IOException("MediaStore refused the file");
            try (InputStream in = new FileInputStream(src); OutputStream os = cr.openOutputStream(item)) {
                if (os == null) throw new IOException("No output stream");
                copy(in, os);
            } catch (IOException | RuntimeException e) {
                cr.delete(item, null, null);
                throw e;
            }
            v.clear();
            v.put(MediaStore.MediaColumns.IS_PENDING, 0);
            cr.update(item, v, null, null);
            return folder;
        }

        File dir = new File(Environment.getExternalStorageDirectory(), folder);
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Cannot create " + dir);
        int dot = name.lastIndexOf('.');
        File out = new File(dir, name);
        for (int n = 1; out.exists(); n++) out = new File(dir, name.substring(0, dot) + " (" + n + ")" + name.substring(dot));
        try (InputStream in = new FileInputStream(src); OutputStream os = new FileOutputStream(out)) { copy(in, os); }
        MediaScannerConnection.scanFile(this, new String[]{out.getPath()}, new String[]{mime}, null);
        return folder;
    }

    private static String safeName(String name) {
        String s = String.valueOf(name).replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_");
        while (s.startsWith(".")) s = s.substring(1);
        if (s.length() > 80) s = s.substring(s.length() - 80); // keep the extension
        return s.isEmpty() ? "media" : s;
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[64 * 1024];
        for (int n; (n = in.read(buf)) != -1; ) out.write(buf, 0, n);
    }

    private static void prune(File dir) {
        File[] old = dir.listFiles();
        if (old == null) return;
        for (File d : old) {
            if (System.currentTimeMillis() - d.lastModified() < KEEP_CACHE_MS) continue;
            File[] files = d.listFiles();
            if (files != null) for (File f : files) f.delete();
            d.delete();
        }
    }
}
