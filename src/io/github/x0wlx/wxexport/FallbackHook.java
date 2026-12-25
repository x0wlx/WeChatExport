package io.github.x0wlx.wxexport;

import java.io.File;
import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import io.github.libxposed.api.XposedModule;

/**
 * WCDB 1 + WCDB 2 兜底钩子（libxposed 现代 API）。
 *
 * 覆盖微信 8.0.81 的两条数据库链路：
 *   1. WCDB 1：com.tencent.wcdb.database.SQLiteDatabase 的 openDatabase / open；
 *   2. WCDB 2（MicroMsg.NewDB）：com.tencent.wcdb.core.Database.setCipherKey
 *      与 com.tencent.wcdb.compat.SQLiteDatabase.openDatabase。
 *
 * 命中时同时记录：
 *   - 路径 -> 原始口令字节（BY_PATH）
 *   - 路径 -> 微信已打开的数据库对象弱引用（LIVE_WCDB1 / LIVE_WCDB2）
 */
public class FallbackHook {

    private static final Map<String, byte[]> BY_PATH =
            Collections.synchronizedMap(new HashMap<String, byte[]>());
    private static final Map<String, WeakReference<Object>> LIVE_WCDB1 =
            Collections.synchronizedMap(new HashMap<String, WeakReference<Object>>());
    private static final Map<String, WeakReference<Object>> LIVE_WCDB2 =
            Collections.synchronizedMap(new HashMap<String, WeakReference<Object>>());

    private static volatile byte[] anyKey;
    private static ClassLoader installedCl;
    private static volatile int hookedWcdb1 = 0;
    private static volatile int hookedWcdb2 = 0;

