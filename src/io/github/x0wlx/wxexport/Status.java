package io.github.x0wlx.wxexport;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;

import java.util.ArrayList;
import java.util.List;

/**
 * 微信进程里的模块状态 <-> 模块界面（io.github.x0wlx.wxexport）。
 */
public class Status {

    public static final String MODULE_VER = "2.7.2";
    public static final String TARGET_PKG = "io.github.x0wlx.wxexport";
    public static final String WECHAT_PKG = "com.tencent.mm";
    public static final String ACTION_STATUS = TARGET_PKG + ".ACTION_STATUS";
    public static final String ACTION_CONTACTS = TARGET_PKG + ".ACTION_CONTACTS";
    public static final String ACTION_PING = TARGET_PKG + ".ACTION_PING";
    public static final String ACTION_LOAD_CONTACTS = TARGET_PKG + ".ACTION_LOAD_CONTACTS";
    public static final String ACTION_EXPORT_NOW = TARGET_PKG + ".ACTION_EXPORT_NOW";

    public interface Listener {
        void onExportNow(long startMs, long endMs, boolean wantImages, List<String> talkers);
        void onLoadContacts();
    }

    private static volatile String stage = "未启动";
    private static volatile String detail = "";
    private static volatile String outPath = "";
    private static volatile String zipPath = "";
    private static volatile int cur = 0;
    private static volatile int total = 0;
    private static volatile String proc = "";
    private static volatile String logTail = "";
    private static volatile String cachedContactsTsv = "";

    private static Context ctx;
    private static BroadcastReceiver rx;
    private static Listener listener;
    private static boolean attached = false;

    public static synchronized void attach(Context c, String processName) {
        attach(c, processName, null);
    }

    public static synchronized void attach(Context c, String processName, Listener l) {
        if (c == null) return;
        try {
            Context app = c.getApplicationContext();
            ctx = app != null ? app : c;
        } catch (Throwable t) {
            ctx = c;
        }
        proc = processName == null ? "" : processName;
        if (l != null) listener = l;
        if (!attached) {
            try {
                rx = new BroadcastReceiver() {
                    @Override
                    public void onReceive(Context context, Intent intent) {
                        if (intent == null) return;
                        String act = intent.getAction();
                        Listener cb = listener;
                        if (ACTION_EXPORT_NOW.equals(act)) {
                            long startMs = intent.getLongExtra("startMs", 0L);
                            long endMs = intent.getLongExtra("endMs", 0L);
                            boolean wantImages = intent.getBooleanExtra("images", false);
                            ArrayList<String> talkers = intent.getStringArrayListExtra("talkers");
                            if (cb != null) cb.onExportNow(startMs, endMs, wantImages, talkers);
                        } else if (ACTION_LOAD_CONTACTS.equals(act)) {
                            if (cachedContactsTsv.length() > 0) emitContacts(cachedContactsTsv);
                            if (cb != null) cb.onLoadContacts();
                        }
                        emit();
                    }
                };
                IntentFilter f = new IntentFilter();
                f.addAction(ACTION_PING);
                f.addAction(ACTION_EXPORT_NOW);
                f.addAction(ACTION_LOAD_CONTACTS);
                if (Build.VERSION.SDK_INT >= 33) {
                    ctx.registerReceiver(rx, f, Context.RECEIVER_EXPORTED);
                } else {
                    ctx.registerReceiver(rx, f);
                }
                attached = true;
            } catch (Throwable ignored) {
            }
        }
        stage = "已挂载";
        detail = "模块已注入微信进程，正在准备导出";
        emit();
    }

    public static void resetProgress() {
        cur = 0;
        total = 0;
    }

    public static void stage(String newStage, String newDetail) {
        stage = newStage == null ? "" : newStage;
        if (newDetail != null) detail = newDetail;
        emit();
    }

    public static void detail(String d) {
        if (d == null) return;
        detail = d;
        emit();
    }

    public static void progress(int c, int t, String d) {
        cur = c;
        total = t;
        if (d != null) detail = d;
        emit();
    }

    public static void outPath(String p) {
        if (p != null) outPath = p;
        emit();
    }

    public static void zipPath(String p) {
        if (p != null) zipPath = p;
        emit();
    }

    public static void logLine(String line) {
        if (line == null) return;
        String tail = logTail;
        if (tail.length() > 3500) tail = tail.substring(tail.length() - 3500);
        logTail = tail + line + "\n";
    }

    public static void emitContacts(String tsv) {
        if (tsv == null) return;
        cachedContactsTsv = tsv;
        Context c = ctx;
        if (c == null) return;
        try {
            Intent i = new Intent(ACTION_CONTACTS);
            i.setPackage(TARGET_PKG);
            i.putExtra("tsv", tsv);
            i.putExtra("ts", System.currentTimeMillis());
            c.sendBroadcast(i);
        } catch (Throwable ignored) {
        }
    }

    public static void emit() {
        Context c = ctx;
        if (c == null) return;
        try {
            Intent i = new Intent(ACTION_STATUS);
            i.setPackage(TARGET_PKG);
            i.putExtra("stage", stage);
            i.putExtra("detail", detail);
            i.putExtra("path", outPath);
            i.putExtra("zip", zipPath);
            i.putExtra("cur", cur);
            i.putExtra("total", total);
            i.putExtra("proc", proc);
            i.putExtra("log", logTail);
            i.putExtra("hookVer", MODULE_VER);
            i.putExtra("ts", System.currentTimeMillis());
            c.sendBroadcast(i);
        } catch (Throwable ignored) {
        }
    }

    public static void pingWeChat(Context uiCtx) {
        try {
            Intent i = new Intent(ACTION_PING);
            i.setPackage(WECHAT_PKG);
            uiCtx.sendBroadcast(i);
        } catch (Throwable ignored) {
        }
    }

    public static void requestContacts(Context uiCtx) {
        try {
            Intent i = new Intent(ACTION_LOAD_CONTACTS);
            i.setPackage(WECHAT_PKG);
            uiCtx.sendBroadcast(i);
        } catch (Throwable ignored) {
        }
    }

    public static void requestExportNow(Context uiCtx, long startMs, long endMs, boolean wantImages, ArrayList<String> talkers) {
        try {
            Intent i = new Intent(ACTION_EXPORT_NOW);
            i.setPackage(WECHAT_PKG);
            i.putExtra("startMs", startMs);
            i.putExtra("endMs", endMs);
            i.putExtra("images", wantImages);
            if (talkers != null && !talkers.isEmpty()) {
                i.putStringArrayListExtra("talkers", talkers);
            }
            uiCtx.sendBroadcast(i);
        } catch (Throwable ignored) {
        }
    }
}
