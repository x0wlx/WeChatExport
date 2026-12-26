package io.github.x0wlx.wxexport;

import android.content.Context;

import java.io.BufferedOutputStream;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStreamWriter;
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

/**
 * 微信 8.0.81 纯文字 + 语音转文字全量导出器：
 *   - 支持按天精度自定义起止时间段 [startMs, endMs]（0 表示不限）；
 *   - 支持按选定联系人/群聊过滤导出（filterTalkers 为空时导出全部会话）；
 *   - 分页流式查询（每次 2000 条，避开大 BLOB），同时提取 VoiceTransText 与 message.transContent。
 */
public class Exporter {

    private static final int PAGE_SIZE = 2000;

    private final Context ctx;
    private final Db db;
    private final File userDir;
    private final StringBuilder log;
    private final Runnable flushLogCb;

    private File workDir;
    private ZipOutputStream zos;
    private final Set<String> usedSafeNames = new HashSet<String>();
    private final Map<String, String> displayName = new HashMap<String, String>();
    private final Map<String, String> voiceText = new HashMap<String, String>();
    private final Map<String, Integer> voiceLenMs = new HashMap<String, Integer>();

    private int msgTotal = 0, voiceTotal = 0, voiceTextHit = 0, chatTotal = 0;
    private boolean emptyResult = false;
    private String publishedLocation = "";

    private final long startMs;
    private final long endMs;
    private final Set<String> selectedTalkers;
    private final Asr asr;
    private final Map<String, String> asrText = new HashMap<String, String>();
    private final Map<String, File> resolveCache = new HashMap<String, File>();