    public static synchronized int install(XposedModule mod, ClassLoader cl) {
        if (mod == null || cl == null) return 0;
        if (installedCl == cl) return hookedWcdb1 + hookedWcdb2;

        int h1 = 0;
        int h2 = 0;

        // 1. WCDB 1: com.tencent.wcdb.database.SQLiteDatabase
        try {
            Class<?> c = Class.forName("com.tencent.wcdb.database.SQLiteDatabase", false, cl);
            for (Method m : c.getDeclaredMethods()) {
                String name = m.getName();
                Class<?>[] pt = m.getParameterTypes();
                if ("openDatabase".equals(name) && pt.length >= 2) {
                    try {
                        mod.hook(m).intercept(chain -> {
                            String path = null;
                            try {
                                Object[] args = chain.getArgs().toArray();
                                path = recordArgs(args);
                            } catch (Throwable ignored) {
                            }
                            Object ret = chain.proceed();
                            try {
                                if (ret != null) {
                                    String p = path != null ? path : readPath(ret);
                                    if (p != null) LIVE_WCDB1.put(p, new WeakReference<Object>(ret));
                                }
                            } catch (Throwable ignored) {
                            }
                            return ret;
                        });
                        h1++;
                    } catch (Throwable ignored) {
                    }
                } else if ("open".equals(name) && pt.length >= 1 && pt[0] == byte[].class) {
                    try {
                        mod.hook(m).intercept(chain -> {
                            Object self = chain.getThisObject();
                            String path = readPath(self);
                            try {
                                Object a0 = chain.getArg(0);
                                if (a0 instanceof byte[]) recordKey(path, (byte[]) a0);
                            } catch (Throwable ignored) {
                            }
                            Object ret = chain.proceed();
                            try {
                                if (self != null) {
                                    String p = path != null ? path : readPath(self);
                                    if (p != null) LIVE_WCDB1.put(p, new WeakReference<Object>(self));
                                }
                            } catch (Throwable ignored) {
                            }
                            return ret;
                        });
                        h1++;
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        // 2. WCDB 2 (MicroMsg.NewDB): com.tencent.wcdb.core.Database.setCipherKey
        try {
            Class<?> c2 = Class.forName("com.tencent.wcdb.core.Database", false, cl);
            for (Method m : c2.getDeclaredMethods()) {
                if (!"setCipherKey".equals(m.getName())) continue;
                Class<?>[] pt = m.getParameterTypes();
                if (pt.length < 1 || pt[0] != byte[].class) continue;
                try {
                    mod.hook(m).intercept(chain -> {
                        Object self = chain.getThisObject();
                        try {
                            String path = readPath(self);
                            Object a0 = chain.getArg(0);
                            if (a0 instanceof byte[]) recordKey(path, (byte[]) a0);
                            if (self != null && path != null) {
                                LIVE_WCDB2.put(path, new WeakReference<Object>(self));
                            }
                        } catch (Throwable ignored) {
                        }
                        return chain.proceed();
                    });
                    h2++;
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }

        // 3. WCDB 2 compat: com.tencent.wcdb.compat.SQLiteDatabase.openDatabase
        try {
            Class<?> cc = Class.forName("com.tencent.wcdb.compat.SQLiteDatabase", false, cl);
            for (Method m : cc.getDeclaredMethods()) {
                if (!"openDatabase".equals(m.getName())) continue;
                if (m.getParameterTypes().length < 2) continue;
                try {
                    mod.hook(m).intercept(chain -> {
                        String path = null;
                        try {
                            Object[] args = chain.getArgs().toArray();
                            path = recordArgs(args);
                        } catch (Throwable ignored) {
                        }
                        Object ret = chain.proceed();
                        try {
                            if (ret != null) {
                                String p = path != null ? path : readPath(ret);
                                if (p != null) LIVE_WCDB2.put(p, new WeakReference<Object>(ret));
                            }
                        } catch (Throwable ignored) {
                        }
                        return ret;
                    });
                    h2++;
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }

        installedCl = cl;
        hookedWcdb1 = h1;
        hookedWcdb2 = h2;
        return h1 + h2;
    }

    public static String summary() {
        return "WCDB1 钩子 " + hookedWcdb1 + " 个，WCDB2 钩子 " + hookedWcdb2 + " 个";
    }

    private static String recordArgs(Object[] args) {
        if (args == null || args.length < 2) return null;
        String path = null;
        Object a0 = args[0];
        if (a0 instanceof String) path = (String) a0;
        else if (a0 instanceof File) path = ((File) a0).getAbsolutePath();
        for (Object a : args) {
            if (a instanceof byte[]) {
                recordKey(path, (byte[]) a);
            }
        }
        return path;
    }

    private static void recordKey(String path, byte[] raw) {
        if (raw == null || raw.length == 0) return;
        boolean blank = true;
        for (byte b : raw) {
            if (b != 0 && b != ' ' && b != '\n' && b != '\r' && b != '\t') {
                blank = false;
                break;
            }
        }
        if (blank) return;
        byte[] copy = new byte[raw.length];
        System.arraycopy(raw, 0, copy, 0, raw.length);
        anyKey = copy;
        if (path != null) BY_PATH.put(path, copy);
    }

    private static String readPath(Object dbObj) {
        if (dbObj == null) return null;
        try {
            Method gp = dbObj.getClass().getMethod("getPath");
            Object v = gp.invoke(dbObj);
            return v instanceof String ? (String) v : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static Object getLiveWcdb1(String dbName) {
        return matchLive(LIVE_WCDB1, dbName);
    }

    public static Object getLiveWcdb2(String dbName) {
        return matchLive(LIVE_WCDB2, dbName);
    }

    public static boolean hasLive(String dbName) {
        return getLiveWcdb1(dbName) != null || getLiveWcdb2(dbName) != null;
    }

    private static Object matchLive(Map<String, WeakReference<Object>> map, String dbName) {
        if (dbName == null) return null;
        synchronized (map) {
            for (Map.Entry<String, WeakReference<Object>> e : map.entrySet()) {
                if (e.getKey() != null && e.getKey().endsWith(dbName)) {
                    WeakReference<Object> ref = e.getValue();
                    Object obj = ref == null ? null : ref.get();
                    if (obj != null) return obj;
                }
            }
        }
        return null;
    }

    /** 等 EnMicroMsg.db 的口令（或已打开的活跃库对象）；等不到就取任意一个抓到的口令。 */
    public static byte[] awaitKeyBytes(ClassLoader cl, String dbName, long ms) {
        long end = System.currentTimeMillis() + ms;
        while (true) {
            byte[] hit = matchKey(dbName);
            if (hit != null) return hit;
            if (hasLive(dbName)) return null;
            if (System.currentTimeMillis() >= end) break;
            try {
                Thread.sleep(200);
            } catch (InterruptedException e) {
                break;
            }
        }
        byte[] hit = matchKey(dbName);
        return hit != null ? hit : anyKey;
    }

    public static byte[] peekKeyBytes(String dbName) {
        byte[] hit = matchKey(dbName);
        return hit != null ? hit : anyKey;
    }

    private static byte[] matchKey(String dbName) {
        if (dbName == null) return null;
        synchronized (BY_PATH) {
            for (Map.Entry<String, byte[]> e : BY_PATH.entrySet()) {
                if (e.getKey() != null && e.getKey().endsWith(dbName)) return e.getValue();
            }
        }
        return null;
    }
}
