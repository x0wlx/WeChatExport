package io.github.x0wlx.wxexport;

import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;

import java.io.File;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;

/**
 * 微信安卓端聊天语音是 AMR-NB（文件头 #!AMR）。
 * 用系统 MediaCodec 解成 16bit PCM，再包成 WAV，任何播放器都能放，也方便转文字。
 */
public class Amr {

    public static boolean toWav(File amr, File wav) {
        MediaExtractor ex = new MediaExtractor();
        MediaCodec dec = null;
        FileOutputStream out = null;
        try {
            ex.setDataSource(amr.getAbsolutePath());
            int track = -1;
            MediaFormat fmt = null;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat f = ex.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) {
                    track = i;
                    fmt = f;
                    break;
                }
            }
            if (track < 0) return false;
            ex.selectTrack(track);
            int rate = fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE) ? fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) : 8000;
            int ch = fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT) ? fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 1;

            dec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME));
            dec.configure(fmt, null, null, 0);
            dec.start();

            out = new FileOutputStream(wav);
            writeWavHeader(out, rate, ch, 0);

            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inDone = false, outDone = false;
            long total = 0;
            while (!outDone) {
                if (!inDone) {
                    int inIdx = dec.dequeueInputBuffer(10000);
                    if (inIdx >= 0) {
                        ByteBuffer buf = dec.getInputBuffer(inIdx);
                        int size = ex.readSampleData(buf, 0);
                        if (size < 0) {
                            dec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inDone = true;
                        } else {
                            dec.queueInputBuffer(inIdx, 0, size, ex.getSampleTime(), 0);
                            ex.advance();
                        }
                    }
                }
                int outIdx = dec.dequeueOutputBuffer(info, 10000);
                if (outIdx >= 0) {
                    ByteBuffer buf = dec.getOutputBuffer(outIdx);
                    if (info.size > 0 && buf != null) {
                        byte[] b = new byte[info.size];
                        buf.get(b);
                        out.write(b);
                        total += info.size;
                    }
                    dec.releaseOutputBuffer(outIdx, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outDone = true;
                } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat of = dec.getOutputFormat();
                    rate = of.containsKey(MediaFormat.KEY_SAMPLE_RATE) ? of.getInteger(MediaFormat.KEY_SAMPLE_RATE) : rate;
                    ch = of.containsKey(MediaFormat.KEY_CHANNEL_COUNT) ? of.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : ch;
                } else if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER && inDone) {
                    break;
                }
            }
            out.close();
            out = null;
            patchWavHeader(wav, rate, ch, total);
            return true;
        } catch (Throwable e) {
            return false;
        } finally {
            try {
                if (out != null) out.close();
            } catch (Throwable ignored) {
            }
            try {
                if (dec != null) dec.stop();
            } catch (Throwable ignored) {
            }
            try {
                if (dec != null) dec.release();
            } catch (Throwable ignored) {
            }
            try {
                ex.release();
            } catch (Throwable ignored) {
            }
        }
    }

    private static void writeWavHeader(FileOutputStream out, int rate, int ch, long dataLen) throws Exception {
        out.write(header(rate, ch, dataLen));
    }

    private static void patchWavHeader(File wav, int rate, int ch, long dataLen) {
        try {
            RandomAccessFile r = new RandomAccessFile(wav, "rw");
            r.seek(0);
            r.write(header(rate, ch, dataLen));
            r.close();
        } catch (Throwable ignored) {
        }
    }

    private static byte[] header(int rate, int ch, long dataLen) {
        int byteRate = rate * ch * 2;
        ByteBuffer b = ByteBuffer.allocate(44);
        b.put("RIFF".getBytes());
        b.putInt((int) (36 + dataLen));
        b.put("WAVEfmt ".getBytes());
        b.putInt(16);
        b.putShort((short) 1);
        b.putShort((short) ch);
        b.putInt(rate);
        b.putInt(byteRate);
        b.putShort((short) (ch * 2));
        b.putShort((short) 16);
        b.put("data".getBytes());
        b.putInt((int) dataLen);
        return b.array();
    }
}
