package io.github.x0wlx.wxexport;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collection;

/**
 * 微信 8.0.81 数据库访问层（全反射，零编译期依赖）：
 *   1. 优先复用微信进程内已解密打开的活跃数据库实例（WCDB 2 / WCDB 1 / MMKernel），无需猜密钥、无锁冲突；
 *   2. 独立只读开库兜底：同时支持 WCDB 1 (wcdb.database.SQLiteDatabase) 与 WCDB 2 (wcdb.compat.SQLiteDatabase)；
 *   3. 修复原版两大 100% 致命 Bug：
 *      - rawQuery 真实签名为 rawQuery(String, Object[])，而非 rawQuery(String, String[])；
 *      - SQLiteCipherSpec 真实方法名为 setKDFIteration(int)，且必须设置 setSQLCipherVersion(1) / withHMACEnabled(false)。
 */
public class Db {

    public Object handle;
    public String source = "";
    private Method rawQuery;
    private boolean rawQueryTakesObjectArray;
    private boolean owned;

    /**
     * 通道一：尝试直接复用微信进程内已经打开的 EnMicroMsg.db 实例（owned=false，close 时绝不关闭微信原库）。
     */
    public static Db attachLive(ClassLoader cl, String dbName) {
        if (cl == null || dbName == null) return null;

        // 1A. FallbackHook 捕获的 WCDB 2 对象（wcdb.core.Database 或 wcdb.compat.SQLiteDatabase）
        try {
            Object obj = FallbackHook.getLiveWcdb2(dbName);
            Db d = wrapHandle(cl, obj, false, "live-wcdb2-hook");
            if (d != null) return d;
        } catch (Throwable ignored) {
        }

        // 1B. FallbackHook 捕获的 WCDB 1 对象（wcdb.database.SQLiteDatabase）
        try {
            Object obj = FallbackHook.getLiveWcdb1(dbName);
            Db d = wrapHandle(cl, obj, false, "live-wcdb1-hook");
            if (d != null) return d;
        } catch (Throwable ignored) {
        }

        // 1C. WCDB 1 静态活跃库表 SQLiteDatabase.getActiveDatabases()
        try {
            Class<?> dbCls = Class.forName("com.tencent.wcdb.database.SQLiteDatabase", false, cl);
            Method m = dbCls.getDeclaredMethod("getActiveDatabases");
            m.setAccessible(true);
            Object list = m.invoke(null);
            if (list instanceof Collection) {
                for (Object item : (Collection<?>) list) {
                    String path = readPath(item);
                    if (path != null && path.endsWith(dbName)) {
                        Db d = wrapHandle(cl, item, false, "live-wcdb1-active");
                        if (d != null) return d;
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        // 1D. 微信 8.0.81 MMKernel CoreStorage (jr0.i1.x() -> jr0.a0.f -> Lym5/b0 或 Lym5/d0)
        try {
            Class<?> kernel = Class.forName("jr0.i1", false, cl);
            Method mx = kernel.getDeclaredMethod("x");
            mx.setAccessible(true);
            Object storage = mx.invoke(null);
            if (storage != null) {
                Db d = extractFromStorage(cl, storage, dbName);
                if (d != null) return d;
            }
        } catch (Throwable ignored) {
        }

        return null;
    }

    private static Db extractFromStorage(ClassLoader cl, Object storage, String dbName) {
        // 先检查常见字段 f，再扫描全部实例字段以增强兼容性
        Field[] fields = storage.getClass().getDeclaredFields();
        for (Field f : fields) {
            try {
                f.setAccessible(true);
                Object val = f.get(storage);
                if (val == null) continue;
                String path = readPath(val);
                if (path == null || !path.endsWith(dbName)) continue;

                // 情况 1：WCDB 2 包装类（如 Lym5/b0），内含 com.tencent.wcdb.compat.SQLiteDatabase 字段
                for (Field sf : val.getClass().getDeclaredFields()) {
                    try {
                        sf.setAccessible(true);
                        Object inner = sf.get(val);
                        if (inner != null && inner.getClass().getName().endsWith("SQLiteDatabase")) {
                            Db d = wrapHandle(cl, inner, false, "live-kernel-compat");
                            if (d != null) return d;
                        }
                    } catch (Throwable ignored) {
                    }
                }

                // 情况 2：WCDB 1 包装类（如 Lym5/d0），有返回 SQLiteDatabase 的无参方法 Q()
                for (Method sm : val.getClass().getDeclaredMethods()) {
                    if (sm.getParameterTypes().length == 0
                            && sm.getReturnType().getName().endsWith("SQLiteDatabase")) {
                        try {
                            sm.setAccessible(true);
                            Object inner = sm.invoke(val);
                            Db d = wrapHandle(cl, inner, false, "live-kernel-wcdb1");
                            if (d != null) return d;
                        } catch (Throwable ignored) {
                        }
                    }
                }

                // 情况 3：本身可直接执行查询（如 Lel5/k0 的 u(String, String[]) / C(String, String[])）
                Db d = wrapHandle(cl, val, false, "live-kernel-direct");
                if (d != null) return d;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static Db wrapHandle(ClassLoader cl, Object obj, boolean owned, String src) {
        if (obj == null) return null;
        Object target = obj;
        // 如果是 com.tencent.wcdb.core.Database，先用 wcdb.compat.SQLiteDatabase.wrap(...) 包装出 rawQuery 能力
        if ("com.tencent.wcdb.core.Database".equals(obj.getClass().getName())) {
            try {
                Class<?> compatCls = Class.forName("com.tencent.wcdb.compat.SQLiteDatabase", false, cl);
                Class<?> coreCls = Class.forName("com.tencent.wcdb.core.Database", false, cl);
                Method wrap = compatCls.getMethod("wrap", coreCls);
                target = wrap.invoke(null, obj);
                if (target == null) return null;
            } catch (Throwable e) {
                return null;
            }
        }

        Method rq = findRawQuery(target.getClass());
        if (rq == null) return null;

        Db d = new Db();
        d.handle = target;
        d.rawQuery = rq;
        d.rawQueryTakesObjectArray = rq.getParameterTypes()[1] == Object[].class;
        d.owned = owned;
        d.source = src;
        if (d.str("SELECT count(*) FROM sqlite_master") != null) {
            return d;
        }
        if (owned) d.close();
        return null;
    }

    /**
     * 通道二：独立只读开库（依次尝试 WCDB 1 与 WCDB 2 compat）。
     */
    public static Db open(ClassLoader cl, File dbFile, byte[] pass, int pageSize, int kdfIter, int cipherVersion) throws Exception {
        Throwable last = null;
        try {
            return openWcdb1(cl, dbFile, pass, pageSize, kdfIter, cipherVersion);
        } catch (Throwable e) {
            last = e;
        }
        try {
            return openWcdb2Compat(cl, dbFile, pass, pageSize, kdfIter, cipherVersion);
        } catch (Throwable e) {
            last = e;
        }
        throw last instanceof Exception ? (Exception) last : new Exception(last);
    }

    private static Db openWcdb1(ClassLoader cl, File dbFile, byte[] pass, int pageSize, int kdfIter, int cipherVersion) throws Exception {
        Class<?> dbCls = Class.forName("com.tencent.wcdb.database.SQLiteDatabase", false, cl);
        Object spec = buildCipherSpec(cl, "com.tencent.wcdb.database.SQLiteCipherSpec", pageSize, kdfIter, cipherVersion);

        Throwable last = null;
        for (Method m : dbCls.getMethods()) {
            if (!"openDatabase".equals(m.getName())) continue;
            Class<?>[] p = m.getParameterTypes();
            if (p.length < 2 || p[0] != String.class || p[1] != byte[].class) continue;

            Object[] args = new Object[p.length];
            args[0] = dbFile.getAbsolutePath();
            args[1] = pass;
            int intSeen = 0;
            for (int i = 2; i < p.length; i++) {
                Class<?> t = p[i];
                if (t == int.class) {
                    // 第一个 int 是 flags (OPEN_READONLY=1)，第二个 int 是 poolSize (1)
                    args[i] = intSeen == 0 ? 1 : 1;
                    intSeen++;
                } else if (t == boolean.class) {
                    args[i] = false;
                } else if (spec != null && t.isInstance(spec)) {
                    args[i] = spec;
                } else {
                    args[i] = null;
                }
            }
            Object rawDb = null;
            try {
                rawDb = m.invoke(null, args);
                if (rawDb == null) continue;
                Db d = wrapHandle(cl, rawDb, true, "wcdb1-ro");
                if (d != null) return d;
                safeCloseRaw(rawDb);
            } catch (Throwable e) {
                safeCloseRaw(rawDb);
                last = e;
            }
        }
        throw last != null ? new Exception(last) : new Exception("WCDB1 没有可用的 openDatabase 重载");
    }

    private static Db openWcdb2Compat(ClassLoader cl, File dbFile, byte[] pass, int pageSize, int kdfIter, int cipherVersion) throws Exception {
        Class<?> dbCls = Class.forName("com.tencent.wcdb.compat.SQLiteDatabase", false, cl);
        Object spec = buildCipherSpec(cl, "com.tencent.wcdb.compat.SQLiteCipherSpec", pageSize, kdfIter, cipherVersion);

        Throwable last = null;
        for (Method m : dbCls.getMethods()) {
            if (!"openDatabase".equals(m.getName())) continue;
            Class<?>[] p = m.getParameterTypes();
            if (p.length < 2 || p[0] != String.class || p[1] != byte[].class) continue;

            Object[] args = new Object[p.length];
            args[0] = dbFile.getAbsolutePath();
            args[1] = pass;
            for (int i = 2; i < p.length; i++) {
                Class<?> t = p[i];
                if (spec != null && t.isInstance(spec)) args[i] = spec;
                else args[i] = null;
            }
            Object rawDb = null;
            try {
                rawDb = m.invoke(null, args);
                if (rawDb == null) continue;
                Db d = wrapHandle(cl, rawDb, true, "wcdb2-compat");
                if (d != null) return d;
                safeCloseRaw(rawDb);
            } catch (Throwable e) {
                safeCloseRaw(rawDb);
                last = e;
            }
        }
        throw last != null ? new Exception(last) : new Exception("WCDB2 compat 没有可用的 openDatabase 重载");
    }

    private static Object buildCipherSpec(ClassLoader cl, String clsName, int pageSize, int kdfIter, int cipherVersion) {
        if (pageSize <= 0 && kdfIter <= 0 && cipherVersion <= 0) return null;
        try {
            Class<?> specCls = Class.forName(clsName, false, cl);
            Object spec = specCls.getDeclaredConstructor().newInstance();
            if (cipherVersion > 0) {
                callIntIfExists(spec, new String[]{"setSQLCipherVersion"}, cipherVersion);
            }
            if (pageSize > 0) {
                callIntIfExists(spec, new String[]{"setPageSize"}, pageSize);
            }
            if (kdfIter > 0) {
                // 微信 8.0.81 真实方法名为 setKDFIteration（KDF 全大写）
                callIntIfExists(spec, new String[]{"setKDFIteration", "setKdfIteration", "setKdfIter"}, kdfIter);
            }
            if (cipherVersion == 1) {
                callBoolIfExists(spec, "withHMACEnabled", false);
            }
            return spec;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Method findRawQuery(Class<?> c) {
        // 优先匹配 WCDB 标准签名 rawQuery(String, Object[])，其次兼容 rawQuery(String, String[])
        Method fallbackStrArr = null;
        for (Method m : c.getMethods()) {
            if (!"rawQuery".equals(m.getName())) continue;
            Class<?>[] p = m.getParameterTypes();
            if (p.length == 2 && p[0] == String.class) {
                if (p[1] == Object[].class) {
                    m.setAccessible(true);
                    return m;
                }
                if (p[1] == String[].class) {
                    m.setAccessible(true);
                    fallbackStrArr = m;
                }
            }
        }
        if (fallbackStrArr != null) return fallbackStrArr;
        // 兼容微信 Lel5/k0 接口的 C(String, String[]) / u(String, String[])
        for (String alt : new String[]{"u", "C"}) {
            try {
                Method m = c.getMethod(alt, String.class, String[].class);
                if (android.database.Cursor.class.isAssignableFrom(m.getReturnType())) {
                    m.setAccessible(true);
                    return m;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static void callIntIfExists(Object o, String[] names, int v) {
        for (String n : names) {
            try {
                Method m = o.getClass().getMethod(n, int.class);
                m.invoke(o, v);
                return;
            } catch (Throwable ignored) {
            }
        }
    }

    private static void callBoolIfExists(Object o, String name, boolean v) {
        try {
            Method m = o.getClass().getMethod(name, boolean.class);
            m.invoke(o, v);
        } catch (Throwable ignored) {
        }
    }

    private static String readPath(Object o) {
        if (o == null) return null;
        try {
            Method m = o.getClass().getMethod("getPath");
            Object v = m.invoke(o);
            return v instanceof String ? (String) v : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void safeCloseRaw(Object rawDb) {
        if (rawDb == null) return;
        try {
            rawDb.getClass().getMethod("close").invoke(rawDb);
        } catch (Throwable ignored) {
        }
    }

    public Cur raw(String sql, String... args) throws Exception {
        Object bindArg;
        if (args == null || args.length == 0) {
            bindArg = null;
        } else if (rawQueryTakesObjectArray) {
            Object[] oa = new Object[args.length];
            System.arraycopy(args, 0, oa, 0, args.length);
            bindArg = oa;
        } else {
            bindArg = args;
        }
        Object cursor = rawQuery.invoke(handle, sql, bindArg);
        return cursor == null ? null : new Cur(cursor);
    }

    public String str(String sql) {
        try {
            Cur c = raw(sql);
            if (c == null) return null;
            try {
                if (c.next()) return c.str(0);
            } finally {
                c.close();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    public long count(String table) {
        String s = str("SELECT count(*) FROM " + table);
        try {
            return s == null ? -1 : Long.parseLong(s.trim());
        } catch (Throwable e) {
            return -1;
        }
    }

    public void close() {
        try {
            if (owned && handle != null) {
                handle.getClass().getMethod("close").invoke(handle);
            }
        } catch (Throwable ignored) {
        }
        handle = null;
    }
}
