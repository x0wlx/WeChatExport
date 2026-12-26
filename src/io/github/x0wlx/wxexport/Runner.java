package io.github.x0wlx.wxexport;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FileWriter;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.crypto.Cipher;
import javax.crypto.CipherInputStream;
import javax.crypto.spec.SecretKeySpec;

/**
 * 主流程：定位目录 -> 优先复用微信进程内已开库 -> 推送联系人列表 -> 按选定范围与时间段导出。
 */
public class Runner {

    private static final AtomicBoolean RUNNING = new AtomicBoolean(false);

    private final Context ctx;
    private final ClassLoader cl;
    private final boolean force;
    private final long customStartMs;
    private final long customEndMs;
    private final List<String> filterTalkers;

    private File dataDir, microMsgDir, userDir, dbFile;
    private final StringBuilder log = new StringBuilder();
    private String logHead = "";

    public Runner(Context c, ClassLoader cl) {
        this(c, cl, false, 0L, 0L, null);
    }

    public Runner(Context c, ClassLoader cl, boolean force,
                  long startMs, long endMs, List<String> filterTalkers) {
        this.ctx = c;
        this.cl = cl;
        this.force = force;
        this.customStartMs = startMs;
        this.customEndMs = endMs;
        this.filterTalkers = filterTalkers;
    }

    /** 响应界面「选择联系人 / 刷新」请求：快速从活跃库拉出全部会话并广播给界面。 */
    public static void pushContactsAsync(Context ctx, ClassLoader cl) {
        try {
            Db db = Db.attachLive(cl, "EnMicroMsg.db");
            if (db == null) return;
            try {
                String tsv = Exporter.dumpContactsTsv(db);
                if (tsv != null && tsv.length() > 0) {
                    Status.emitContacts(tsv);
                }
            } finally {
                db.close();
            }
        } catch (Throwable ignored) {
        }
    }

