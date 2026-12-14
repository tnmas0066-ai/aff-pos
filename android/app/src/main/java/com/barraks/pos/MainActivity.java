package com.barraks.pos;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Base64;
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
import com.sunmi.peripheral.printer.InnerResultCallback;
import com.sunmi.peripheral.printer.SunmiPrinterService;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.util.HashMap;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * แอปร้าน: เปิดโปรแกรม POS (หน้าเว็บเดิม) ในตัวแอป แล้วเพิ่ม window.SunmiBridge ให้หน้าเว็บ
 * - พิมพ์เข้าเครื่องพิมพ์ในตัว Sunmi (print / textTest / info)
 * - พิมพ์ออกเครื่องพิมพ์ USB หรือบลูทูธที่ต่อกับเครื่องนี้ เช่น เครื่องพิมพ์สติ๊กเกอร์ (usbList / usbPrint / btList / btPrint)
 * - บันทึกไฟล์ลง Download (saveFile)
 */
public class MainActivity extends Activity {
    static final String APP_URL = "https://tnmas0066-ai.github.io/aff-pos/";
    static final int REQ_FILE = 11, REQ_CAM = 12, REQ_BT = 13;
    static final String ACTION_USB = "com.barraks.pos.USB_PERMISSION";
    static final UUID SPP = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");

    WebView web;
    volatile SunmiPrinterService printer;
    volatile String printerState = "binding";
    ValueCallback<Uri[]> fileCb;
    PermissionRequest pendingPerm;
    final HashMap<String, BluetoothSocket> btSockets = new HashMap<>();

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
        if (Build.VERSION.SDK_INT >= 21) s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        s.setUserAgentString(s.getUserAgentString() + " ShopPOS/" + appVersion());

        web.addJavascriptInterface(new Bridge(), "SunmiBridge");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                String sc = u.getScheme() == null ? "" : u.getScheme();
                if (sc.equals("http") || sc.equals("https")) {
                    String host = u.getHost() == null ? "" : u.getHost();
                    if (host.endsWith("github.io") || host.matches("^[0-9.]+$") || host.endsWith(".local") || host.equals("localhost")) return false;
                }
                try {
                    // intent: (เช่น ส่งงานไปแอป RawBT) ต้องแปลงเป็น Intent ก่อนเปิด
                    Intent it = sc.equals("intent") ? Intent.parseUri(u.toString(), Intent.URI_INTENT_SCHEME) : new Intent(Intent.ACTION_VIEW, u);
                    startActivity(it);
                } catch (Exception e) { toast("เปิดไม่ได้: ไม่พบแอปที่รองรับ"); }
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

    static String stateText(int st) {
        switch (st) {
            case 1: return "ปกติ";
            case 2: return "เครื่องพิมพ์กำลังเริ่มทำงาน";
            case 3: return "ติดต่อเครื่องพิมพ์ไม่ได้";
            case 4: return "กระดาษหมด";
            case 5: return "หัวพิมพ์ร้อนเกินไป";
            case 6: return "ฝาเครื่องพิมพ์เปิดอยู่";
            case 7: return "ใบมีดตัดกระดาษติด";
            case 8: return "ใบมีดตัดกระดาษกลับมาปกติแล้ว";
            case 9: return "ไม่พบกระดาษแบบมีเครื่องหมายดำ";
            case 505: return "ไม่พบเครื่องพิมพ์";
            case 507: return "อัปเดตเฟิร์มแวร์เครื่องพิมพ์ไม่สำเร็จ";
            default: return "สถานะ " + st;
        }
    }

    /** ส่งงานไปเครื่องพิมพ์ในตัว แล้วรอผล (ไม่เกิน 8 วินาที) */
    String sunmiRun(SunmiAction a) {
        SunmiPrinterService p = printer;
        if (p == null) {
            if (!"none".equals(printerState)) bindPrinter();
            return "none".equals(printerState) ? "err:ไม่พบบริการพิมพ์ Sunmi ในเครื่องนี้" : "err:binding";
        }
        try {
            int st = p.updatePrinterState();
            if (st != 1 && st != 2 && st != 8) return "err:" + stateText(st);
        } catch (Throwable e) { /* เครื่องรุ่นเก่าอาจไม่มีคำสั่งนี้ */ }
        final String[] out = {"ok"};
        final CountDownLatch done = new CountDownLatch(1);
        InnerResultCallback cb = new InnerResultCallback() {
            @Override public void onRunResult(boolean ok) { if (!ok) out[0] = "err:เครื่องพิมพ์ไม่รับงาน"; done.countDown(); }
            @Override public void onReturnString(String r) { }
            @Override public void onRaiseException(int code, String msg) { out[0] = "err:" + msg + " (" + code + ")"; done.countDown(); }
            @Override public void onPrintResult(int code, String msg) { if (code != 0) out[0] = "err:" + msg + " (" + code + ")"; done.countDown(); }
        };
        try {
            a.run(p, cb);
            done.await(8, TimeUnit.SECONDS);
            return out[0];
        } catch (Throwable e) {
            return "err:" + e.getMessage();
        }
    }

