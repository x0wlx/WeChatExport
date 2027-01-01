package io.github.x0wlx.wxexport;

import android.content.Context;

import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

import java.io.BufferedOutputStream;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStreamWriter;
import java.io.StringReader;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

/**
 * 微信 8.0.81 纯文字 + 语音转文字全量导出器（Phase 1 重构版）：
 *   1. P0 修复：语音转文字严格仅收集本次导出范围（选定人 + 时间段）内命中的记录，绝不泄漏其他人的转写；
 *   2. 方案 A 自适应目录结构：
 *      - 单人导出：ZIP 根目录直接放 张三.html / 张三.txt / 张三.json（及有转写时的 语音转文字.txt），零冗余 index；
 *      - 多人导出：ZIP 根目录放交互式 总目录.html（带搜索与统计）+ 语音转文字汇总.txt，每人独立一个中文文件夹；
 *   3. HTML 富卡片渲染：支持红包、转账、引用回复、文件、链接/公众号/小程序、名片、位置、语音声波条、通话、系统提示与日期分隔线。
 */
public class Exporter {

    private static final int PAGE_SIZE = 2000;
    private static final String EMPTY_BODY = "[不支持的消息类型]";
    private static final Pattern XML_ENTITY = Pattern.compile(
            "&(lt|gt|quot|apos|amp|#[xX][0-9a-fA-F]+|#[0-9]+);");
    private static final Pattern MESSAGE_XML = Pattern.compile(
            "^[\\s\\uFEFF]*<(?:\\?xml|msg|appmsg|sysmsg)\\b");
    private static final Pattern INVISIBLE_BODY = Pattern.compile("[\\p{Z}\\p{Cc}\\p{Cf}\\uFE0E\\uFE0F]*");
    private static final String UNKNOWN_QUOTE = "[引用消息]";
    private static final Pattern QUOTE_START = Pattern.compile("<refermsg(?=[\\s/>])");
    private static final Pattern INNER_XML_DECL = Pattern.compile("(<content\\b[^>]*>\\s*)<\\?xml\\s[^?]*\\?>");
    private static final Pattern QUOTE_MARKUP = Pattern.compile(
            "<(?:[!?]|/?[\\p{L}_:][\\p{L}\\p{N}_.:-]*(?:\\s[^<>]*)?/?>)"
                    + "|&(?:amp;)*(?:lt|#0*60|#[xX]0*3[cC]);[!?/\\p{L}_:]");
    private static final Pattern VOICE_METADATA = Pattern.compile("(?i)\\bwxid[^\\s:<>]*\\s*:\\s*[^\\s:<>]*\\s*:");
    private static final Pattern QUOTE_VOICE = Pattern.compile(
            "[^:\\s<>]+\\s*:\\s*([0-9]+)\\s*:\\s*[^:\\s<>]+");
    private DocumentBuilder quoteParser;

    private final Context ctx;
    private final ClassLoader cl;
    private final Db db;
    private final File userDir;
    private final StringBuilder log;
    private final Runnable flushLogCb;

    private File workDir;
    private ZipOutputStream zos;
    private final Set<String> usedSafeNames = new HashSet<String>();
    private final Map<String, String> displayName = new HashMap<String, String>();
    private final Map<String, String> voiceTextIndex = new HashMap<String, String>();
    private final Map<String, Integer> voiceLenMs = new HashMap<String, Integer>();

    /** 严格仅记录本次导出范围内命中的语音转文字，杜绝越界泄漏 */
    private final List<String> exportedVoices = new ArrayList<String>();

    private int msgTotal = 0, voiceTotal = 0, voiceTextHit = 0, chatTotal = 0, imgExported = 0;
    private boolean emptyResult = false;
    private String publishedLocation = "";

    private final long startMs;
    private final long endMs;
    private final boolean wantImages;
    private ImgHelper imgHelper;
    private final Set<String> selectedTalkers;
    private final Asr asr;
    private final Map<String, File> resolveCache = new HashMap<String, File>();

    public Exporter(Context ctx, ClassLoader cl, Db db, File userDir, StringBuilder log,
                    long startMs, long endMs, boolean wantImages, Asr asr,
                    List<String> filterTalkers, Runnable flushLogCb) {
        this.ctx = ctx;
        this.cl = cl;
        this.db = db;
        this.userDir = userDir;
        this.log = log;
        this.startMs = startMs > 0 ? startMs : 0L;
        this.endMs = endMs > 0 ? endMs : 0L;
        this.wantImages = wantImages;
        this.asr = asr;
        this.flushLogCb = flushLogCb;
        if (filterTalkers != null && !filterTalkers.isEmpty()) {
            this.selectedTalkers = new HashSet<String>(filterTalkers);
        } else {
            this.selectedTalkers = null;
        }
    }

    public int getImgExported() {
        return imgExported;
    }

    public boolean isEmptyResult() {
        return emptyResult;
    }

    public String getPublishedLocation() {
        return publishedLocation;
    }

    public int getChatTotal() {
        return chatTotal;
    }

    public int getMsgTotal() {
        return msgTotal;
    }

    public static String formatRangeLabel(long startMs, long endMs) {
        if (startMs <= 0 && endMs <= 0) return "全部时间";
        SimpleDateFormat df = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        if (startMs > 0 && endMs > 0) {
            String s = df.format(new Date(startMs));
            String e = df.format(new Date(endMs));
            return s.equals(e) ? s : (s + " 至 " + e);
        }
        if (startMs > 0) return df.format(new Date(startMs)) + " 起";
        return "截至 " + df.format(new Date(endMs));
    }

    private String rangeFileTag() {
        if (startMs <= 0 && endMs <= 0) return "";
        SimpleDateFormat df = new SimpleDateFormat("yyyyMMdd", Locale.US);
        if (startMs > 0 && endMs > 0) {
            String s = df.format(new Date(startMs));
            String e = df.format(new Date(endMs));
            return "_" + (s.equals(e) ? s : (s + "-" + e));
        }
        if (startMs > 0) return "_" + df.format(new Date(startMs)) + "起";
        return "_至" + df.format(new Date(endMs));
    }

    /** 读取全部会话列表（给界面「选择联系人」用）：每行 talker\t显示名\t消息数\t最后时间 */
    public static String dumpContactsTsv(Db db) {
        Map<String, String> names = loadContactsMap(db);
        StringBuilder sb = new StringBuilder();
        try {
            Cur c = db.raw("SELECT talker, count(*) cnt, max(createTime) mt FROM message GROUP BY talker ORDER BY mt DESC");
            if (c != null) {
                try {
                    while (c.next()) {
                        String talker = c.str(0);
                        if (talker == null || talker.length() == 0) continue;
                        int cnt = c.intv(1);
                        long mt = c.lng(2);
                        String dn = resolveDisplayName(names, talker);
                        dn = dn.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ');
                        sb.append(talker).append('\t').append(dn).append('\t').append(cnt).append('\t').append(mt).append('\n');
                        if (sb.length() > 300000) break;
                    }
                } finally {
                    c.close();
                }
            }
        } catch (Throwable ignored) {
        }
        return sb.toString();
    }