    public Exporter(Context ctx, Db db, File userDir, StringBuilder log,
                    long startMs, long endMs, Asr asr,
                    List<String> filterTalkers, Runnable flushLogCb) {
        this.ctx = ctx;
        this.db = db;
        this.userDir = userDir;
        this.log = log;
        this.startMs = startMs > 0 ? startMs : 0L;
        this.endMs = endMs > 0 ? endMs : 0L;
        this.asr = asr;
        this.flushLogCb = flushLogCb;
        if (filterTalkers != null && !filterTalkers.isEmpty()) {
            this.selectedTalkers = new HashSet<String>(filterTalkers);
        } else {
            this.selectedTalkers = null;
        }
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

    public File exportAll() throws Exception {
        String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        File root = Runner.rootDir(ctx);
        workDir = new File(root, ts);
        if (!workDir.exists() && !workDir.mkdirs()) {
            workDir = new File(root, "run");
            workDir.mkdirs();
        }
        String scopeTag = selectedTalkers == null ? "全部" : ("选定" + selectedTalkers.size() + "人");
        String rangeLabel = formatRangeLabel(startMs, endMs);
        File zipFile = new File(root, "微信记录_纯文字_" + scopeTag + rangeFileTag() + "_" + ts + ".zip");

        displayName.putAll(loadContactsMap(db));
        harvestVoiceText();
        loadVoiceLengths();

        boolean hasTransCol = hasColumn("message", "transContent");
        boolean hasImgCol = hasColumn("message", "imgPath");
        boolean hasSvrCol = hasColumn("message", "msgSvrId");
        say("导出配置: 纯文字+语音转文字 | 对象: " + scopeTag + " | 时间: " + rangeLabel
                + " | 联系人: " + displayName.size() + " | 语音转文字索引: " + voiceText.size());

        List<String> talkers = listTalkers();
        say("符合条件的会话数: " + talkers.size());
        if (talkers.isEmpty()) {
            emptyResult = true;
            cleanDir(workDir);
            return null;
        }

        zos = new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(zipFile)));
        try {
            StringBuilder index = new StringBuilder();
            index.append(head("微信聊天记录（" + scopeTag + " · " + rangeLabel + "）"));
            index.append("<div class='list'>");

            int done = 0;
            for (String talker : talkers) {
                String name = nameOf(talker);
                String safe = uniqueSafeName(name, talker);
                try {
                    int count = exportChat(talker, name, safe, hasImgCol, hasSvrCol, hasTransCol);
                    if (count > 0) {
                        chatTotal++;
                        index.append("<div class='item'><a href='").append(esc(safe))
                                .append(".html'>").append(esc(name))
                                .append("</a> <span class='cnt'>(").append(count).append(" 条)</span></div>");
                    }
                } catch (Throwable e) {
                    say("导出会话失败 " + talker + " : " + e);
                }
                done++;
                try {
                    Status.progress(done, talkers.size(),
                            "正在导出 " + done + "/" + talkers.size() + "：" + name
                                    + "（消息 " + msgTotal + "，语音转文字 " + voiceTextHit + "/" + voiceTotal + "）");
                } catch (Throwable ignored) {
                }
                if (done % 20 == 0 && flushLogCb != null) {
                    try {
                        flushLogCb.run();
                    } catch (Throwable ignored) {
                    }
                }
            }
            index.append("</div><p class='sum'>时间范围：").append(esc(rangeLabel))
                    .append(" · 共 ").append(chatTotal).append(" 个会话，")
                    .append(msgTotal).append(" 条消息，")
                    .append(voiceTotal).append(" 条语音（其中 ").append(voiceTextHit).append(" 条含转文字）")
                    .append("</p></body></html>");
            putEntry("微信记录/index.html", index.toString().getBytes("UTF-8"));
            putEntry("微信记录/语音转文字.txt", voiceTextDump().getBytes("UTF-8"));
            say("统计: 会话 " + chatTotal + " | 消息 " + msgTotal + " | 语音 " + voiceTotal + " (含转文字 " + voiceTextHit + ")");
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

    private void harvestVoiceText() {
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
                int cnt = 0;
                try {
                    while (r.next()) {
                        String txt = firstOf(r, new String[]{"content", "text", "transText", "result", "voiceText"});
                        if (!isNotEmpty(txt)) continue;
                        String clean = txt.trim();
                        for (String idCol : new String[]{"msgId", "cmsgId", "msgSvrId", "msg_id", "svrId", "fileName"}) {
                            if (r.has(idCol)) {
                                String k = r.str(idCol);
                                if (isNotEmpty(k)) voiceText.put(k.trim(), clean);
                            }
                        }
                        cnt++;
                    }
                } finally {
                    r.close();
                }
                say("已读取语音转文字表 " + t + "（" + cnt + " 条）");
            }
        } catch (Throwable e) {
            say("读取语音转文字表失败: " + e);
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

    private int exportChat(String talker, String name, String safe,
                           boolean hasImgCol, boolean hasSvrCol, boolean hasTransCol) throws Exception {
        File fHtml = new File(workDir, safe + ".html");
        File fTxt = new File(workDir, safe + ".txt");
        File fJson = new File(workDir, safe + ".json");

        BufferedWriter wHtml = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(fHtml), "UTF-8"), 32 * 1024);
        BufferedWriter wTxt = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(fTxt), "UTF-8"), 32 * 1024);
        BufferedWriter wJson = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(fJson), "UTF-8"), 32 * 1024);

        boolean isGroup = talker != null && talker.endsWith("@chatroom");
        boolean first = true;
        int n = 0;

        String cols = "msgId, createTime, type, isSend, content"
                + (hasImgCol ? ", imgPath" : "")
                + (hasSvrCol ? ", msgSvrId" : "")
                + (hasTransCol ? ", transContent" : "");
        String timeFilter = buildTimeWhere(true);

        try {
            wHtml.write(head(name));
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
                        n++;
                        msgTotal++;

                        String plainText = plain(type, content, imgPath, svrId, msgId, transCol, safe, time);
                        String cls = isSend == 1 ? "me" : "other";

                        wHtml.write("<div class='row ");
                        wHtml.write(cls);
                        wHtml.write("'><div class='meta'>");
                        wHtml.write(esc(who));
                        wHtml.write(" · ");
                        wHtml.write(time);
                        wHtml.write("</div><div class='bubble'>");
                        wHtml.write(esc(plainText).replace("\n", "<br>"));
                        wHtml.write("</div></div>\n");

                        wTxt.write("[");
                        wTxt.write(time);
                        wTxt.write("] ");
                        wTxt.write(who);
                        wTxt.write(": ");
                        wTxt.write(plainText);
                        wTxt.write('\n');

                        if (!first) wJson.write(',');
                        first = false;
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

            wHtml.write("</body></html>");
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

        putFileEntry("微信记录/" + safe + ".html", fHtml);
        putFileEntry("微信记录/" + safe + ".txt", fTxt);
        putFileEntry("微信记录/json/" + safe + ".json", fJson);
        fHtml.delete();
        fTxt.delete();
        fJson.delete();
        return n;
    }

    private String lookupVoiceText(String msgId, String svrId, String imgPath, String transCol) {
        String t = null;
        if (isNotEmpty(msgId)) t = voiceText.get(msgId.trim());
        if (t == null && isNotEmpty(imgPath)) t = voiceText.get(imgPath.trim());
        if (t == null && isNotEmpty(svrId)) t = voiceText.get(svrId.trim());
        if (t == null && isNotEmpty(transCol)) t = transCol.trim();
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

    private String plain(int type, String content, String imgPath, String svrId, String msgId,
                         String transCol, String safe, String time) {
        if (type == 34) {
            voiceTotal++;
            String vt = lookupVoiceText(msgId, svrId, imgPath, transCol);
            if (vt == null && asr != null && asr.enabled()) {
                File src = resolveVoice(imgPath);
                if (src != null && src.exists() && !isSilkHeader(src)) {
                    File wav = new File(workDir, "asr_" + voiceTotal + ".wav");
                    if (Amr.toWav(src, wav)) {
                        String r = asr.transcribe(wav);
                        if (isNotEmpty(r)) {
                            vt = r.trim();
                            asrText.put(safe + "_" + time + "_" + voiceTotal, vt);
                        }
                        wav.delete();
                    }
                }
            }
            int sec = lookupVoiceSeconds(msgId, imgPath, content);
            String dur = sec > 0 ? (" " + sec + "秒") : "";
            if (isNotEmpty(vt)) {
                voiceTextHit++;
                return "[语音" + dur + "] " + vt;
            }
            return "[语音" + dur + " (微信内未转文字)]";
        }
        if (content == null) content = "";
        switch (type) {
            case 1:
                return content;
            case 3:
                return "[图片]";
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
                return parseAppMsg(type, content);
        }
        String trimmed = content.trim();
        if (trimmed.startsWith("<?xml") || trimmed.startsWith("<msg") || trimmed.startsWith("<sysmsg")) {
            String parsed = parseAppMsg(type, trimmed);
            if (isNotEmpty(parsed)) return parsed;
        }
        return content;
    }

    private String parseAppMsg(int type, String xml) {
        if (xml == null || xml.length() == 0) return "[" + type + "]";
        if (type == 419430449) {
            String fee = tag(xml, "feedesc");
            String memo = tag(xml, "pay_memo");
            return "[转账" + (isNotEmpty(fee) ? (" " + fee) : "") + (isNotEmpty(memo) ? (" · " + memo) : "") + "]";
        }
        if (type == 436207665) {
            String wish = tag(xml, "sendertitle");
            return "[红包" + (isNotEmpty(wish) ? (" " + wish) : "") + "]";
        }
        if (type == 822083633 || xml.contains("<refermsg>")) {
            String reply = tagBefore(xml, "title", "<refermsg>");
            String refUser = tagInside(xml, "refermsg", "displayname");
            String refContent = tagInside(xml, "refermsg", "content");
            if (refContent.startsWith("<") && refContent.contains("<title>")) {
                refContent = tag(refContent, "title");
            }
            StringBuilder sb = new StringBuilder();
            if (isNotEmpty(reply)) sb.append(reply);
            if (isNotEmpty(refContent)) {
                if (sb.length() > 0) sb.append(" ");
                sb.append("[引用");
                if (isNotEmpty(refUser)) sb.append(" ").append(refUser);
                sb.append(": ").append(refContent.length() > 120 ? refContent.substring(0, 120) + "…" : refContent).append("]");
            }
            if (sb.length() > 0) return sb.toString();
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
        if (isNotEmpty(sys) && !sys.startsWith("<")) return sys;
        return "[消息类型:" + type + "]";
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
            if (isNotEmpty(r)) return r.replaceAll("<[^>]+>", "").trim();
        }
        return t.replaceAll("<[^>]+>", "").trim();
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

    private String voiceTextDump() {
        StringBuilder sb = new StringBuilder();
        if (!asrText.isEmpty()) {
            sb.append("【本次在线转写】\n");
            for (Map.Entry<String, String> e : asrText.entrySet()) {
                sb.append(e.getKey()).append("\t").append(e.getValue()).append('\n');
            }
            sb.append('\n');
        }
        sb.append("微信语音转文字结果（来自 VoiceTransText 表，共 ").append(voiceText.size()).append(" 条索引）\n\n");
        if (voiceText.isEmpty()) {
            sb.append("数据库里暂未发现已转文字的语音。\n");
            sb.append("提示：微信只会在你对语音点过「转文字」后落库；如需批量自动转写，可在 config.txt 配置 asr_url。\n");
        } else {
            Set<String> seen = new HashSet<String>();
            for (Map.Entry<String, String> e : voiceText.entrySet()) {
                String line = e.getValue();
                if (seen.add(e.getKey() + "|" + line)) {
                    sb.append(e.getKey()).append("\t").append(line).append('\n');
                }
            }
        }
        return sb.toString();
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

    private String uniqueSafeName(String name, String talker) {
        String base = safeName(name) + "_" + safeName(talker);
        if (base.length() > 72) base = base.substring(0, 72);
        String cand = base;
        int idx = 2;
        while (!usedSafeNames.add(cand)) {
            cand = base + "_" + idx;
            idx++;
        }
        return cand;
    }

    private String head(String title) {
        return "<!doctype html><html><head><meta charset='utf-8'>"
                + "<meta name='viewport' content='width=device-width,initial-scale=1'>"
                + "<title>" + esc(title) + "</title><style>"
                + "body{font-family:-apple-system,'PingFang SC',sans-serif;background:#ededed;margin:0;padding:12px}"
                + ".row{margin:10px 0;display:flex;flex-direction:column}"
                + ".row.me{align-items:flex-end}.row.other{align-items:flex-start}"
                + ".meta{font-size:12px;color:#999;margin-bottom:3px}"
                + ".bubble{max-width:78%;background:#fff;border-radius:8px;padding:9px 12px;font-size:15px;line-height:1.45;word-break:break-word}"
                + ".row.me .bubble{background:#95ec69}"
                + ".list{background:#fff;border-radius:8px;padding:6px 12px}"
                + ".item{padding:10px 0;border-bottom:1px solid #f0f0f0;font-size:15px}"
                + ".item:last-child{border-bottom:none}"
                + ".cnt{color:#888;font-size:13px}"
                + ".sum{color:#666;font-size:13px;margin-top:18px}"
                + "a{color:#576b95;text-decoration:none}"
                + "</style></head><body><h3>" + esc(title) + "</h3>";
    }

    private String nameOf(String talker) {
        return resolveDisplayName(displayName, talker);
    }

    private String safeName(String s) {
        if (s == null) return "x";
        String r = s.replaceAll("[\\\\/:*?\"<>|\\s]", "_");
        return r.length() == 0 ? "x" : r;
    }

    private String fmt(long t) {
        if (t <= 0) return "";
        long ms = t < 100000000000L ? t * 1000L : t;
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date(ms));
    }

    private String tag(String xml, String t) {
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

    private String tagBefore(String xml, String t, String stopMarker) {
        int cut = xml.indexOf(stopMarker);
        String sub = cut > 0 ? xml.substring(0, cut) : xml;
        return tag(sub, t);
    }

    private String tagInside(String xml, String parent, String child) {
        String body = tag(xml, parent);
        if (body.length() == 0) return "";
        return tag(body, child);
    }

    private String attr(String xml, String key) {
        try {
            Matcher m = Pattern.compile(key + "\\s*=\\s*\"([^\"]*)\"").matcher(xml);
            if (m.find()) return m.group(1);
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
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "");
    }

    private void say(String s) {
        if (log != null) log.append(s).append('\n');
    }
}