    interface SunmiAction { void run(SunmiPrinterService p, InnerResultCallback cb) throws Exception; }

    // ---------- USB (เครื่องพิมพ์ที่เสียบสายกับเครื่องนี้) ----------
    static String usbKey(UsbDevice d) { return d.getVendorId() + ":" + d.getProductId() + ":" + d.getDeviceName(); }

    UsbEndpoint bulkOut(UsbDevice d, int[] ifIndex) {
        for (int i = 0; i < d.getInterfaceCount(); i++) {
            UsbInterface itf = d.getInterface(i);
            for (int j = 0; j < itf.getEndpointCount(); j++) {
                UsbEndpoint ep = itf.getEndpoint(j);
                if (ep.getType() == UsbConstants.USB_ENDPOINT_XFER_BULK && ep.getDirection() == UsbConstants.USB_DIR_OUT) { ifIndex[0] = i; return ep; }
            }
        }
        return null;
    }

    UsbDevice findUsb(String key) {
        UsbManager m = (UsbManager) getSystemService(Context.USB_SERVICE);
        for (UsbDevice d : m.getDeviceList().values()) {
            String k = usbKey(d);
            if (k.equals(key) || k.startsWith(key.split(":").length >= 2 ? key.split(":")[0] + ":" + key.split(":")[1] + ":" : "#")) return d;
        }
        return null;
    }

