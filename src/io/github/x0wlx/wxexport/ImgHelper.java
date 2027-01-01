package io.github.x0wlx.wxexport;

import android.content.Context;
import android.os.Environment;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 微信 8.0.81 图片定位、wxgf/wxam 解码与零压缩直存（ZipEntry.STORED）工具：
 *   1. 同时扫描外部存储 Android/data/com.tencent.mm/MicroMsg/<hash>/image2（wcf://image2/ 主目录）
 *      与内部存储 /data/user/0/com.tencent.mm/MicroMsg/<hash>/image2；
 *   2. 按 ImgInfo2 的 5 级清晰度降级查找：
 *      HD原图(reserved1) -> bigImgPath -> midImgPath -> hevcPath -> thumbImgPath(th_xxxhd / th_xxx)；
 *   3. 自动识别腾讯私有 wxgf/wxam 文件头，反射调用微信内置 MMWXGFJNI.wxam2PicBuf / nativeWxam2PicBuf
 *      转为浏览器可读的标准 JPG/PNG/GIF/WEBP；
 *   4. 使用 ZipEntry.STORED 零压缩写入 ZIP，大幅提速并避免 CPU 过载。
 */
public class ImgHelper {

    public static class ImgRow {
        int id;
        int reserved1;
        String bigImgPath;
        String midImgPath;
        String hevcPath;
        String thumbImgPath;
    }

    public static class ResolvedImg {
        public final byte[] data;
        public final String ext;       // .jpg / .png / .gif / .webp
        public final boolean thumbOnly;
        public final boolean decodedWxgf;

        ResolvedImg(byte[] data, String ext, boolean thumbOnly, boolean decodedWxgf) {
            this.data = data;
            this.ext = ext;
            this.thumbOnly = thumbOnly;
            this.decodedWxgf = decodedWxgf;
        }
    }

    private final List<File> imageRoots = new ArrayList<File>();
    private final File internalUserDir;
    private final Map<Integer, ImgRow> byId = new HashMap<Integer, ImgRow>();
    private final Map<String, ImgRow> bySvr = new HashMap<String, ImgRow>();
    private final Map<String, ImgRow> byLocal = new HashMap<String, ImgRow>();

    private Method mWxam2PicBuf3;
    private Method mNativeWxam2PicBuf1;
    private boolean decoderInited = false;
    private final ClassLoader cl;

    public int totalIndexRows = 0;
    public int wxgfDecodedCount = 0;
    public int thumbFallbackCount = 0;
    public int missingCount = 0;

    public ImgHelper(Context ctx, ClassLoader cl, File internalUserDir) {
        this.cl = cl;
        this.internalUserDir = internalUserDir;
        discoverImageRoots(ctx, internalUserDir);
    }

    private void discoverImageRoots(Context ctx, File userDir) {
        Set<String> seen = new LinkedHashSet<String>();
        String hash = userDir == null ? null : userDir.getName();

        // 1. 微信 8.0.81 外部存储主目录（通过 ctx.getExternalFilesDir 兼容多开/分身用户目录）
        try {
            File extFiles = ctx.getExternalFilesDir(null);
            if (extFiles != null && extFiles.getParentFile() != null && hash != null) {
                File extPkgDir = extFiles.getParentFile(); // .../Android/data/com.tencent.mm
                addRootIfExists(seen, new File(extPkgDir, "MicroMsg/" + hash + "/image2"));
                addRootIfExists(seen, new File(extPkgDir, "MicroMsg/" + hash + "/oldimage2"));
            }
        } catch (Throwable ignored) {
        }

        // 2. 标准 /storage/emulated/0/Android/data/com.tencent.mm/MicroMsg/<hash>/image2
        try {
            File sd = Environment.getExternalStorageDirectory();
            if (sd != null && hash != null) {
                addRootIfExists(seen, new File(sd, "Android/data/com.tencent.mm/MicroMsg/" + hash + "/image2"));
                addRootIfExists(seen, new File(sd, "Android/data/com.tencent.mm/MicroMsg/" + hash + "/oldimage2"));
                addRootIfExists(seen, new File(sd, "tencent/MicroMsg/" + hash + "/image2"));
            }
        } catch (Throwable ignored) {
        }

        // 3. 内部存储 /data/user/0/com.tencent.mm/MicroMsg/<hash>/image2
        if (userDir != null) {
            addRootIfExists(seen, new File(userDir, "image2"));
            addRootIfExists(seen, new File(userDir, "oldimage2"));
        }
    }

    private void addRootIfExists(Set<String> seen, File dir) {
        if (dir == null) return;
        try {
            if (dir.isDirectory()) {
                String path = dir.getAbsolutePath();
                if (seen.add(path)) imageRoots.add(dir);
            }
        } catch (Throwable ignored) {
        }
    }

    public int getRootCount() {
        return imageRoots.size();
    }