    public static void bootLogOnly(Context ctx, String msg) {
        try {
            String ts = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date());
            String s = "==== " + ts + " " + Build.MANUFACTURER + " " + Build.MODEL
                    + " Android " + Build.VERSION.RELEASE + "\n" + msg + "\n";
            if (ctx != null) Out.writeText(ctx, "log.txt", s);
        } catch (Throwable ignored) {
        }
    }

    static File rootDir(Context ctx) {
        File base = null;
        try {
            base = ctx.getExternalFilesDir(null);
        } catch (Throwable ignored) {
        }
        if (base == null) base = ctx.getFilesDir();
        return new File(base, "WeChatExport");
    }

    public void run() {
        if (!RUNNING.compareAndSet(false, true)) {
            toast("正在导出中，请等待当前任务完成");
            return;
        }
        Db db = null;
        try {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
            Status.resetProgress();
            logHead = "==== " + new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date())
                    + " " + Build.MANUFACTURER + " " + Build.MODEL + " Android " + Build.VERSION.RELEASE
                    + (force ? " [手动触发]" : " [自动启动]") + "\n";
            say("模块已启动（" + FallbackHook.summary() + "）");
            Status.stage("连接中", "正在检查微信环境并接入数据库…");
            diag();
            flushLog();

            Map<String, String> cfg = readConfig();
            final int cfgDays = parseInt(cfg.get("days"), 0);
            final int intervalH = parseInt(cfg.get("interval_hours"), 6);
            File root = rootDir(ctx);
            root.mkdirs();
            File trigger = new File(root, "trigger");
            File lastOk = new File(root, "last_ok");

            locate();
            if (dbFile == null) {
                say("未找到 EnMicroMsg.db，请先登录微信后再试");
                flushLog();
                toast("未找到微信数据库，请先登录微信");
                Status.stage("未就绪", "未找到 EnMicroMsg.db，请先登录微信");
                return;
            }
            say("数据库: " + dbFile.getAbsolutePath() + " (" + (dbFile.length() / 1024 / 1024) + "MB)");
            flushLog();

            // 通道一：优先复用微信进程内活跃库
            Status.stage("连接中", "正在复用微信进程内活跃数据库…");
            db = waitAttachLive(8000);
            if (db != null) {
                say("已复用微信进程内活跃数据库，来源=" + db.source);
            }

            // 通道二：按 8.0.81 密钥规则独立只读开库
            if (db == null) {
                List<String> uins = readUins();
                say("候选 uin 数量: " + uins.size() + (uins.isEmpty() ? "" : "，首选=" + mask(uins.get(0))));
                Status.stage("连接中", "正在尝试打开 EnMicroMsg.db…");
                flushLog();
                db = tryOpen(uins);
            }

            // 通道三：兜底等待 WCDB 1 / WCDB 2 钩子
            if (db == null) {
                say("候选密钥未命中，等待微信打开数据库（最多 45 秒）");
                flushLog();
                Status.stage("等待微信开库", "请保持微信在前台并点进任意聊天，等待捕获数据库…");
                if (force) toast("正在等待微信打开数据库，请保持微信在前台…");
                db = waitHookOrLive(45000);
            }

            if (db == null) {
                say("开库失败：活跃库复用、密钥推导与钩子兜底均未成功");
                flushLog();
                toast("开库失败，请查看日志 " + Out.displayPath() + "log.txt");
                Status.outPath(Out.displayPath());
                Status.stage("失败", "无法打开数据库，请查看下方日志");
                return;
            }

            say("开库成功（通道=" + db.source + "）");
            // 开库后立刻同步联系人列表给界面
            try {
                String tsv = Exporter.dumpContactsTsv(db);
                if (tsv != null && tsv.length() > 0) Status.emitContacts(tsv);
            } catch (Throwable ignored) {
            }

            // 自动启动冷却期内：仅同步联系人、跳过自动导出，不弹误导性“开始导出”提示
            if (!force && !trigger.exists() && lastOk.exists() && intervalH > 0) {
                long age = System.currentTimeMillis() - lastOk.lastModified();
                if (age < intervalH * 3600000L) {
                    String msg = "已同步联系人（距上次自动导出不足 " + intervalH + " 小时，已跳过；随时可点「立即导出」）";
                    say(msg);
                    Status.outPath(Out.displayPath());
                    Status.stage("已就绪", msg);
                    flushLog();
                    return;
                }
            }

            long startMs = customStartMs;
            long endMs = customEndMs;
            if (!force && startMs <= 0 && endMs <= 0 && cfgDays > 0) {
                startMs = System.currentTimeMillis() - cfgDays * 86400000L;
            }

            flushLog();
            stateLog(db);
            String rangeDesc = Exporter.formatRangeLabel(startMs, endMs);
            toast("微信记录导出：开始（" + rangeDesc + "）");
            Status.stage("导出中", "正在读取会话（" + rangeDesc + "）…");

            Exporter ex = new Exporter(ctx, db, userDir, log, startMs, endMs,
                    new Asr(cfg.get("asr_url"), cfg.get("asr_key")),
                    filterTalkers,
                    new Runnable() {
                        @Override
                        public void run() {
                            flushLog();
                        }
                    });
            File zip = ex.exportAll();
            if (ex.isEmptyResult()) {
                String msg = "在「" + rangeDesc + "」范围内没有找到可导出的聊天记录";
                say(msg);
                Status.outPath(Out.displayPath());
                Status.stage("无记录", msg);
                toast("选定时间段或联系人内没有聊天记录");
            } else if (zip != null) {
                try {
                    lastOk.delete();
                    new FileOutputStream(lastOk).close();
                    trigger.delete();
                } catch (Throwable ignored) {
                }
                String loc = ex.getPublishedLocation();
                say("导出完成: " + (loc.length() > 0 ? loc : (Out.displayPath() + zip.getName())));
                Status.zipPath(zip.getName());
                Status.outPath(Out.displayPath());
                Status.stage("导出完成", "共 " + ex.getChatTotal() + " 个会话，" + ex.getMsgTotal() + " 条消息（" + rangeDesc + "）");
                toast("导出完成：" + zip.getName());
            } else {
                say("导出失败：未生成压缩包");
                toast("导出失败，请查看日志");
                Status.outPath(Out.displayPath());
                Status.stage("失败", "导出失败，请查看下方日志");
            }
            flushLog();
        } catch (Throwable e) {
            say("异常: " + e + "\n" + android.util.Log.getStackTraceString(e));
            flushLog();
            toast("导出出错，请查看日志");
            Status.stage("出错", "导出异常: " + e.getMessage());
        } finally {
            if (db != null) db.close();
            writeLog();
            RUNNING.set(false);
        }
    }

    private Db waitAttachLive(long timeoutMs) {
        long end = System.currentTimeMillis() + timeoutMs;
        while (true) {
            Db d = Db.attachLive(cl, "EnMicroMsg.db");
            if (d != null) return d;
            if (System.currentTimeMillis() >= end) return null;
            try {
                Thread.sleep(400);
            } catch (InterruptedException e) {
                return null;
            }
        }
    }

    private Db waitHookOrLive(long timeoutMs) {
        long end = System.currentTimeMillis() + timeoutMs;
        while (true) {
            Db live = Db.attachLive(cl, "EnMicroMsg.db");
            if (live != null) {
                say("等待期间捕获到微信活跃数据库，来源=" + live.source);
                return live;
            }
            byte[] pass = FallbackHook.peekKeyBytes("EnMicroMsg.db");
            if (pass != null) {
                say("兜底钩子捕获到口令，长度=" + pass.length);
                flushLog();
                Db opened = openWithCapturedKey(pass);
                if (opened != null) return opened;
            }
            if (System.currentTimeMillis() >= end) return null;
            try {
                Thread.sleep(300);
            } catch (InterruptedException e) {
                return null;
            }
        }
    }

    private Db openWithCapturedKey(byte[] pass) {
        Db db = openWithCandidatesBytes(new byte[][]{pass});
        if (db != null) return db;
        try {
            String s2 = new String(pass, "UTF-8").trim();
            if (s2.length() > 0) {
                return openWithCandidatesBytes(new byte[][]{s2.getBytes("UTF-8")});
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private void diag() {
        try {
            Class<?> c = Class.forName("com.tencent.wcdb.database.SQLiteDatabase", false, cl);
            int nOpen = 0;
            String rqSig = "无";
            for (Method m : c.getDeclaredMethods()) {
                if ("openDatabase".equals(m.getName())) nOpen++;
                if ("rawQuery".equals(m.getName()) && m.getParameterTypes().length == 2) {
                    rqSig = m.getParameterTypes()[0].getSimpleName() + "," + m.getParameterTypes()[1].getSimpleName();
                }
            }
            say("环境检测: WCDB1 在，openDatabase=" + nOpen + "，rawQuery=(" + rqSig + ")");
        } catch (Throwable e) {
            say("环境检测: 未找到 WCDB1 (" + e + ")");
        }
        try {
            Class.forName("com.tencent.wcdb.core.Database", false, cl);
            Class.forName("com.tencent.wcdb.compat.SQLiteDatabase", false, cl);
            say("环境检测: WCDB2 在");
        } catch (Throwable e) {
            say("环境检测: 未检测到 WCDB2 (" + e + ")");
        }
    }

    private void stateLog(Db db) {
        try {
            Cur c = db.raw("SELECT name FROM sqlite_master WHERE type='table'");
            List<String> names = new ArrayList<String>();
            if (c != null) {
                try {
                    while (c.next()) {
                        String n = c.str(0);
                        if (n != null) names.add(n);
                    }
                } finally {
                    c.close();
                }
            }
            say("库表统计: 共 " + names.size() + " 张表 | message=" + db.count("message")
                    + " | VoiceTransText=" + (names.contains("VoiceTransText") ? db.count("VoiceTransText") : 0));
        } catch (Throwable e) {
            say("读取表统计失败: " + e);
        }
    }

    private Map<String, String> readConfig() {
        Map<String, String> m = new HashMap<String, String>();
        try {
            File f = new File(rootDir(ctx), "config.txt");
            if (!f.exists()) {
                File d = f.getParentFile();
                if (d != null) d.mkdirs();
                FileOutputStream o = new FileOutputStream(f);
                String def = "# days=0 自动导出全部时间；days=30 仅自动导出最近30天\n"
                        + "# interval_hours=6 打开微信时自动导出的冷却间隔（小时）\n"
                        + "# asr_url= 可选在线语音转文字接口（留空则只用微信自带的 VoiceTransText）\n"
                        + "# asr_key= 接口密钥（没有就留空）\n"
                        + "days=0\ninterval_hours=6\n";
                o.write(def.getBytes("UTF-8"));
                o.close();
            }
            byte[] b = readAll(f);
            for (String line : new String(b, "UTF-8").split("\n")) {
                line = line.trim();
                if (line.length() == 0 || line.startsWith("#")) continue;
                int i = line.indexOf('=');
                if (i > 0) m.put(line.substring(0, i).trim(), line.substring(i + 1).trim());
            }
        } catch (Throwable e) {
            say("读配置失败: " + e);
        }
        return m;
    }

    private int parseInt(String s, int def) {
        try {
            return s == null ? def : Integer.parseInt(s.trim());
        } catch (Throwable e) {
            return def;
        }
    }

    private void locate() {
        File base = ctx.getFilesDir().getParentFile();
        dataDir = base;
        microMsgDir = new File(base, "MicroMsg");
        File[] ls = microMsgDir.listFiles();
        if (ls == null) {
            say("无法读取 MicroMsg 目录: " + microMsgDir.getAbsolutePath());
            return;
        }
        File best = null, bestDir = null;
        for (File d : ls) {
            if (!d.isDirectory()) continue;
            File f = new File(d, "EnMicroMsg.db");
            if (!f.exists()) continue;
            if (best == null || f.length() > best.length()) {
                best = f;
                bestDir = d;
            }
        }
        if (best == null) {
            best = findDb(microMsgDir, 3);
            if (best != null) bestDir = best.getParentFile();
        }
        dbFile = best;
        userDir = bestDir;
    }

    private static File findDb(File dir, int depth) {
        if (dir == null || depth < 0) return null;
        File[] ls = dir.listFiles();
        if (ls == null) return null;
        for (File f : ls) {
            if (f.isFile() && "EnMicroMsg.db".equals(f.getName())) return f;
        }
        for (File f : ls) {
            if (f.isDirectory() && depth > 0) {
                File hit = findDb(f, depth - 1);
                if (hit != null) return hit;
            }
        }
        return null;
    }

    private static final Pattern P_AUTH_UIN = Pattern.compile("name=\"_?auth_uin\"[^>]*value=\"([^\"]+)\"");
    private static final Pattern P_DEFAULT_UIN = Pattern.compile("name=\"default_uin\"[^>]*value=\"([^\"]+)\"");

    private List<String> readUins() {
        Set<String> set = new LinkedHashSet<String>();
        try {
            Class<?> kernel = Class.forName("jr0.i1", false, cl);
            Method mb = kernel.getDeclaredMethod("b");
            mb.setAccessible(true);
            Object acc = mb.invoke(null);
            if (acc != null) {
                try {
                    Method mh = acc.getClass().getDeclaredMethod("h");
                    mh.setAccessible(true);
                    Object v = mh.invoke(acc);
                    if (v instanceof Number && ((Number) v).longValue() != 0L) addUinVariants(set, ((Number) v).longValue());
                } catch (Throwable ignored) {
                }
                try {
                    Method mg = acc.getClass().getDeclaredMethod("g");
                    mg.setAccessible(true);
                    Object v = mg.invoke(acc);
                    if (v instanceof Number && ((Number) v).intValue() != 0) addUinVariants(set, ((Number) v).intValue());
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            SharedPreferences sp1 = ctx.getSharedPreferences("auth_info_key_prefs", Context.MODE_PRIVATE);
            int u1 = sp1.getInt("_auth_uin", 0);
            if (u1 != 0) addUinVariants(set, u1);
            long u1L = sp1.getLong("_auth_uin64", 0L);
            if (u1L != 0L) addUinVariants(set, u1L);
        } catch (Throwable ignored) {
        }
        try {
            SharedPreferences sp2 = ctx.getSharedPreferences("system_config_prefs", Context.MODE_PRIVATE);
            int u2 = sp2.getInt("default_uin", 0);
            if (u2 != 0) addUinVariants(set, u2);
        } catch (Throwable ignored) {
        }
        try {
            Class<?> p4 = Class.forName("com.tencent.mm.sdk.platformtools.p4", false, cl);
            Method mm = p4.getDeclaredMethod("M", String.class);
            mm.setAccessible(true);
            Object kv = mm.invoke(null, "system_config_prefs");
            if (kv != null) {
                try {
                    long v = (Long) kv.getClass().getMethod("getLong", String.class, long.class).invoke(kv, "default_uin64_timely", 0L);
                    if (v != 0L) addUinVariants(set, v);
                } catch (Throwable ignored) {
                }
                try {
                    int v = (Integer) kv.getClass().getMethod("getInt", String.class, int.class).invoke(kv, "default_uin_timely", 0);
                    if (v != 0) addUinVariants(set, v);
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        String x1 = readUinFrom(new File(dataDir, "shared_prefs/auth_info_key_prefs.xml"), P_AUTH_UIN);
        if (x1 != null) addUinString(set, x1);
        String x2 = readUinFrom(new File(dataDir, "shared_prefs/auth_info_key_prefs.xml"),
                Pattern.compile("name=\"_auth_uin\"[^>]*>\\s*([^<]+)<"));
        if (x2 != null) addUinString(set, x2);
        String x3 = readUinFrom(new File(dataDir, "shared_prefs/system_config_prefs.xml"), P_DEFAULT_UIN);
        if (x3 != null) addUinString(set, x3);

        List<String> list = new ArrayList<String>(set);
        String dn = userDir == null ? null : userDir.getName();
        if (dn != null && dn.matches("[0-9a-f]{32}")) {
            for (int i = 0; i < list.size(); i++) {
                String u = list.get(i);
                if (dn.equals(md5("mm" + u))) {
                    if (i > 0) {
                        list.remove(i);
                        list.add(0, u);
                    }
                    break;
                }
            }
        }
        return list;
    }

    private static void addUinVariants(Set<String> set, long v) {
        if (v == 0L) return;
        set.add(String.valueOf(v));
        set.add(String.valueOf((int) v));
        set.add(String.valueOf(v & 0xffffffffL));
    }

    private static void addUinString(Set<String> set, String raw) {
        set.add(raw);
        try {
            addUinVariants(set, Long.parseLong(raw.trim()));
        } catch (Throwable ignored) {
        }
    }

    private String readUinFrom(File p, Pattern pat) {
        try {
            if (!p.exists()) return null;
            String s = new String(readAll(p), "UTF-8");
            Matcher m = pat.matcher(s);
            if (m.find()) {
                String v = m.group(1).trim();
                if (v.length() > 0) return v;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private List<String> readImeis() {
        Set<String> imeis = new LinkedHashSet<String>();
        try {
            Class<?> cls = Class.forName("com.tencent.mm.storagebase.IMEISave", false, cl);
            Method ma = cls.getDeclaredMethod("a");
            ma.setAccessible(true);
            Object res = ma.invoke(null);
            if (res instanceof Collection) {
                for (Object item : (Collection<?>) res) {
                    if (item instanceof String && ((String) item).length() > 0) imeis.add((String) item);
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            File keyInfo = new File(ctx.getFilesDir(), "KeyInfo.bin");
            if (keyInfo.exists() && keyInfo.length() > 0) {
                Cipher cipher = Cipher.getInstance("RC4");
                cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec("_wEcHAT_".getBytes("UTF-8"), "RC4"));
                BufferedReader br = new BufferedReader(
                        new InputStreamReader(new CipherInputStream(new FileInputStream(keyInfo), cipher), "UTF-8"));
                try {
                    String line;
                    while ((line = br.readLine()) != null) {
                        line = line.trim();
                        if (line.length() > 0) imeis.add(line);
                    }
                } finally {
                    br.close();
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            String aid = Settings.Secure.getString(ctx.getContentResolver(), Settings.Secure.ANDROID_ID);
            if (aid != null && aid.length() > 0) imeis.add(aid);
        } catch (Throwable ignored) {
        }
        imeis.add("1234567890ABCDEF");
        imeis.add("");
        return new ArrayList<String>(imeis);
    }

    private Db tryOpen(List<String> uins) {
        if (uins == null || uins.isEmpty()) return null;
        List<String> imeis = readImeis();
        Set<String> keys = new LinkedHashSet<String>();
        for (String im : imeis) {
            for (String u : uins) {
                String m = md5(im + u);
                if (m != null) keys.add(m.substring(0, 7));
            }
        }
        return openWithCandidates(keys.toArray(new String[0]));
    }

    private Db openWithCandidates(String[] keys) {
        List<byte[]> bs = new ArrayList<byte[]>();
        for (String k : keys) {
            try {
                bs.add(k.getBytes("UTF-8"));
            } catch (Throwable ignored) {
            }
        }
        return openWithCandidatesBytes(bs.toArray(new byte[0][]));
    }

    private Db openWithCandidatesBytes(byte[][] keys) {
        int[][] specs = {
                {1024, 4000, 1},
                {4096, 4000, 1},
                {4096, 64000, 3},
                {4096, 256000, 4},
                {0, 0, 0}
        };
        Throwable lastErr = null;
        for (byte[] k : keys) {
            for (int[] s : specs) {
                try {
                    Db db = Db.open(cl, dbFile, k, s[0], s[1], s[2]);
                    say("独立只读开库成功 spec=" + s[0] + "/" + s[1] + "/v" + s[2] + " (" + db.source + ")");
                    return db;
                } catch (Throwable e) {
                    lastErr = e;
                }
            }
        }
        if (lastErr != null) say("候选密钥全部失败，最后异常: " + lastErr);
        return null;
    }

    private static String mask(String s) {
        if (s == null || s.length() <= 4) return "***";
        return s.substring(0, 2) + "***" + s.substring(s.length() - 2);
    }

    static String md5(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] b = md.digest(s.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (byte x : b) sb.append(String.format("%02x", x));
            return sb.toString();
        } catch (Throwable e) {
            return null;
        }
    }

    static byte[] readAll(File f) throws Exception {
        FileInputStreamHolder h = new FileInputStreamHolder(f);
        return h.readAll();
    }

    /** 仅写入日志与界面日志终端，不覆写界面主状态副标题 */
    private void say(String s) {
        log.append(s).append('\n');
        try {
            Status.logLine(s);
            Status.emit();
        } catch (Throwable ignored) {
        }
    }

    private void flushLog() {
        try {
            Out.writeText(ctx, "log.txt", logHead + log.toString());
        } catch (Throwable ignored) {
        }
    }

    private void writeLog() {
        try {
            File dir = rootDir(ctx);
            if (!dir.exists()) dir.mkdirs();
            FileWriter w = new FileWriter(new File(dir, "log.txt"), false);
            w.write(logHead);
            w.write(log.toString());
            w.close();
        } catch (Throwable ignored) {
        }
        flushLog();
    }

    private void toast(final String s) {
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            @Override
            public void run() {
                try {
                    Toast.makeText(ctx, s, Toast.LENGTH_LONG).show();
                } catch (Throwable ignored) {
                }
            }
        });
    }

    static class FileInputStreamHolder {
        private final File f;

        FileInputStreamHolder(File f) {
            this.f = f;
        }

        byte[] readAll() throws Exception {
            FileInputStream in = new FileInputStream(f);
            try {
                byte[] buf = new byte[(int) Math.min(f.length() + 16, 1 << 20)];
                int n = 0, r;
                while ((r = in.read(buf, n, buf.length - n)) > 0) {
                    n += r;
                    if (n == buf.length) break;
                }
                byte[] out = new byte[n];
                System.arraycopy(buf, 0, out, 0, n);
                return out;
            } finally {
                in.close();
            }
        }
    }
}