    private static Map<String, String> loadContactsMap(Db db) {
        Map<String, String> map = new HashMap<String, String>();
        try {
            Cur c = db.raw("SELECT username, alias, conRemark, nickname FROM rcontact");
            if (c != null) {
                try {
                    while (c.next()) {
                        String u = c.str("username");
                        if (u == null) continue;
                        String remark = c.str("conRemark");
                        String nick = c.str("nickname");
                        String alias = c.str("alias");
                        String n = isNotEmpty(remark) ? remark : (isNotEmpty(nick) ? nick : (isNotEmpty(alias) ? alias : u));
                        map.put(u, n);
                    }
                } finally {
                    c.close();
                }
            }
        } catch (Throwable ignored) {
        }
        return map;
    }

    private static String resolveDisplayName(Map<String, String> map, String talker) {
        String n = map.get(talker);
        if (n != null && n.trim().length() > 0) return n;
        if (talker != null && talker.endsWith("@chatroom")) {
            return "群聊_" + talker.substring(0, Math.min(8, talker.length()));
        }
        return talker == null ? "未知" : talker;
    }

    private static class ChatSummary {
        final String name;
        final String folder;
        final int count;
        final String lastTime;

        ChatSummary(String name, String folder, int count, String lastTime) {
            this.name = name;
            this.folder = folder;
            this.count = count;
            this.lastTime = lastTime;
        }
    }

