package io.github.x0wlx.wxexport;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 可选：把导出的语音丢给任意 ASR 接口转文字。
 * 配置里填 asr_url / asr_key 才启用；不填就只导出语音本身。
 *
 * 支持的接口形态：
 *   - 标准 multipart 上传（字段名 audio，文件名带 .wav），返回 JSON 里的 "text" 字段或纯文本
 *   - 需要鉴权时，key 会同时放进 Authorization: Bearer <key> 和表单字段 key
 */
public class Asr {

    private final String url;
    private final String key;
    private static final Pattern TEXT_FIELD = Pattern.compile("\"text\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");

    public Asr(String url, String key) {
        this.url = url;
        this.key = key == null ? "" : key;
    }

    public boolean enabled() {
        return url != null && url.startsWith("http");
    }

    public String transcribe(File wav) {
        HttpURLConnection conn = null;
        try {
            String boundary = "----zaka" + System.currentTimeMillis();
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(60000);
            conn.setDoOutput(true);
            conn.setRequestMethod("POST");
            conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);
            if (key.length() > 0) conn.setRequestProperty("Authorization", "Bearer " + key);

            DataOutputStream out = new DataOutputStream(conn.getOutputStream());
            if (key.length() > 0) {
                out.writeBytes("--" + boundary + "\r\nContent-Disposition: form-data; name=\"key\"\r\n\r\n" + key + "\r\n");
            }
            out.writeBytes("--" + boundary + "\r\nContent-Disposition: form-data; name=\"audio\"; filename=\"" + wav.getName() + "\"\r\n");
            out.writeBytes("Content-Type: audio/wav\r\n\r\n");
            InputStream in = new BufferedInputStream(new FileInputStream(wav));
            byte[] buf = new byte[32 * 1024];
            int r;
            while ((r = in.read(buf)) > 0) out.write(buf, 0, r);
            in.close();
            out.writeBytes("\r\n--" + boundary + "--\r\n");
            out.flush();
            out.close();

            int code = conn.getResponseCode();
            InputStream resp = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            if (resp == null) return null;
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            int c;
            while ((c = resp.read()) >= 0) bos.write(c);
            resp.close();
            String body = new String(bos.toByteArray(), "UTF-8");
            if (code >= 400) return null;
            Matcher m = TEXT_FIELD.matcher(body);
            if (m.find()) return m.group(1).replace("\\\"", "\"").replace("\\n", " ");
            body = body.trim();
            if (body.length() > 0 && body.length() < 2000 && !body.startsWith("{") && !body.startsWith("[")) return body;
            return null;
        } catch (Throwable e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}