    public String describeRoots() {
        if (imageRoots.isEmpty()) return "无可用 image2 目录";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < imageRoots.size(); i++) {
            if (i > 0) sb.append(", ");
            sb.append(imageRoots.get(i).getAbsolutePath());
        }
        return sb.toString();
    }

    public void loadIndex(Db db) {
        try {
            Cur c = db.raw("SELECT id, msgSvrId, msglocalid, reserved1, bigImgPath, midImgPath, hevcPath, thumbImgPath FROM ImgInfo2");
            if (c == null) return;
            try {
                while (c.next()) {
                    ImgRow r = new ImgRow();
                    r.id = c.intv("id");
                    r.reserved1 = c.intv("reserved1");
                    r.bigImgPath = trimOrNull(c.str("bigImgPath"));
                    r.midImgPath = trimOrNull(c.str("midImgPath"));
                    r.hevcPath = trimOrNull(c.str("hevcPath"));
                    r.thumbImgPath = trimOrNull(c.str("thumbImgPath"));

                    if (r.id > 0) byId.put(r.id, r);
                    String svr = trimOrNull(c.str("msgSvrId"));
                    if (svr != null && !"0".equals(svr)) bySvr.put(svr, r);
                    String loc = trimOrNull(c.str("msglocalid"));
                    if (loc != null && !"0".equals(loc)) byLocal.put(loc, r);
                    totalIndexRows++;
                }
            } finally {
                c.close();
            }
        } catch (Throwable ignored) {
            // 兼容老表结构回退
            try {
                Cur c = db.raw("SELECT msgSvrId, msglocalid, bigImgPath, thumbImgPath FROM ImgInfo2");
                if (c != null) {
                    try {
                        while (c.next()) {
                            ImgRow r = new ImgRow();
                            r.bigImgPath = trimOrNull(c.str("bigImgPath"));
                            r.thumbImgPath = trimOrNull(c.str("thumbImgPath"));
                            String svr = trimOrNull(c.str("msgSvrId"));
                            if (svr != null && !"0".equals(svr)) bySvr.put(svr, r);
                            String loc = trimOrNull(c.str("msglocalid"));
                            if (loc != null && !"0".equals(loc)) byLocal.put(loc, r);
                            totalIndexRows++;
                        }
                    } finally {
                        c.close();
                    }
                }
            } catch (Throwable ignored2) {
            }
        }
    }

    /**
     * 按 5 级清晰度查找并解码图片（原图 -> 大图 -> 中图 -> HEVC/WXGF -> 缩略图）。
     */
    public ResolvedImg resolveAndDecode(String msgId, String msgSvrId, String msgImgPath) {
        ImgRow row = null;
        if (msgId != null && msgId.length() > 0) row = byLocal.get(msgId.trim());
        if (row == null && msgSvrId != null && msgSvrId.length() > 0) row = bySvr.get(msgSvrId.trim());

        ImgRow hdRow = (row != null && row.reserved1 > 0) ? byId.get(row.reserved1) : null;

        // 1. 先找高清/原图/中图/HEVC（非缩略图）
        String[] fullCandidates = new String[]{
                hdRow == null ? null : hdRow.bigImgPath,
                hdRow == null ? null : hdRow.hevcPath,
                row == null ? null : row.bigImgPath,
                row == null ? null : row.midImgPath,
                row == null ? null : row.hevcPath
        };
        for (String tok : fullCandidates) {
            File f = findImageFile(tok, false);
            if (f != null) {
                ResolvedImg img = loadAndConvert(f, false);
                if (img != null) return img;
            }
        }

        // 2. 原图/大图不存在时（常见于微信提示「图片已过期或已被清理」），尽力抢救本地缩略图（先 th_xxx_hd 再 th_xxx）
        String[] thumbCandidates = new String[]{
                row == null ? null : row.thumbImgPath,
                msgImgPath
        };
        for (String tok : thumbCandidates) {
            File f = findImageFile(tok, true);
            if (f != null) {
                ResolvedImg img = loadAndConvert(f, true);
                if (img != null) {
                    thumbFallbackCount++;
                    return img;
                }
            }
        }

        missingCount++;
        return null;
    }

    private File findImageFile(String rawToken, boolean allowHdThumbVariant) {
        if (rawToken == null || rawToken.length() == 0) return null;
        String tok = rawToken.trim();
        if (tok.startsWith("SERVERID://")) return null;
        if (tok.startsWith("THUMBNAIL_DIRPATH://")) {
            tok = tok.substring("THUMBNAIL_DIRPATH://".length());
        }
        if (tok.length() == 0) return null;

        // 绝对路径直接试
        if (tok.startsWith("/")) {
            File abs = new File(tok);
            if (isValidFile(abs)) return abs;
        }

        String baseName = new File(tok).getName();
        String hashPart = baseName.startsWith("th_") ? baseName.substring(3) : baseName;
        String subDir = hashPart.length() >= 4
                ? (hashPart.substring(0, 2) + "/" + hashPart.substring(2, 4))
                : null;

        for (File root : imageRoots) {
            if (subDir != null) {
                if (allowHdThumbVariant && baseName.startsWith("th_")) {
                    File hd1 = new File(root, subDir + "/" + baseName + "hd");
                    if (isValidFile(hd1)) return hd1;
                    File hd2 = new File(root, subDir + "/" + baseName + "_hd");
                    if (isValidFile(hd2)) return hd2;
                }
                File f = new File(root, subDir + "/" + baseName);
                if (isValidFile(f)) return f;
                if (!baseName.contains(".")) {
                    File fJpg = new File(root, subDir + "/" + baseName + ".jpg");
                    if (isValidFile(fJpg)) return fJpg;
                }
            }
            File direct = new File(root, tok);
            if (isValidFile(direct)) return direct;
        }

        if (internalUserDir != null) {
            File f = new File(internalUserDir, tok);
            if (isValidFile(f)) return f;
        }
        return null;
    }

    private static boolean isValidFile(File f) {
        return f != null && f.isFile() && f.length() > 32 && f.length() <= 35L * 1024 * 1024;
    }

    private ResolvedImg loadAndConvert(File f, boolean thumbOnly) {
        try {
            byte[] raw = readBytes(f);
            if (raw == null || raw.length < 16) return null;

            // 检测微信私有 wxgf / wxam 容器头 ("wxgf")
            if (isWxgfHeader(raw)) {
                byte[] decoded = decodeWxgf(raw);
                if (decoded != null && decoded.length > 16) {
                    String ext = detectStdExt(decoded);
                    if (ext != null) {
                        wxgfDecodedCount++;
                        return new ResolvedImg(decoded, ext, thumbOnly, true);
                    }
                }
                return null; // 解码失败则不输出破图
            }

            String ext = detectStdExt(raw);
            if (ext == null) return null; // 跳过非图片损坏缓存
            return new ResolvedImg(raw, ext, thumbOnly, false);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean isWxgfHeader(byte[] b) {
        return b.length >= 4 && b[0] == 'w' && b[1] == 'x' && b[2] == 'g' && b[3] == 'f';
    }

    private static String detectStdExt(byte[] b) {
        if (b == null || b.length < 12) return null;
        if ((b[0] & 0xff) == 0xff && (b[1] & 0xff) == 0xd8 && (b[2] & 0xff) == 0xff) return ".jpg";
        if ((b[0] & 0xff) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') return ".png";
        if (b[0] == 'G' && b[1] == 'I' && b[2] == 'F' && b[3] == '8') return ".gif";
        if (b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F'
                && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P') return ".webp";
        return null;
    }

    private void initDecoder() {
        if (decoderInited) return;
        decoderInited = true;
        if (cl == null) return;
        try {
            Class<?> cls = Class.forName("com.tencent.mm.plugin.gif.MMWXGFJNI", true, cl);
            try {
                mWxam2PicBuf3 = cls.getDeclaredMethod("wxam2PicBuf", byte[].class, int.class, int.class);
                mWxam2PicBuf3.setAccessible(true);
            } catch (Throwable ignored) {
            }
            try {
                mNativeWxam2PicBuf1 = cls.getDeclaredMethod("nativeWxam2PicBuf", byte[].class);
                mNativeWxam2PicBuf1.setAccessible(true);
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
        }
    }

    private byte[] decodeWxgf(byte[] src) {
        initDecoder();
        if (mWxam2PicBuf3 != null) {
            try {
                Object out = mWxam2PicBuf3.invoke(null, src, 0, 0);
                if (out instanceof byte[] && ((byte[]) out).length > 16) return (byte[]) out;
            } catch (Throwable ignored) {
            }
        }
        if (mNativeWxam2PicBuf1 != null) {
            try {
                Object out = mNativeWxam2PicBuf1.invoke(null, (Object) src);
                if (out instanceof byte[] && ((byte[]) out).length > 16) return (byte[]) out;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    /** 零压缩直存写入 ZIP（ZipEntry.STORED），避免对 JPEG/PNG 重复 Deflate 拖慢速度 */
    public static void putStoredEntry(ZipOutputStream zos, String entryName, byte[] data) throws Exception {
        CRC32 crc = new CRC32();
        crc.update(data);
        ZipEntry entry = new ZipEntry(entryName);
        entry.setMethod(ZipEntry.STORED);
        entry.setSize(data.length);
        entry.setCompressedSize(data.length);
        entry.setCrc(crc.getValue());
        zos.putNextEntry(entry);
        zos.write(data);
        zos.closeEntry();
    }

    private static byte[] readBytes(File f) throws Exception {
        InputStream in = new FileInputStream(f);
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream((int) Math.min(f.length(), 4 * 1024 * 1024));
            byte[] buf = new byte[64 * 1024];
            int r;
            while ((r = in.read(buf)) > 0) bos.write(buf, 0, r);
            return bos.toByteArray();
        } finally {
            in.close();
        }
    }

    private static String trimOrNull(String s) {
        if (s == null) return null;
        String t = s.trim();
        return t.length() == 0 ? null : t;
    }
}
