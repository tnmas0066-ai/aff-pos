package com.barraks.pos;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Base64;
import android.view.View;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import com.sunmi.peripheral.printer.InnerPrinterCallback;
import com.sunmi.peripheral.printer.InnerPrinterManager;
import com.sunmi.peripheral.printer.SunmiPrinterService;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;

/**
 * แอปร้าน: เปิดโปรแกรม POS (หน้าเว็บเดิม) ในตัวแอป แล้วเพิ่ม window.SunmiBridge
 * ให้หน้าเว็บสั่งพิมพ์เข้าเครื่องพิมพ์ในตัว Sunmi ได้ตรง ๆ และบันทึกไฟล์ลง Download ได้
 */
public class MainActivity extends Activity {
    static final String APP_URL = "https://tnmas0066-ai.github.io/aff-pos/";
    static final int REQ_FILE = 11, REQ_CAM = 12;

    WebView web;
    volatile SunmiPrinterService printer;
    volatile String printerState = "binding";
    ValueCallback<Uri[]> fileCb;
    PermissionRequest pendingPerm;

    final InnerPrinterCallback printerCb = new InnerPrinterCallback() {
        @Override protected void onConnected(SunmiPrinterService service) { printer = service; printerState = "ready"; }
        @Override protected void onDisconnected() { printer = null; printerState = "binding"; bindPrinter(); }
    };

    void bindPrinter() {
        try {
            boolean ok = InnerPrinterManager.getInstance().bindService(this, printerCb);
            if (!ok) printerState = "none";
        } catch (Throwable e) {
            printerState = "none";
        }
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        bindPrinter();

        web = new WebView(this);
        setContentView(web);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setAllowFileAccess(false);
        // ให้ต่อเครื่องในร้านแบบ http (วง LAN) จากหน้าเว็บ https ได้
        if (Build.VERSION.SDK_INT >= 21) s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        s.setUserAgentString(s.getUserAgentString() + " BarRaksPOS/" + BuildConfigLite.version(this));

        web.addJavascriptInterface(new Bridge(), "SunmiBridge");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                String sc = u.getScheme() == null ? "" : u.getScheme();
                if (sc.equals("http") || sc.equals("https")) {
                    String host = u.getHost() == null ? "" : u.getHost();
                    // หน้าของโปรแกรมเปิดในแอป ลิงก์ภายนอก (Play Store, Google ฯลฯ) เปิดด้วยแอปอื่น
                    if (host.endsWith("github.io") || host.matches("^[0-9.]+$") || host.endsWith(".local") || host.equals("localhost")) return false;
                }
                try { startActivity(new Intent(Intent.ACTION_VIEW, u)); } catch (Exception e) { toast("เปิดลิงก์ไม่ได้"); }
                return true;
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onPermissionRequest(final PermissionRequest req) {
                runOnUiThread(new Runnable() { public void run() {
                    if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                        pendingPerm = req;
                        requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAM);
                    } else req.grant(req.getResources());
                }});
            }
            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
                if (fileCb != null) fileCb.onReceiveValue(null);
                fileCb = cb;
                try { startActivityForResult(p.createIntent(), REQ_FILE); }
                catch (Exception e) { fileCb = null; toast("เปิดหน้าเลือกไฟล์ไม่ได้"); return false; }
                return true;
            }
        });
        if (b != null) web.restoreState(b); else web.loadUrl(APP_URL);
    }

    /** ฟังก์ชันที่หน้าเว็บเรียกได้ผ่าน window.SunmiBridge */
    class Bridge {
        @JavascriptInterface public String status() { return printer != null ? "ready" : printerState; }

        @JavascriptInterface public String print(String b64) {
            SunmiPrinterService p = printer;
            if (p == null) { if (!"none".equals(printerState)) bindPrinter(); return "none".equals(printerState) ? "err:ไม่พบบริการพิมพ์ Sunmi ในเครื่องนี้" : "err:binding"; }
            try {
                byte[] data = Base64.decode(b64, Base64.DEFAULT);
                p.sendRAWData(data, null);
                return "ok";
            } catch (Throwable e) {
                return "err:" + e.getMessage();
            }
        }

        @JavascriptInterface public String saveFile(String name, String b64, String mime) {
            try {
                byte[] data = Base64.decode(b64, Base64.DEFAULT);
                String safe = name.replaceAll("[\\\\/:*?\"<>|]", "_");
                if (Build.VERSION.SDK_INT >= 29) {
                    ContentValues cv = new ContentValues();
                    cv.put(MediaStore.MediaColumns.DISPLAY_NAME, safe);
                    cv.put(MediaStore.MediaColumns.MIME_TYPE, mime == null || mime.isEmpty() ? "application/octet-stream" : mime);
                    cv.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                    Uri u = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                    if (u == null) return "err:บันทึกไม่ได้";
                    OutputStream o = getContentResolver().openOutputStream(u);
                    o.write(data); o.close();
                    return "ok:Download/" + safe;
                } else {
                    File dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
                    if (!dir.exists()) dir.mkdirs();
                    File f = new File(dir, safe);
                    FileOutputStream o = new FileOutputStream(f);
                    o.write(data); o.close();
                    return "ok:" + f.getAbsolutePath();
                }
            } catch (Throwable e) {
                return "err:" + e.getMessage();
            }
        }

        @JavascriptInterface public String version() { return BuildConfigLite.version(MainActivity.this); }
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        if (code == REQ_CAM && pendingPerm != null) {
            if (res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED) pendingPerm.grant(pendingPerm.getResources());
            else pendingPerm.deny();
            pendingPerm = null;
        }
    }

    @Override
    protected void onActivityResult(int code, int result, Intent data) {
        if (code == REQ_FILE && fileCb != null) {
            fileCb.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(result, data));
            fileCb = null;
            return;
        }
        super.onActivityResult(code, result, data);
    }

    @Override
    protected void onSaveInstanceState(Bundle out) { super.onSaveInstanceState(out); web.saveState(out); }

    @Override
    public void onBackPressed() {
        if (web.canGoBack()) { web.goBack(); return; }
        new AlertDialog.Builder(this).setMessage("ปิดโปรแกรมขาย?")
            .setPositiveButton("ปิด", (d, w) -> finish())
            .setNegativeButton("ยกเลิก", null).show();
    }

    @Override
    protected void onDestroy() {
        try { InnerPrinterManager.getInstance().unBindService(this, printerCb); } catch (Throwable e) { }
        super.onDestroy();
    }

    void toast(String m) { Toast.makeText(this, m, Toast.LENGTH_SHORT).show(); }

    static class BuildConfigLite {
        static String version(Activity a) {
            try { return a.getPackageManager().getPackageInfo(a.getPackageName(), 0).versionName; } catch (Exception e) { return "?"; }
        }
    }
}
