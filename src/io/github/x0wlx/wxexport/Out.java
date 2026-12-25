package io.github.x0wlx.wxexport;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * 输出落点：内部存储/Documents/微信导出/（Android 10+ 合规 MediaStore 路径）。
 *
 * 优先复用已有 MediaStore 条目原地覆盖写入，避免反复写 log.txt 时产生 log (1).txt。
 * 若 Documents 不可写，依次回退到 Download/微信导出/、微信外部目录、微信内部目录。
 */
public class Out {

    public static final String DIR_NAME = "微信导出";

    private static volatile int mode = 0;      // 0 未定 1 MS Documents 2 MS Download 3 文档直写 4 微信外部 5 微信内部
    private static volatile String display = "内部存储/Documents/" + DIR_NAME + "/";

    public static String displayPath() {
        return display;
    }

    public static boolean writeText(Context ctx, String name, String text) {
        byte[] data;
        try {
            data = text.getBytes("UTF-8");
        } catch (Throwable e) {
            return false;
        }
        return write(ctx, name, "text/plain", data, null);
    }

    public static boolean writeBytes(Context ctx, String name, String mime, byte[] data) {
        return write(ctx, name, mime, data, null);
    }

    public static boolean copyFile(Context ctx, File src, String name, String mime) {
        if (ctx == null || src == null || !src.exists()) return false;
        return write(ctx, name, mime, null, src);
    }

    private static boolean write(Context ctx, String name, String mime, byte[] data, File src) {
        if (ctx == null || name == null) return false;
        try {
            if (Build.VERSION.SDK_INT >= 29 && mode <= 2) {
                String relDoc = Environment.DIRECTORY_DOCUMENTS + "/" + DIR_NAME + "/";
                String relDl = Environment.DIRECTORY_DOWNLOADS + "/" + DIR_NAME + "/";
                if (mode == 1) {
                    if (msWrite(ctx, relDoc, name, mime, data, src)) return true;
                    mode = 0;
                } else if (mode == 2) {
                    if (msWrite(ctx, relDl, name, mime, data, src)) return true;
                    mode = 0;
                } else {
                    if (msWrite(ctx, relDoc, name, mime, data, src)) {
                        mode = 1;
                        display = "内部存储/Documents/" + DIR_NAME + "/";
                        return true;
                    }
                    if (msWrite(ctx, relDl, name, mime, data, src)) {
                        mode = 2;
                        display = "内部存储/Download/" + DIR_NAME + "/";
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        // 直写：Android 9 及以下 / 设备放开了目录
        try {
            File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), DIR_NAME);
            if ((dir.exists() || dir.mkdirs()) && fileWrite(new File(dir, name), data, src, false)) {
                mode = 3;
                display = "内部存储/Documents/" + DIR_NAME + "/";
                return true;
            }
        } catch (Throwable ignored) {
        }

        // 微信自己的外部目录
        try {
            File base = ctx.getExternalFilesDir(null);
            if (base != null) {
                File dir = new File(base, DIR_NAME);
                if ((dir.exists() || dir.mkdirs()) && fileWrite(new File(dir, name), data, src, true)) {
                    mode = 4;
                    display = "Android/data/com.tencent.mm/files/" + DIR_NAME + "/";
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }

        // 最后落微信内部目录，至少不白干
        try {
            File dir = new File(ctx.getFilesDir(), DIR_NAME);
            if ((dir.exists() || dir.mkdirs()) && fileWrite(new File(dir, name), data, src, true)) {
                mode = 5;
                display = "微信内部目录 " + dir.getAbsolutePath() + "/";
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static boolean msWrite(Context ctx, String rel, String name, String mime, byte[] data, File src) {
        InputStream in = null;
        OutputStream os = null;
        try {
            ContentResolver cr = ctx.getContentResolver();
            Uri collection = MediaStore.Files.getContentUri("external");

            // 优先查已有条目原地覆写（"wt"），防止产生 log (1).txt
            Uri existing = findExistingUri(cr, collection, rel, name);
            if (existing != null) {
                try {
                    os = cr.openOutputStream(existing, "wt");
                    if (os != null) {
                        writePayload(os, data, src);
                        os.close();
                        os = null;
                        return true;
                    }
                } catch (Throwable ignored) {
                    try {
                        if (os != null) os.close();
                    } catch (Throwable ignored2) {
                    }
                    os = null;
                    try {
                        cr.delete(existing, null, null);
                    } catch (Throwable ignored2) {
                    }
                }
            }

            ContentValues cv = new ContentValues();
            cv.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            cv.put(MediaStore.MediaColumns.MIME_TYPE, mime);
            cv.put(MediaStore.MediaColumns.RELATIVE_PATH, rel);
            cv.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri uri = cr.insert(collection, cv);
            if (uri == null) return false;
            os = cr.openOutputStream(uri);
            if (os == null) {
                try {
                    cr.delete(uri, null, null);
                } catch (Throwable ignored) {
                }
                return false;
            }
            writePayload(os, data, src);
            os.close();
            os = null;
            try {
                ContentValues done = new ContentValues();
                done.put(MediaStore.MediaColumns.IS_PENDING, 0);
                cr.update(uri, done, null, null);
            } catch (Throwable ignored) {
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        } finally {
            try {
                if (in != null) in.close();
            } catch (Throwable ignored) {
            }
            try {
                if (os != null) os.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private static Uri findExistingUri(ContentResolver cr, Uri collection, String rel, String name) {
        Cursor c = null;
        try {
            c = cr.query(collection,
                    new String[]{MediaStore.MediaColumns._ID},
                    MediaStore.MediaColumns.DISPLAY_NAME + "=? AND " + MediaStore.MediaColumns.RELATIVE_PATH + "=?",
                    new String[]{name, rel},
                    null);
            if (c != null && c.moveToFirst()) {
                long id = c.getLong(0);
                return ContentUris.withAppendedId(collection, id);
            }
        } catch (Throwable ignored) {
        } finally {
            try {
                if (c != null) c.close();
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static void writePayload(OutputStream os, byte[] data, File src) throws Exception {
        if (data != null) {
            os.write(data);
            return;
        }
        if (src != null) {
            InputStream in = new FileInputStream(src);
            try {
                byte[] buf = new byte[256 * 1024];
                int r;
                while ((r = in.read(buf)) > 0) os.write(buf, 0, r);
            } finally {
                in.close();
            }
        }
    }

    private static boolean fileWrite(File dst, byte[] data, File src, boolean atomic) {
        FileOutputStream o = null;
        InputStream in = null;
        try {
            if (atomic && dst.exists()) dst.delete();
            o = new FileOutputStream(dst);
            if (data != null) {
                o.write(data);
            } else if (src != null) {
                in = new FileInputStream(src);
                byte[] buf = new byte[256 * 1024];
                int r;
                while ((r = in.read(buf)) > 0) o.write(buf, 0, r);
            }
            o.close();
            o = null;
            return dst.exists() && dst.length() > 0;
        } catch (Throwable ignored) {
            return false;
        } finally {
            try {
                if (in != null) in.close();
            } catch (Throwable ignored) {
            }
            try {
                if (o != null) o.close();
            } catch (Throwable ignored) {
            }
        }
    }
}