    // ---------- บลูทูธ (เครื่องพิมพ์ที่จับคู่ไว้แล้วในการตั้งค่าบลูทูธ) ----------
    boolean btAllowed() {
        if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission("android.permission.BLUETOOTH_CONNECT") != PackageManager.PERMISSION_GRANTED) {
            runOnUiThread(new Runnable() { public void run() { requestPermissions(new String[]{"android.permission.BLUETOOTH_CONNECT"}, REQ_BT); } });
            return false;
        }
        return true;
    }

    /** ฟังก์ชันที่หน้าเว็บเรียกได้ผ่าน window.SunmiBridge (ทุกฟังก์ชันคืนค่าเป็นข้อความ) */
    class Bridge {
        @JavascriptInterface public String status() { return printer != null ? "ready" : printerState; }

        @JavascriptInterface public String info() {
            try {
                JSONObject o = new JSONObject();
                o.put("app", appVersion());
                o.put("service", status());
                SunmiPrinterService p = printer;
                if (p != null) {
                    try { int st = p.updatePrinterState(); o.put("state", st); o.put("stateText", stateText(st)); } catch (Throwable e) { o.put("state", -1); }
                    try { o.put("model", p.getPrinterModal()); } catch (Throwable e) { }
                    try { o.put("paper", p.getPrinterPaper() == 2 ? "80mm" : "58mm"); } catch (Throwable e) { }
                }
                o.put("device", Build.MANUFACTURER + " " + Build.MODEL);
                return o.toString();
            } catch (Throwable e) { return "{}"; }
        }

        @JavascriptInterface public String print(String b64) {
            final byte[] data = Base64.decode(b64, Base64.DEFAULT);
            return sunmiRun(new SunmiAction() { public void run(SunmiPrinterService p, InnerResultCallback cb) throws Exception { p.sendRAWData(data, cb); } });
        }

        /** เปิดลิ้นชักเก็บเงินที่ต่อกับเครื่อง Sunmi (ใช้คำสั่งของเครื่อง ถ้าไม่มีใช้ ESC p) — ไม่ตรวจกระดาษ เพราะกระดาษหมดก็ต้องเปิดลิ้นชักได้ */
        @JavascriptInterface public String openDrawer() {
            SunmiPrinterService p = printer;
            if (p == null) {
                if (!"none".equals(printerState)) bindPrinter();
                return "none".equals(printerState) ? "unsupported" : "err:binding";
            }
            try {
                java.lang.reflect.Method m = p.getClass().getMethod("openDrawer", InnerResultCallback.class);
                m.invoke(p, (Object) null);
                return "ok";
            } catch (Throwable e) { /* รุ่นที่ไม่มีคำสั่งนี้ ใช้ ESC p แทน */ }
            try {
                p.sendRAWData(new byte[]{0x1b, 0x70, 0x00, 0x19, (byte) 0xfa}, null);
                return "ok:raw";
            } catch (Throwable e) { return "err:" + e.getMessage(); }
        }

        /** พิมพ์ข้อความธรรมดาด้วยคำสั่งของ Sunmi เอง (ใช้ตรวจว่าเครื่องพิมพ์ทำงานไหม) */
        @JavascriptInterface public String textTest(final String text) {
            return sunmiRun(new SunmiAction() { public void run(SunmiPrinterService p, InnerResultCallback cb) throws Exception {
                p.printerInit(null);
                p.printText(text + "\n", null);
                p.lineWrap(4, cb);
            } });
        }

        @JavascriptInterface public String usbList() {
            JSONArray a = new JSONArray();
            try {
                UsbManager m = (UsbManager) getSystemService(Context.USB_SERVICE);
                for (UsbDevice d : m.getDeviceList().values()) {
                    if (bulkOut(d, new int[1]) == null) continue;
                    JSONObject o = new JSONObject();
                    o.put("key", usbKey(d));
                    String name = Build.VERSION.SDK_INT >= 21 ? d.getProductName() : null;
                    String maker = Build.VERSION.SDK_INT >= 21 ? d.getManufacturerName() : null;
                    o.put("name", (name != null ? name : "USB " + d.getVendorId() + ":" + d.getProductId()) + (maker != null ? " · " + maker : ""));
                    o.put("vid", d.getVendorId());
                    o.put("pid", d.getProductId());
                    o.put("allowed", m.hasPermission(d));
                    a.put(o);
                }
            } catch (Throwable e) { }
            return a.toString();
        }

        @JavascriptInterface public String usbPrint(String key, String b64) {
            UsbManager m = (UsbManager) getSystemService(Context.USB_SERVICE);
            UsbDevice d = findUsb(key);
            if (d == null) return "err:ไม่พบเครื่องพิมพ์ USB (ตรวจสายและไฟเครื่องพิมพ์)";
            if (!m.hasPermission(d)) {
                int fl = Build.VERSION.SDK_INT >= 31 ? 0x02000000 : 0; // FLAG_MUTABLE
                PendingIntent pi = PendingIntent.getBroadcast(MainActivity.this, 0, new Intent(ACTION_USB).setPackage(getPackageName()), fl);
                m.requestPermission(d, pi);
                return "err:permission";
            }
            int[] ifi = new int[1];
            UsbEndpoint ep = bulkOut(d, ifi);
            if (ep == null) return "err:อุปกรณ์นี้ไม่ใช่เครื่องพิมพ์";
            UsbDeviceConnection c = m.openDevice(d);
            if (c == null) return "err:เปิดเครื่องพิมพ์ไม่ได้ (มีแอปอื่นใช้อยู่?)";
            try {
                UsbInterface itf = d.getInterface(ifi[0]);
                if (!c.claimInterface(itf, true)) return "err:จองเครื่องพิมพ์ไม่ได้ (มีแอปอื่นใช้อยู่?)";
                byte[] data = Base64.decode(b64, Base64.DEFAULT);
                int chunk = 4096;
                for (int i = 0; i < data.length; i += chunk) {
                    int n = Math.min(chunk, data.length - i);
                    byte[] part = new byte[n];
                    System.arraycopy(data, i, part, 0, n);
                    int w = c.bulkTransfer(ep, part, n, 10000);
                    if (w < 0) return "err:ส่งข้อมูลไม่สำเร็จ";
                }
                c.releaseInterface(itf);
                return "ok";
            } catch (Throwable e) {
                return "err:" + e.getMessage();
            } finally {
                c.close();
            }
        }

        @JavascriptInterface public String btList() {
            JSONArray a = new JSONArray();
            try {
                if (!btAllowed()) return "[\"permission\"]";
                BluetoothAdapter ad = BluetoothAdapter.getDefaultAdapter();
                if (ad == null || !ad.isEnabled()) return a.toString();
                Set<BluetoothDevice> set = ad.getBondedDevices();
                for (BluetoothDevice d : set) {
                    JSONObject o = new JSONObject();
                    o.put("key", d.getAddress());
                    o.put("name", d.getName() == null ? d.getAddress() : d.getName());
                    a.put(o);
                }
            } catch (Throwable e) { }
            return a.toString();
        }

        @JavascriptInterface public String btPrint(String mac, String b64) {
            if (!btAllowed()) return "err:permission";
            byte[] data = Base64.decode(b64, Base64.DEFAULT);
            for (int attempt = 0; attempt < 2; attempt++) {
                try {
                    BluetoothSocket sk;
                    synchronized (btSockets) {
                        sk = btSockets.get(mac);
                        if (sk == null || !sk.isConnected()) {
                            BluetoothAdapter ad = BluetoothAdapter.getDefaultAdapter();
                            if (ad == null || !ad.isEnabled()) return "err:บลูทูธปิดอยู่";
                            ad.cancelDiscovery();
                            sk = ad.getRemoteDevice(mac).createRfcommSocketToServiceRecord(SPP);
                            sk.connect();
                            btSockets.put(mac, sk);
                        }
                    }
                    OutputStream o = sk.getOutputStream();
                    o.write(data);
                    o.flush();
                    return "ok";
                } catch (Throwable e) {
                    synchronized (btSockets) {
                        BluetoothSocket old = btSockets.remove(mac);
                        try { if (old != null) old.close(); } catch (Throwable x) { }
                    }
                    if (attempt == 1) return "err:ต่อบลูทูธไม่ได้ (เปิดเครื่องพิมพ์และจับคู่ไว้หรือยัง?) " + e.getMessage();
                }
            }
            return "err:?";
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

        @JavascriptInterface public String version() { return appVersion(); }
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
        synchronized (btSockets) { for (BluetoothSocket s : btSockets.values()) { try { s.close(); } catch (Throwable e) { } } btSockets.clear(); }
        super.onDestroy();
    }

    void toast(String m) { Toast.makeText(this, m, Toast.LENGTH_SHORT).show(); }

    String appVersion() {
        try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (Exception e) { return "?"; }
    }
}