    public File exportAll() throws Exception {
        String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        File root = Runner.rootDir(ctx);
        workDir = new File(root, ts);
        if (!workDir.exists() && !workDir.mkdirs()) {
            workDir = new File(root, "run");
            workDir.mkdirs();
        }

        displayName.putAll(loadContactsMap(db));
        harvestVoiceTextIndex();
        loadVoiceLengths();
        if (wantImages) {
            imgHelper = new ImgHelper(ctx, cl, userDir);
            imgHelper.loadIndex(db);
            say("图片模块就绪: ImgInfo2 索引 " + imgHelper.totalIndexRows + " 条 | 目录数 "
                    + imgHelper.getRootCount() + " (" + imgHelper.describeRoots() + ")");
        }

        boolean hasTransCol = hasColumn("message", "transContent");
        boolean hasImgCol = hasColumn("message", "imgPath");
        boolean hasSvrCol = hasColumn("message", "msgSvrId");

        List<String> talkers = listTalkers();
        String rangeLabel = formatRangeLabel(startMs, endMs);
        boolean singleMode = (talkers.size() == 1);
        String scopeTag;
        if (singleMode) {
            scopeTag = safeName(nameOf(talkers.get(0)));
            if (scopeTag.length() > 24) scopeTag = scopeTag.substring(0, 24);
        } else {
            scopeTag = selectedTalkers == null ? "全部" : ("选定" + selectedTalkers.size() + "人");
        }

        say("导出配置: " + (wantImages ? "文字+语音转文字+图片" : "纯文字+语音转文字")
                + " | 对象: " + scopeTag + " | 时间: " + rangeLabel
                + " | 待导出会话: " + talkers.size());

        if (talkers.isEmpty()) {
            emptyResult = true;
            cleanDir(workDir);
            return null;
        }

        File zipFile = new File(root, "微信记录_" + scopeTag + rangeFileTag() + "_" + ts + ".zip");
        List<ChatSummary> summaries = new ArrayList<ChatSummary>();

        zos = new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(zipFile)));
        try {
            int done = 0;
            for (String talker : talkers) {
                String name = nameOf(talker);
                String safe = uniqueCleanName(name);
                try {
                    String[] lastTimeHolder = new String[]{""};
                    int count = exportChat(talker, name, safe, singleMode, hasImgCol, hasSvrCol, hasTransCol, lastTimeHolder);
                    if (count > 0) {
                        chatTotal++;
                        summaries.add(new ChatSummary(name, safe, count, lastTimeHolder[0]));
                    }
                } catch (Throwable e) {
                    say("导出会话失败 " + name + " : " + e);
                }
                done++;
                try {
                    String imgStat = wantImages ? ("，图片 " + imgExported) : "";
                    Status.progress(done, talkers.size(),
                            "正在导出 " + done + "/" + talkers.size() + "：" + name
                                    + "（消息 " + msgTotal + "，语音转文字 " + voiceTextHit + "/" + voiceTotal + imgStat + "）");
                } catch (Throwable ignored) {
                }
                if (done % 20 == 0 && flushLogCb != null) {
                    try {
                        flushLogCb.run();
                    } catch (Throwable ignored) {
                    }
                }
            }

            // 方案 A：仅多人导出时在根目录生成交互式「总目录.html」；单人导出根目录直出 张三.html，不放多余 index
            if (!singleMode && !summaries.isEmpty()) {
                putEntry("总目录.html", buildIndexHtml(summaries, scopeTag, rangeLabel).getBytes("UTF-8"));
            }

            // P0 修复：仅当本次导出范围内实际命中语音转文字时才写出汇总文件，严格不含任何未选人员或时间段外的记录
            if (!exportedVoices.isEmpty()) {
                String voiceFileName = singleMode ? "语音转文字.txt" : "语音转文字汇总.txt";
                putEntry(voiceFileName, buildScopedVoiceDump(scopeTag, rangeLabel).getBytes("UTF-8"));
            }

            if (wantImages && imgHelper != null) {
                say("统计: 会话 " + chatTotal + " | 消息 " + msgTotal + " | 语音 " + voiceTotal
                        + " (转文字 " + voiceTextHit + ") | 图片 " + imgExported
                        + " (wxgf解码 " + imgHelper.wxgfDecodedCount
                        + "，仅缩略图 " + imgHelper.thumbFallbackCount
                        + "，本地无缓存 " + imgHelper.missingCount + ")");
            } else {
                say("统计: 会话 " + chatTotal + " | 消息 " + msgTotal + " | 语音 " + voiceTotal + " (含转文字 " + voiceTextHit + ")");
            }
        } finally {
            try {
                zos.close();
            } catch (Throwable ignored) {
            }
            cleanDir(workDir);
        }

        if (chatTotal == 0) {
            emptyResult = true;
            try {
                zipFile.delete();
            } catch (Throwable ignored) {
            }
            return null;
        }

        publish(zipFile);
        return zipFile;
    }

    private boolean hasColumn(String table, String col) {
        try {
            Cur c = db.raw("PRAGMA table_info(" + table + ")");
            if (c == null) return false;
            try {
                while (c.next()) {
                    String n = c.str("name");
                    if (col.equalsIgnoreCase(n)) return true;
                }
            } finally {
                c.close();
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 仅加载到内存作为查询索引，绝不直接全量写出 */
    private void harvestVoiceTextIndex() {
        try {
            Cur c = db.raw("SELECT name FROM sqlite_master WHERE type='table'");
            if (c == null) return;
            List<String> tables = new ArrayList<String>();
            try {
                while (c.next()) {
                    String n = c.str(0);
                    if (n != null) tables.add(n);
                }
            } finally {
                c.close();
            }
            Pattern p = Pattern.compile("(?i)(voice.?trans|voice2txt|v2t|voice.*text|text.*voice)");
            for (String t : tables) {
                if (!p.matcher(t).find()) continue;
                Cur r = db.raw("SELECT * FROM " + t);
                if (r == null) continue;
                try {
                    while (r.next()) {
                        String txt = firstOf(r, new String[]{"content", "text", "transText", "result", "voiceText"});
                        if (!isNotEmpty(txt)) continue;
                        String clean = txt.trim();
                        for (String idCol : new String[]{"msgId", "cmsgId", "msgSvrId", "msg_id", "svrId", "fileName"}) {
                            if (r.has(idCol)) {
                                String k = r.str(idCol);
                                if (isNotEmpty(k)) voiceTextIndex.put(k.trim(), clean);
                            }
                        }
                    }
                } finally {
                    r.close();
                }
            }
        } catch (Throwable e) {
            say("读取语音转文字索引失败: " + e);
        }
    }

    private void loadVoiceLengths() {
        try {
            Cur c = db.raw("SELECT FileName, MsgLocalId, VoiceLength FROM voiceinfo");
            if (c == null) return;
            try {
                while (c.next()) {
                    int len = c.intv("VoiceLength");
                    if (len <= 0) continue;
                    String fn = c.str("FileName");
                    String lid = c.str("MsgLocalId");
                    if (isNotEmpty(fn)) voiceLenMs.put(fn.trim(), len);
                    if (isNotEmpty(lid)) voiceLenMs.put("id:" + lid.trim(), len);
                }
            } finally {
                c.close();
            }
        } catch (Throwable ignored) {
        }
    }

    private String firstOf(Cur r, String[] cols) {
        for (String c : cols) {
            if (r.has(c)) {
                String v = r.str(c);
                if (v != null) return v;
            }
        }
        return null;
    }

    private String buildTimeWhere(boolean leadingAnd) {
        StringBuilder sb = new StringBuilder();
        if (startMs > 0) {
            sb.append(leadingAnd ? " AND " : " WHERE ").append("createTime >= ").append(startMs);
            leadingAnd = true;
        }
        if (endMs > 0) {
            sb.append(leadingAnd ? " AND " : " WHERE ").append("createTime <= ").append(endMs);
        }
        return sb.toString();
    }

    private List<String> listTalkers() {
        List<String> out = new ArrayList<String>();
        try {
            String sql = "SELECT talker, max(createTime) m FROM message"
                    + buildTimeWhere(false)
                    + " GROUP BY talker ORDER BY m DESC";
            Cur c = db.raw(sql);
            if (c != null) {
                try {
                    while (c.next()) {
                        String t = c.str(0);
                        if (t == null || t.length() == 0) continue;
                        if (selectedTalkers != null && !selectedTalkers.contains(t)) continue;
                        out.add(t);
                    }
                } finally {
                    c.close();
                }
            }
        } catch (Throwable e) {
            say("查询会话列表失败: " + e);
        }
        return out;
    }

    private int exportChat(String talker, String name, String safe, boolean singleMode,
                           boolean hasImgCol, boolean hasSvrCol, boolean hasTransCol,
                           String[] lastTimeHolder) throws Exception {
        File fHtml = new File(workDir, safe + ".html");
        File fTxt = new File(workDir, safe + ".txt");
        File fJson = new File(workDir, safe + ".json");

        BufferedWriter wHtml = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(fHtml), "UTF-8"), 32 * 1024);
        BufferedWriter wTxt = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(fTxt), "UTF-8"), 32 * 1024);
        BufferedWriter wJson = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(fJson), "UTF-8"), 32 * 1024);

        boolean isGroup = talker != null && talker.endsWith("@chatroom");
        int n = 0;

        String cols = "msgId, createTime, type, isSend, content"
                + (hasImgCol ? ", imgPath" : "")
                + (hasSvrCol ? ", msgSvrId" : "")
                + (hasTransCol ? ", transContent" : "");
        String timeFilter = buildTimeWhere(true);

        try {
            wHtml.write(chatHtmlHead(name, !singleMode));
            wJson.write("[");

            long lastTime = Long.MIN_VALUE;
            long lastMsgId = Long.MIN_VALUE;

            while (true) {
                String sql;
                String[] args;
                if (lastTime == Long.MIN_VALUE) {
                    sql = "SELECT " + cols + " FROM message WHERE talker=?" + timeFilter
                            + " ORDER BY createTime ASC, msgId ASC LIMIT " + PAGE_SIZE;
                    args = new String[]{talker};
                } else {
                    sql = "SELECT " + cols + " FROM message WHERE talker=?" + timeFilter
                            + " AND (createTime > ? OR (createTime = ? AND msgId > ?))"
                            + " ORDER BY createTime ASC, msgId ASC LIMIT " + PAGE_SIZE;
                    args = new String[]{talker, String.valueOf(lastTime), String.valueOf(lastTime), String.valueOf(lastMsgId)};
                }

                Cur c = db.raw(sql, args);
                if (c == null) break;
                int batchCount = 0;
                try {
                    while (c.next()) {
                        batchCount++;
                        long msgIdNum = c.lng("msgId");
                        long createTime = c.lng("createTime");
                        lastTime = createTime;
                        lastMsgId = msgIdNum;

                        int type = c.intv("type");
                        int isSend = c.intv("isSend");
                        String rawContent = c.str("content");
                        String imgPath = hasImgCol ? c.str("imgPath") : null;
                        String svrId = hasSvrCol ? c.str("msgSvrId") : null;
                        String transCol = hasTransCol ? c.str("transContent") : null;
                        String msgId = String.valueOf(msgIdNum);

                        String who = isSend == 1 ? "我" : name;
                        String content = rawContent;
                        if (isGroup && isSend == 0 && rawContent != null) {
                            int colon = rawContent.indexOf(":\n");
                            if (colon > 0 && colon < 64 && !rawContent.substring(0, colon).contains("<")) {
                                String senderId = rawContent.substring(0, colon).trim();
                                who = nameOf(senderId);
                                content = rawContent.substring(colon + 2);
                            }
                        }

                        String time = fmt(createTime);
                        lastTimeHolder[0] = time;

                        n++;
                        msgTotal++;

                        // 语音消息处理（仅收集当前导出范围内的转文字）
                        String voiceTrans = null;
                        int voiceSec = 0;
                        if (type == 34) {
                            voiceTotal++;
                            voiceSec = lookupVoiceSeconds(msgId, imgPath, content);
                            voiceTrans = bodyText(resolveVoiceText(msgId, svrId, imgPath, transCol));
                            if (isNotEmpty(voiceTrans)) {
                                voiceTextHit++;
                                String entryLine = "[" + time + "] "
                                        + (singleMode ? who : (name + " / " + who))
                                        + (voiceSec > 0 ? (" (" + voiceSec + "秒)") : "")
                                        + ": " + voiceTrans;
                                exportedVoices.add(entryLine);
                            }
                        }

                        String prefix = singleMode ? "" : (safe + "/");
                        String imgRelHref = null;
                        boolean imgThumbOnly = false;
                        boolean imgMissing = false;
                        if (type == 3 && wantImages && imgHelper != null) {
                            ImgHelper.ResolvedImg resolved = imgHelper.resolveAndDecode(msgId, svrId, imgPath);
                            if (resolved != null) {
                                imgExported++;
                                String imgFileName = String.format(Locale.US, "%05d_%s%s", imgExported, msgId, resolved.ext);
                                imgRelHref = "图片/" + imgFileName;
                                try {
                                    ImgHelper.putStoredEntry(zos, prefix + imgRelHref, resolved.data);
                                    imgThumbOnly = resolved.thumbOnly;
                                } catch (Throwable e) {
                                    say("写入图片失败 " + imgFileName + ": " + e);
                                    imgRelHref = null;
                                    imgMissing = true;
                                }
                            } else {
                                imgMissing = true;
                            }
                        }

                        Quote quote = parseQuote(type, content);
                        String plainText = quote != null ? quote.plainText()
                                : buildPlain(type, content, voiceTrans, voiceSec, imgRelHref, imgThumbOnly, imgMissing);
                        // 两个数组都按游标顺序写出，跨数据库分页时也只保留当前消息。
                        if (n > 1) {
                            wHtml.write(',');
                            wJson.write(',');
                        }
                        wHtml.write(buildChatMessage(type, isSend, who, time, content, plainText, quote,
                                voiceTrans, voiceSec, imgRelHref, imgThumbOnly, imgMissing));

                        wTxt.write("[");
                        wTxt.write(time);
                        wTxt.write("] ");
                        wTxt.write(who);
                        wTxt.write(": ");
                        wTxt.write(plainText);
                        wTxt.write('\n');

                        wJson.write("{\"time\":\"");
                        wJson.write(time);
                        wJson.write("\",\"who\":\"");
                        wJson.write(jsonEsc(who));
                        wJson.write("\",\"send\":");
                        wJson.write(String.valueOf(isSend));
                        wJson.write(",\"type\":");
                        wJson.write(String.valueOf(type));
                        wJson.write(",\"text\":\"");
                        wJson.write(jsonEsc(plainText));
                        wJson.write("\"}");
                    }
                } finally {
                    c.close();
                }
                if (batchCount < PAGE_SIZE) break;
            }

            wHtml.write(chatHtmlFoot());
            wJson.write("]");
        } finally {
            safeClose(wHtml);
            safeClose(wTxt);
            safeClose(wJson);
        }

        if (n == 0) {
            fHtml.delete();
            fTxt.delete();
            fJson.delete();
            return 0;
        }

        // 方案 A：单人直出根目录；多人按人建文件夹
        String prefix = singleMode ? "" : (safe + "/");
        putFileEntry(prefix + safe + ".html", fHtml);
        putFileEntry(prefix + safe + ".txt", fTxt);
        putFileEntry(prefix + safe + ".json", fJson);
        fHtml.delete();
        fTxt.delete();
        fJson.delete();
        return n;
    }

    private String resolveVoiceText(String msgId, String svrId, String imgPath, String transCol) {
        String t = null;
        if (isNotEmpty(msgId)) t = voiceTextIndex.get(msgId.trim());
        if (t == null && isNotEmpty(imgPath)) t = voiceTextIndex.get(imgPath.trim());
        if (t == null && isNotEmpty(svrId)) t = voiceTextIndex.get(svrId.trim());
        if (t == null && isNotEmpty(transCol)) t = transCol.trim();
        if (t == null && asr != null && asr.enabled()) {
            File src = resolveVoice(imgPath);
            if (src != null && src.exists() && !isSilkHeader(src)) {
                File wav = new File(workDir, "asr_" + voiceTotal + ".wav");
                if (Amr.toWav(src, wav)) {
                    String r = asr.transcribe(wav);
                    if (isNotEmpty(r)) t = r.trim();
                    wav.delete();
                }
            }
        }
        return t;
    }

    private int lookupVoiceSeconds(String msgId, String imgPath, String content) {
        Integer ms = null;
        if (isNotEmpty(imgPath)) ms = voiceLenMs.get(imgPath.trim());
        if (ms == null && isNotEmpty(msgId)) ms = voiceLenMs.get("id:" + msgId.trim());
        if (ms != null && ms > 0) return Math.max(1, (ms + 500) / 1000);
        if (content != null) {
            String[] parts = content.split(":");
            if (parts.length >= 2) {
                try {
                    int v = Integer.parseInt(parts[1].trim());
                    if (v > 0) return Math.max(1, (v + 500) / 1000);
                } catch (Throwable ignored) {
                }
            }
        }
        return 0;
    }

    // 最多解两层，遇到消息 XML 时先提取字段，避免误解码结构。
    private static String decodeXmlEntities(String text) {
        if (text == null) return "";
        for (int pass = 0; pass < 2 && text.indexOf('&') >= 0; pass++) {
            if (isMessageXml(text)) break;
            Matcher m = XML_ENTITY.matcher(text);
            StringBuilder out = new StringBuilder(text.length());
            int start = 0;
            while (m.find()) {
                String name = m.group(1);
                int cp;
                switch (name) {
                    case "lt": cp = '<'; break;
                    case "gt": cp = '>'; break;
                    case "quot": cp = '"'; break;
                    case "apos": cp = '\''; break;
                    case "amp": cp = '&'; break;
                    default:
                        boolean hex = name.charAt(1) == 'x' || name.charAt(1) == 'X';
                        try {
                            cp = Integer.parseInt(name.substring(hex ? 2 : 1), hex ? 16 : 10);
                        } catch (NumberFormatException e) {
                            continue;
                        }
                        if (!isXmlChar(cp)) continue;
                }
                out.append(text, start, m.start()).appendCodePoint(cp);
                start = m.end();
            }
            if (start == 0) break;
            text = out.append(text, start, text.length()).toString();
        }
        return text;
    }

    private static boolean isXmlChar(int cp) {
        return cp == 9 || cp == 10 || cp == 13 || (cp >= 0x20 && cp <= 0xD7FF)
                || (cp >= 0xE000 && cp <= 0xFFFD) || (cp >= 0x10000 && cp <= 0x10FFFF);
    }

    private static boolean isMessageXml(String text) {
        return text.indexOf('<') >= 0 && MESSAGE_XML.matcher(text).find();
    }

    // 仅展开消息包装，普通正文中的尖括号留给输出层转义。
    private String bodyText(String value) {
        String text = decodeXmlEntities(value);
        for (int depth = 0; depth < 2 && isMessageXml(text); depth++) {
            String body = rawTag(text, "title");
            if (body.isEmpty()) body = rawTag(text, "content");
            if (body.isEmpty()) body = rawTag(text, "text");
            if (body.isEmpty()) body = rawTag(text, "replacemsg");
            if (body.isEmpty()) {
                body = text.replace("<![CDATA[", "").replace("]]>", "").replaceAll("<[^>]+>", "").trim();
            }
            text = decodeXmlEntities(body);
        }
        return isMessageXml(text) || INVISIBLE_BODY.matcher(text).matches() ? "" : text;
    }

    // 每条引用只解析一次，三种输出共用同一份可显示文本。
    private static final class Quote {
        String reply = "";
        String sender = "";
        String text = UNKNOWN_QUOTE;

        String plainText() {
            String prefix = reply.isEmpty() ? "" : reply + " ";
            return prefix + "[引用" + (sender.isEmpty() ? "" : " " + sender) + ": " + text + "]";
        }
    }

    private Quote parseQuote(int type, String content) {
        String xml = content == null ? "" : content;
        if (type != 822083633 && (type == 1 || type == 3 || type == 34 || !xml.contains("refermsg"))) {
            return null;
        }
        if (!xml.contains("<refermsg")) xml = decodeXmlEntities(xml);
        Matcher start = QUOTE_START.matcher(xml);
        int cut = start.find() ? start.start() : -1;
        if (cut < 0 && type != 822083633) return null;

        Quote quote = new Quote();
        quote.reply = quoteText(rawTag(cut < 0 ? xml : xml.substring(0, cut), "title"));
        int end = xml.lastIndexOf("</refermsg>");
        if (cut < 0 || end <= cut) return quote;
        String fragment = xml.substring(cut, end + "</refermsg>".length());
        // 仅解析本地引用片段，拒绝文档类型和外部实体。
        if (fragment.contains("<!DOCTYPE") || fragment.contains("<!ENTITY")) return quote;
        // 内嵌文档声明不能直接出现在元素中，保留其后的卡片节点。
        if (fragment.contains("<?xml")) fragment = INNER_XML_DECL.matcher(fragment).replaceFirst("$1");
        try {
            if (quoteParser == null) {
                DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
                factory.setExpandEntityReferences(false);
                quoteParser = factory.newDocumentBuilder();
                quoteParser.setEntityResolver((publicId, systemId) -> {
                    throw new SAXException("引用消息禁止加载外部实体");
                });
                quoteParser.setErrorHandler(new DefaultHandler());
            }
            Element ref = quoteParser.parse(new InputSource(new StringReader(fragment))).getDocumentElement();
            quote.sender = quoteText(leafText(child(ref, "displayname"))).trim();
            String kind = leafText(child(ref, "type")).trim();
            quote.text = quoteSummary(kind, child(ref, "content"));
        } catch (ParserConfigurationException | SAXException | java.io.IOException | RuntimeException e) {
            // 损坏的引用不影响其余消息，也不把解析异常或原始内容拼入正文。
            quoteParser = null;
        }
        return quote;
    }

    // 只取直接子元素，内层卡片的 type 不能决定外层引用类型。
    private static Element child(Element parent, String name) {
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n.getNodeType() == Node.ELEMENT_NODE && name.equals(n.getNodeName())) return (Element) n;
        }
        return null;
    }

    private static String leafText(Element element) {
        if (element == null) return "";
        for (Node n = element.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n.getNodeType() == Node.ELEMENT_NODE) return "";
        }
        return element.getTextContent();
    }

    private static String quoteText(String value) {
        String text = decodeXmlEntities(value);
        if (INVISIBLE_BODY.matcher(text).matches() || QUOTE_MARKUP.matcher(text).find()
                || VOICE_METADATA.matcher(text).find()) return "";
        return text;
    }

    private String quoteSummary(String kind, Element content) {
        switch (kind) {
            case "1": {
                String text = quoteText(leafText(content));
                return text.isEmpty() ? UNKNOWN_QUOTE : text;
            }
            case "3": return "[图片]";
            case "34": return quoteVoice(decodeXmlEntities(leafText(content)));
            case "43": return "[视频]";
            case "47": return "[动画表情]";
            case "49": {
                if (content == null) return "[链接/文件]";
                Element title = (Element) content.getElementsByTagName("title").item(0);
                String value = title != null ? leafText(title)
                        : rawTag(decodeXmlEntities(leafText(content)), "title");
                String label = quoteText(value).trim();
                return label.isEmpty() ? "[链接/文件]" : label;
            }
            default: return UNKNOWN_QUOTE;
        }
    }

    private static String quoteVoice(String value) {
        Matcher m = QUOTE_VOICE.matcher(value.trim());
        if (m.matches()) {
            try {
                int duration = Integer.parseInt(m.group(1));
                if (duration > 0) {
                    // 无单位时按微信常见的 1～60 秒判断，更大的数按毫秒四舍五入。
                    long seconds = duration <= 60 ? duration : Math.max(1L, (duration + 500L) / 1000L);
                    return "[语音 " + seconds + "\"]";
                }
            } catch (NumberFormatException ignored) {
            }
        }
        return "[语音]";
    }

    private String buildPlain(int type, String content, String voiceTrans, int voiceSec,
                              String imgRelHref, boolean imgThumbOnly, boolean imgMissing) {
        if (type == 34) {
            String dur = voiceSec > 0 ? (" " + voiceSec + "秒") : "";
            return isNotEmpty(voiceTrans) ? ("[语音" + dur + "] " + voiceTrans) : ("[语音" + dur + " (微信内未转文字)]");
        }
        if (type == 3) {
            if (imgRelHref != null) {
                return imgThumbOnly ? ("[图片: " + imgRelHref + " (仅本地缩略图)]") : ("[图片: " + imgRelHref + "]");
            }
            return imgMissing ? "[图片已过期且本地无缓存]" : "[图片]";
        }
        String body = parseMessageBody(type, content == null ? "" : content);
        return isNotEmpty(body) ? body : EMPTY_BODY;
    }

    private String parseMessageBody(int type, String content) {
        switch (type) {
            case 1:
                return bodyText(content);
            case 42:
            case 66: {
                String nick = attr(content, "nickname");
                return isNotEmpty(nick) ? ("[名片] " + nick) : "[名片]";
            }
            case 43:
            case 62:
                return "[视频]";
            case 47:
                return "[表情]";
            case 48: {
                String label = attr(content, "label");
                String poi = attr(content, "poiname");
                String loc = isNotEmpty(poi) ? poi : label;
                return isNotEmpty(loc) ? ("[位置] " + loc) : "[位置]";
            }
            case 50:
                return "[音视频通话]";
            case 10000:
            case 10002:
            case 570425393:
                return cleanSystemText(content);
            case 49:
            case 822083633:
            case 1090519089:
            case 419430449:
            case 436207665:
            case 754974769:
            case 805306417:
            case 922746929:
            case 285212721:
                return parseAppMsgPlain(type, content);
        }
        String trimmed = content.trim();
        if (trimmed.startsWith("<?xml") || trimmed.startsWith("<msg") || trimmed.startsWith("<sysmsg")) {
            String parsed = parseAppMsgPlain(type, trimmed);
            if (isNotEmpty(parsed)) return parsed;
        }
        return bodyText(content);
    }

    /** 只写阅读器需要的展示字段，图片仅保存相对于会话 HTML 的 ZIP 路径。 */
    private String buildChatMessage(int type, int isSend, String who, String time,
                                    String content, String plainText, Quote quote, String voiceTrans, int voiceSec,
                                    String imgRelHref, boolean imgThumbOnly, boolean imgMissing) {
        if (content == null) content = "";
        StringBuilder msg = new StringBuilder(128);
        msg.append("{\"time\":\"").append(time).append('"');
        if (type == 10000 || type == 10002 || type == 570425393 || type == 922746929) {
            chatField(msg, "kind", "system");
            chatField(msg, "text", plainText);
            return msg.append('}').toString();
        }

        chatField(msg, "who", who);
        if (isSend == 1) msg.append(",\"send\":true");

        // 优先展示引用，避免被内层卡片的支付字段误判。
        if (quote != null) {
            chatField(msg, "kind", "quote");
            chatField(msg, "text", quote.reply);
            chatField(msg, "sender", quote.sender);
            chatField(msg, "quote", quote.text);
        } else if (type == 3 && imgRelHref != null) {
            chatField(msg, "kind", "image");
            chatField(msg, "src", imgRelHref);
            if (imgThumbOnly) msg.append(",\"thumb\":true");
        } else if (type == 3 && imgMissing) {
            chatField(msg, "kind", "missing");
            chatField(msg, "text", plainText);
        } else if (type == 436207665 || (type == 49 && content.contains("<wcpayinfo>") && content.contains("<sendertitle>"))) {
            chatField(msg, "kind", "redpacket");
            String wish = tag(content, "sendertitle");
            String desc = tag(content, "receivertitle");
            chatField(msg, "text", isNotEmpty(wish) ? wish : "恭喜发财，大吉大利");
            chatField(msg, "detail", isNotEmpty(desc) ? desc : "查看红包");
        } else if (type == 419430449 || (type == 49 && content.contains("<feedesc>"))) {
            chatField(msg, "kind", "transfer");
            String fee = tag(content, "feedesc");
            String memo = tag(content, "pay_memo");
            chatField(msg, "text", isNotEmpty(fee) ? fee : "微信转账");
            chatField(msg, "detail", isNotEmpty(memo) ? memo : (isSend == 1 ? "已发起转账" : "请收款"));
        } else if (type == 34) {
            chatField(msg, "kind", "voice");
            msg.append(",\"seconds\":").append(voiceSec);
            chatField(msg, "text", voiceTrans);
        } else if (type == 1090519089 || (type == 49 && "6".equals(tag(content, "type")))) {
            chatField(msg, "kind", "file");
            String title = tag(content, "title");
            String size = formatBytes(tag(content, "totallen"));
            String ext = tag(content, "fileext").toUpperCase(Locale.US);
            if (!isNotEmpty(ext)) ext = "FILE";
            chatField(msg, "text", isNotEmpty(title) ? title : "文件");
            chatField(msg, "detail", isNotEmpty(size) ? size : "微信文件");
            chatField(msg, "ext", ext.length() > 5 ? ext.substring(0, 5) : ext);
        } else if (type == 42 || type == 66) {
            chatField(msg, "kind", "contact");
            String nick = attr(content, "nickname");
            chatField(msg, "text", isNotEmpty(nick) ? nick : "联系人名片");
            chatField(msg, "detail", attr(content, "alias"));
        } else if (type == 48) {
            chatField(msg, "kind", "loc");
            String poi = attr(content, "poiname");
            chatField(msg, "text", isNotEmpty(poi) ? poi : "位置分享");
            chatField(msg, "detail", attr(content, "label"));
        } else if (type == 49 || type == 285212721 || type == 754974769 || type == 805306417) {
            String title = tag(content, "title");
            if (isNotEmpty(title)) {
                chatField(msg, "kind", "link");
                chatField(msg, "text", title);
                String des = tag(content, "des");
                if (isNotEmpty(des) && !des.equals(title)) {
                    chatField(msg, "detail", des.length() > 100 ? des.substring(0, 100) + "…" : des);
                }
                String url = tag(content, "url");
                if (url.startsWith("http://") || url.startsWith("https://")) chatField(msg, "href", url);
                String source = tag(content, "sourcedisplayname");
                chatField(msg, "source", isNotEmpty(source) ? source : (type == 754974769 ? "视频号" : "链接 / 卡片"));
            } else {
                chatField(msg, "text", plainText);
            }
        } else {
            chatField(msg, "text", plainText);
        }
        return msg.append('}').toString();
    }

    private void chatField(StringBuilder out, String key, String value) {
        // HTML 解析器会在 JSON 字符串内识别结束标签，转义 '<' 后由 JSON.parse 还原。
        out.append(",\"").append(key).append("\":\"")
                .append(jsonEsc(value).replace("<", "\\u003c")).append('"');
    }

    private String formatBytes(String raw) {
        if (!isNotEmpty(raw)) return "";
        try {
            long b = Long.parseLong(raw.trim());
            if (b <= 0) return "";
            if (b < 1024) return b + " B";
            if (b < 1024 * 1024) return String.format(Locale.US, "%.1f KB", b / 1024.0);
            return String.format(Locale.US, "%.2f MB", b / (1024.0 * 1024.0));
        } catch (Throwable ignored) {
            return "";
        }
    }

    private String parseAppMsgPlain(int type, String xml) {
        if (xml == null || xml.length() == 0) return EMPTY_BODY;
        if (type == 419430449) {
            String fee = tag(xml, "feedesc");
            String memo = tag(xml, "pay_memo");
            return "[转账" + (isNotEmpty(fee) ? (" " + fee) : "") + (isNotEmpty(memo) ? (" · " + memo) : "") + "]";
        }
        if (type == 436207665) {
            String wish = tag(xml, "sendertitle");
            return "[红包" + (isNotEmpty(wish) ? (" " + wish) : "") + "]";
        }
        String title = tag(xml, "title");
        String des = tag(xml, "des");
        if (isNotEmpty(title)) {
            if (type == 1090519089) return "[文件] " + title;
            if (isNotEmpty(des) && !des.equals(title)) {
                return "[链接/卡片] " + title + " - " + (des.length() > 80 ? des.substring(0, 80) + "…" : des);
            }
            return "[链接/卡片] " + title;
        }
        String sys = cleanSystemText(xml);
        return isNotEmpty(sys) ? sys : EMPTY_BODY;
    }

    private String cleanSystemText(String s) {
        if (s == null) return "";
        String t = s.replace("<br/>", " ").replace("<br>", " ");
        if (t.contains("<replacemsg>")) {
            String r = tag(t, "replacemsg");
            if (isNotEmpty(r)) return r.trim();
        }
        if (t.contains("<template>")) {
            String r = tag(t, "template");
            if (isNotEmpty(r)) return bodyText(r.replaceAll("<[^>]+>", "").trim());
        }
        return bodyText(isMessageXml(t) ? t : t.replaceAll("<[^>]+>", "").trim());
    }

    private File resolveVoice(String imgPath) {
        if (!isNotEmpty(imgPath)) return null;
        if (resolveCache.containsKey(imgPath)) return resolveCache.get(imgPath);
        File hit = null;
        String rel = imgPath.trim();
        String h = Runner.md5(rel);
        if (h != null && h.length() >= 4 && userDir != null) {
            String sub = "voice2/" + h.substring(0, 2) + "/" + h.substring(2, 4);
            File f1 = new File(userDir, sub + "/msg_" + rel + ".amr");
            if (f1.exists()) hit = f1;
        }
        resolveCache.put(imgPath, hit);
        return hit;
    }

    private static boolean isSilkHeader(File f) {
        InputStream in = null;
        try {
            in = new FileInputStream(f);
            byte[] head = new byte[12];
            int n = in.read(head);
            if (n <= 0) return false;
            String s = new String(head, 0, n, "ISO-8859-1");
            return s.contains("#!SILK_V3");
        } catch (Throwable ignored) {
            return false;
        } finally {
            try {
                if (in != null) in.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private void putFileEntry(String entryName, File src) {
        InputStream in = null;
        try {
            in = new FileInputStream(src);
            zos.putNextEntry(new ZipEntry(entryName));
            byte[] buf = new byte[64 * 1024];
            int r;
            while ((r = in.read(buf)) > 0) zos.write(buf, 0, r);
            zos.closeEntry();
        } catch (Throwable e) {
            say("写入失败 " + entryName + " : " + e);
        } finally {
            try {
                if (in != null) in.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private void putEntry(String name, byte[] data) {
        try {
            zos.putNextEntry(new ZipEntry(name));
            zos.write(data);
            zos.closeEntry();
        } catch (Throwable e) {
            say("写入失败 " + name + " : " + e);
        }
    }

    /** 仅输出本次导出范围内（选定人 + 时间段）命中的语音转文字 */
    private String buildScopedVoiceDump(String scopeTag, String rangeLabel) {
        StringBuilder sb = new StringBuilder();
        sb.append("微信语音转文字汇总（对象：").append(scopeTag)
                .append(" | 时间：").append(rangeLabel)
                .append(" | 共 ").append(exportedVoices.size()).append(" 条）\n")
                .append("========================================\n\n");
        for (String line : exportedVoices) {
            sb.append(line).append('\n');
        }
        return sb.toString();
    }

    /** 多人导出根目录交互式总目录（带搜索与统计） */
    private String buildIndexHtml(List<ChatSummary> list, String scopeTag, String rangeLabel) {
        StringBuilder sb = new StringBuilder();
        sb.append("<!doctype html><html><head><meta charset='utf-8'>")
                .append("<meta name='viewport' content='width=device-width,initial-scale=1'>")
                .append("<title>微信聊天记录总目录</title><style>")
                .append("body{font-family:-apple-system,'PingFang SC',sans-serif;background:#f2f7f4;color:#111827;margin:0;padding:16px}")
                .append(".wrap{max-width:760px;margin:0 auto}")
                .append(".hero{background:#fff;border:1px solid #dce7e0;border-radius:14px;padding:16px 18px;margin-bottom:14px}")
                .append(".hero h2{margin:0 0 6px;font-size:20px}.meta{color:#6b7280;font-size:13px;line-height:1.6}")
                .append(".search{width:100%;box-sizing:border-box;padding:10px 14px;border:1px solid #d1dfd7;border-radius:10px;font-size:14px;margin-bottom:12px;outline:none}")
                .append(".search:focus{border-color:#07c160}")
                .append(".list{background:#fff;border:1px solid #dce7e0;border-radius:14px;overflow:hidden}")
                .append(".item{display:flex;align-items:center;justify-content:space-between;padding:12px 16px;border-bottom:1px solid #edf2ef;gap:12px}")
                .append(".item:last-child{border-bottom:none}")
                .append(".name{font-size:15px;font-weight:600;color:#111827;text-decoration:none}")
                .append(".sub{font-size:12px;color:#6b7280;margin-top:2px}")
                .append(".ops a{display:inline-block;padding:5px 10px;border-radius:8px;font-size:12px;text-decoration:none;margin-left:6px}")
                .append(".btn-h{background:#e6f9ee;color:#069e4e;font-weight:600}")
                .append(".btn-t{background:#f3f4f6;color:#374151}")
                .append("</style></head><body><div class='wrap'>")
                .append("<div class='hero'><h2>微信聊天记录总目录</h2>")
                .append("<div class='meta'>对象：").append(esc(scopeTag))
                .append(" · 时间：").append(esc(rangeLabel))
                .append("<br>共 <b>").append(chatTotal).append("</b> 个会话，<b>").append(msgTotal)
                .append("</b> 条消息，<b>").append(voiceTextHit).append("</b> 条语音转文字</div></div>")
                .append("<input class='search' id='q' placeholder='搜索联系人或群聊名称…' oninput='f()'>")
                .append("<div class='list' id='list'>");
        for (ChatSummary s : list) {
            String encFolder = urlSeg(s.folder);
            sb.append("<div class='item' data-k='").append(esc(s.name.toLowerCase(Locale.US))).append("'>")
                    .append("<div><a class='name' href='").append(encFolder).append("/").append(encFolder).append(".html'>")
                    .append(esc(s.name)).append("</a><div class='sub'>")
                    .append(s.count).append(" 条消息");
            if (isNotEmpty(s.lastTime)) sb.append(" · 最近 ").append(esc(s.lastTime));
            sb.append("</div></div><div class='ops'>")
                    .append("<a class='btn-h' href='").append(encFolder).append("/").append(encFolder).append(".html'>阅读</a>")
                    .append("<a class='btn-t' href='").append(encFolder).append("/").append(encFolder).append(".txt'>TXT</a>")
                    .append("</div></div>");
        }
        sb.append("</div></div><script>function f(){var v=document.getElementById('q').value.trim().toLowerCase();")
                .append("document.querySelectorAll('#list .item').forEach(function(el){")
                .append("el.style.display=!v||el.dataset.k.indexOf(v)>=0?'flex':'none';});}</script></body></html>");
        return sb.toString();
    }

    private String chatHtmlHead(String title, boolean showBack) {
        StringBuilder sb = new StringBuilder();
        sb.append("<!doctype html><html><head><meta charset='utf-8'>")
                .append("<meta name='viewport' content='width=device-width,initial-scale=1'>")
                .append("<title>").append(esc(title)).append("</title><style>")
                .append("body{font-family:-apple-system,'PingFang SC',sans-serif;background:#ededed;margin:0;padding:0;color:#111827}")
                .append(".topbar{position:sticky;top:0;z-index:10;background:#f7f7f7;border-bottom:1px solid #e5e5e5;padding:10px 14px;display:flex;align-items:center;gap:10px}")
                .append(".back{color:#07c160;text-decoration:none;font-weight:600;font-size:14px;white-space:nowrap}")
                .append(".ttl{font-size:16px;font-weight:600;flex:1;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}")
                .append(".q{width:130px;padding:6px 10px;border:1px solid #d9d9d9;border-radius:8px;font-size:13px;background:#fff;outline:none}")
                .append(".q:focus{border-color:#07c160;width:180px}")
                .append(".chat{max-width:780px;margin:0 auto;padding:12px 12px 36px}")
                .append(".day-sep{text-align:center;margin:16px 0 10px}")
                .append(".day-sep span{background:#dadada;color:#fff;font-size:12px;padding:3px 10px;border-radius:6px}")
                .append(".sys-row{text-align:center;margin:10px 0}")
                .append(".sys-pill{display:inline-block;background:rgba(0,0,0,.06);color:#6b7280;font-size:12px;padding:4px 10px;border-radius:6px;max-width:85%}")
                .append(".row,.sys-row{content-visibility:auto;contain-intrinsic-size:auto 72px}")
                .append(".row{margin:10px 0;display:flex;flex-direction:column}")
                .append(".row.me{align-items:flex-end}.row.other{align-items:flex-start}")
                .append(".meta{font-size:11px;color:#8c8c8c;margin:0 4px 3px}")
                .append(".bubble{max-width:78%;background:#fff;border-radius:8px;padding:9px 12px;font-size:15px;line-height:1.5;word-break:break-word;box-shadow:0 1px 1px rgba(0,0,0,.04)}")
                .append(".row.me .bubble{background:#95ec69}")
                .append(".quote-box{margin-top:6px;padding:6px 8px;background:rgba(0,0,0,.06);border-radius:6px;font-size:12px;color:#4b5563;line-height:1.4}")
                .append(".voice-bar{display:flex;align-items:center;justify-content:space-between;font-size:14px;font-weight:500}")
                .append(".voice-ico{font-weight:700;letter-spacing:-1px;margin-right:8px}")
                .append(".voice-txt{margin-top:6px;padding-top:6px;border-top:1px solid rgba(0,0,0,.08);font-size:14px;color:#1f2937}")
                .append(".voice-empty{font-size:12px;color:#6b7280}")
                .append(".card{width:248px;max-width:80%;border-radius:8px;overflow:hidden;box-shadow:0 1px 2px rgba(0,0,0,.08);background:#fff}")
                .append(".card-redpacket .rp-top{background:#fa9d3b;color:#fff;padding:12px;display:flex;align-items:center;gap:10px}")
                .append(".card-transfer .rp-top{background:#f39c38;color:#fff;padding:12px;display:flex;align-items:center;gap:10px}")
                .append(".rp-icon,.tr-icon{width:38px;height:38px;border-radius:8px;background:#e6503b;color:#ffe4a0;display:flex;align-items:center;justify-content:center;font-weight:700;font-size:20px;flex-shrink:0}")
                .append(".tr-icon{background:rgba(255,255,255,.22);color:#fff;border:1.5px solid #fff;border-radius:50%}")
                .append(".rp-title{font-size:15px;font-weight:600;line-height:1.3}.rp-sub{font-size:12px;opacity:.9;margin-top:2px}")
                .append(".rp-foot,.card-foot{background:#fff;color:#8c8c8c;font-size:11px;padding:6px 12px;border-top:1px solid #f0f0f0}")
                .append(".file-body{padding:12px;display:flex;align-items:center;gap:10px}")
                .append(".file-meta{flex:1;min-width:0}.file-title{font-size:14px;font-weight:600;color:#111827;word-break:break-all}")
                .append(".file-size{font-size:12px;color:#6b7280;margin-top:3px}")
                .append(".file-badge{padding:6px 8px;border-radius:6px;background:#e6f9ee;color:#069e4e;font-size:11px;font-weight:700;flex-shrink:0}")
                .append(".contact-ava,.loc-ico{width:38px;height:38px;border-radius:8px;background:#eef2ff;color:#2563eb;display:flex;align-items:center;justify-content:center;font-weight:700;flex-shrink:0}")
                .append(".card-link{padding-top:10px}.link-title{display:block;padding:0 12px;font-size:14px;font-weight:600;color:#111827;text-decoration:none;line-height:1.4}")
                .append("a.link-title:hover{color:#07c160}.link-des{padding:4px 12px 10px;font-size:12px;color:#6b7280;line-height:1.45}")
                .append(".img-wrap{max-width:250px;background:#fff;padding:4px;border-radius:10px;box-shadow:0 1px 2px rgba(0,0,0,.08)}")
                .append(".chat-img{display:block;max-width:240px;max-height:320px;width:auto;height:auto;object-fit:contain;border-radius:7px;cursor:zoom-in}")
                .append(".img-cap{font-size:11px;color:#9ca3af;padding:4px 4px 1px;text-align:center}")
                .append(".img-miss{color:#6b7280;font-size:13px}")
                .append(".lb{display:none;position:fixed;inset:0;background:rgba(0,0,0,.86);z-index:99;align-items:center;justify-content:center;padding:16px}")
                .append(".lb img{max-width:96vw;max-height:94vh;object-fit:contain;border-radius:6px}")
                .append("</style></head><body><div class='topbar'>");
        if (showBack) sb.append("<a class='back' href='../总目录.html'>‹ 总目录</a>");
        sb.append("<div class='ttl'>").append(esc(title)).append("</div>")
                .append("<input class='q' id='q' placeholder='页内搜索…'></div>")
                .append("<div class='chat' id='chat'></div><div id='sentinel' style='height:1px'></div>")
                .append("<div class='lb' id='lb'><img id='lbi' loading='lazy' decoding='async'></div>")
                .append("<script id=\"chat-data\" type=\"application/json\">[");
        return sb.toString();
    }

    private String chatHtmlFoot() {
        return "]</script><script>\n" + ChatScript.SOURCE + "</script></body></html>";
    }

    private void publish(File zip) {
        if (zip == null || !zip.exists()) return;
        boolean ok = Out.copyFile(ctx, zip, zip.getName(), "application/zip");
        if (ok) {
            publishedLocation = Out.displayPath() + zip.getName();
            say("已保存至: " + publishedLocation);
            try {
                zip.delete();
            } catch (Throwable ignored) {
            }
        } else {
            publishedLocation = zip.getAbsolutePath();
            say("写入公共目录失败，文件已保留在: " + publishedLocation);
        }
    }

    /** 仅用干净备注/昵称命名，遇到重名时追加 _2 / _3，不再拼接丑陋的 wxid 后缀 */
    private String uniqueCleanName(String name) {
        String base = safeName(name);
        if (base.length() > 48) base = base.substring(0, 48);
        String cand = base;
        int idx = 2;
        while (!usedSafeNames.add(cand)) {
            cand = base + "_" + idx;
            idx++;
        }
        return cand;
    }

    private String urlSeg(String s) {
        try {
            return java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20");
        } catch (Throwable ignored) {
            return s;
        }
    }

    private String nameOf(String talker) {
        return resolveDisplayName(displayName, talker);
    }

    private String safeName(String s) {
        if (s == null) return "未命名";
        String r = s.replaceAll("[\\\\/:*?\"<>|\\s]", "_").replaceAll("_+", "_");
        if (r.startsWith("_")) r = r.substring(1);
        if (r.endsWith("_")) r = r.substring(0, r.length() - 1);
        return r.length() == 0 ? "未命名" : r;
    }

    private String fmt(long t) {
        if (t <= 0) return "";
        long ms = t < 100000000000L ? t * 1000L : t;
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date(ms));
    }

    private String tag(String xml, String t) {
        String value = rawTag(xml, t);
        // 只解码显示字段，保留引用子树、链接和结构字段的原始内容。
        switch (t) {
            case "title": case "des": case "sourcedisplayname": case "fileext":
            case "sendertitle": case "receivertitle": case "feedesc": case "pay_memo":
            case "replacemsg":
                return bodyText(value);
            default:
                return value;
        }
    }

    private String rawTag(String xml, String t) {
        try {
            int i = xml.indexOf("<" + t + ">");
            if (i < 0) return "";
            int j = xml.indexOf("</" + t + ">", i);
            if (j < 0) return "";
            return xml.substring(i + t.length() + 2, j).replace("<![CDATA[", "").replace("]]>", "").trim();
        } catch (Throwable e) {
            return "";
        }
    }

    private String attr(String xml, String key) {
        try {
            Matcher m = Pattern.compile(key + "\\s*=\\s*\"([^\"]*)\"").matcher(xml);
            if (m.find()) return bodyText(m.group(1));
        } catch (Throwable ignored) {
        }
        return "";
    }

    private static void safeClose(BufferedWriter w) {
        try {
            if (w != null) w.close();
        } catch (Throwable ignored) {
        }
    }

    private static void cleanDir(File dir) {
        if (dir == null || !dir.exists()) return;
        File[] ls = dir.listFiles();
        if (ls != null) {
            for (File f : ls) {
                if (f.isDirectory()) cleanDir(f);
                else f.delete();
            }
        }
        dir.delete();
    }

    private static boolean isNotEmpty(String s) {
        return s != null && s.trim().length() > 0;
    }

    private String esc(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private String jsonEsc(String s) {
        if (s == null) return "";
        StringBuilder out = null;
        int start = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 0x20 && c != '"' && c != '\\') continue;
            if (out == null) out = new StringBuilder(s.length() + 8);
            out.append(s, start, i);
            switch (c) {
                case '"': case '\\': out.append('\\').append(c); break;
                case '\n': out.append("\\n"); break;
                case '\r': out.append("\\r"); break;
                case '\t': out.append("\\t"); break;
                case '\b': out.append("\\b"); break;
                case '\f': out.append("\\f"); break;
                default: out.append("\\u00").append(Character.forDigit(c >> 4, 16))
                        .append(Character.forDigit(c & 15, 16));
            }
            start = i + 1;
        }
        return out == null ? s : out.append(s, start, s.length()).toString();
    }

    private void say(String s) {
        if (log != null) log.append(s).append('\n');
    }
}
