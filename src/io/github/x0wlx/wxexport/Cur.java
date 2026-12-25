package io.github.x0wlx.wxexport;

import android.database.Cursor;

import java.lang.reflect.Method;

/**
 * 游标统一包装：
 *   - 若底层实现 android.database.Cursor（如 WCDB 2 compat ValueCursor / Lym5 包装类），直接走原生接口调用；
 *   - 若底层是 com.tencent.wcdb.Cursor（不继承 android.database.Cursor），按当前实例所属接口/类绑定反射方法并 setAccessible(true)，
 *     避免全局 static 缓存混用和包级私有类导致的 IllegalAccessException。
 */
public class Cur implements AutoCloseable {

    private final Cursor androidCur;
    private final Object rawCur;
    private Method mCount, mMove, mCol, mGetStr, mGetLong, mGetInt, mClose, mIsNull;

    public Cur(Object cursor) {
        if (cursor instanceof Cursor) {
            this.androidCur = (Cursor) cursor;
            this.rawCur = cursor;
        } else {
            this.androidCur = null;
            this.rawCur = cursor;
            initReflect();
        }
    }

    private void initReflect() {
        if (rawCur == null) return;
        try {
            Class<?> target = findPublicCursorInterface(rawCur.getClass());
            if (target == null) target = rawCur.getClass();
            for (Method m : target.getMethods()) {
                bindMethod(m);
            }
            if (mMove == null) {
                for (Method m : rawCur.getClass().getMethods()) {
                    bindMethod(m);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static Class<?> findPublicCursorInterface(Class<?> cls) {
        Class<?> c = cls;
        while (c != null && c != Object.class) {
            for (Class<?> itf : c.getInterfaces()) {
                if ("com.tencent.wcdb.Cursor".equals(itf.getName())) return itf;
            }
            c = c.getSuperclass();
        }
        return null;
    }

    private void bindMethod(Method m) {
        String n = m.getName();
        Class<?>[] p = m.getParameterTypes();
        try {
            if ("getCount".equals(n) && p.length == 0 && mCount == null) {
                m.setAccessible(true);
                mCount = m;
            } else if ("moveToNext".equals(n) && p.length == 0 && mMove == null) {
                m.setAccessible(true);
                mMove = m;
            } else if ("getColumnIndex".equals(n) && p.length == 1 && p[0] == String.class && mCol == null) {
                m.setAccessible(true);
                mCol = m;
            } else if ("getString".equals(n) && p.length == 1 && p[0] == int.class && mGetStr == null) {
                m.setAccessible(true);
                mGetStr = m;
            } else if ("getLong".equals(n) && p.length == 1 && p[0] == int.class && mGetLong == null) {
                m.setAccessible(true);
                mGetLong = m;
            } else if ("getInt".equals(n) && p.length == 1 && p[0] == int.class && mGetInt == null) {
                m.setAccessible(true);
                mGetInt = m;
            } else if ("isNull".equals(n) && p.length == 1 && p[0] == int.class && mIsNull == null) {
                m.setAccessible(true);
                mIsNull = m;
            } else if ("close".equals(n) && p.length == 0 && mClose == null) {
                m.setAccessible(true);
                mClose = m;
            }
        } catch (Throwable ignored) {
        }
    }

    public boolean next() {
        try {
            if (androidCur != null) return androidCur.moveToNext();
            return mMove != null && Boolean.TRUE.equals(mMove.invoke(rawCur));
        } catch (Throwable e) {
            return false;
        }
    }

    public int count() {
        try {
            if (androidCur != null) return androidCur.getCount();
            return mCount == null ? 0 : (Integer) mCount.invoke(rawCur);
        } catch (Throwable e) {
            return 0;
        }
    }

    public int index(String name) {
        if (name == null) return -1;
        try {
            if (androidCur != null) return androidCur.getColumnIndex(name);
            return mCol == null ? -1 : (Integer) mCol.invoke(rawCur, name);
        } catch (Throwable e) {
            return -1;
        }
    }

    public boolean isNull(int i) {
        if (i < 0) return true;
        try {
            if (androidCur != null) return androidCur.isNull(i);
            return mIsNull != null && Boolean.TRUE.equals(mIsNull.invoke(rawCur, i));
        } catch (Throwable e) {
            return false;
        }
    }

    public String str(int i) {
        if (i < 0) return null;
        try {
            if (androidCur != null) return androidCur.isNull(i) ? null : androidCur.getString(i);
            if (isNull(i)) return null;
            return mGetStr == null ? null : (String) mGetStr.invoke(rawCur, i);
        } catch (Throwable e) {
            return null;
        }
    }

    public String str(String name) {
        return str(index(name));
    }

    public long lng(int i) {
        if (i < 0) return 0L;
        try {
            if (androidCur != null) return androidCur.isNull(i) ? 0L : androidCur.getLong(i);
            return mGetLong == null ? 0L : (Long) mGetLong.invoke(rawCur, i);
        } catch (Throwable e) {
            return 0L;
        }
    }

    public long lng(String name) {
        return lng(index(name));
    }

    public int intv(int i) {
        if (i < 0) return 0;
        try {
            if (androidCur != null) return androidCur.isNull(i) ? 0 : androidCur.getInt(i);
            return mGetInt == null ? 0 : (Integer) mGetInt.invoke(rawCur, i);
        } catch (Throwable e) {
            return 0;
        }
    }

    public int intv(String name) {
        return intv(index(name));
    }

    /** 列是否存在（不同版本库列差异兼容） */
    public boolean has(String name) {
        return index(name) >= 0;
    }

    @Override
    public void close() {
        try {
            if (androidCur != null) {
                androidCur.close();
            } else if (mClose != null && rawCur != null) {
                mClose.invoke(rawCur);
            }
        } catch (Throwable ignored) {
        }
    }
}
