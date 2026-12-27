package com.meetmind.meetmind_backend.recording;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Reads audio container headers so the processing pipeline can report measured values.
 *
 * <p>Only metadata that can be read without an audio decoder is extracted. Anything the inspector
 * does not understand is reported as {@code unknown} instead of being guessed, so callers can tell
 * the difference between a measured value and a default.
 */
public final class AudioFileInspector {

    /** Values measured from the container; {@code null} means "could not be determined". */
    public record AudioInfo(
            String format,
            String codec,
            Integer sampleRate,
            Integer channels,
            Long bitRate,
            Long durationMs,
            long sizeBytes
    ) {}

    private static final int SCAN_BYTES = 256 * 1024;

    private AudioFileInspector() {}

    public static AudioInfo inspect(Path file) throws IOException {
        long size = Files.size(file);
        if (size == 0) {
            throw new IOException("Audio file is empty: " + file);
        }

        byte[] head = readRange(file, 0, (int) Math.min(size, SCAN_BYTES));
        if (head.length >= 12 && ascii(head, 0, 4).equals("RIFF") && ascii(head, 8, 4).equals("WAVE")) {
            return inspectWav(head, size);
        }
        if (head.length >= 12 && ascii(head, 4, 4).equals("ftyp")) {
            return inspectMp4(file, head, size);
        }
        return new AudioInfo(extensionOf(file), "unknown", null, null, null, null, size);
    }

    // --- WAV -------------------------------------------------------------------------------

    private static AudioInfo inspectWav(byte[] head, long size) {
        ByteBuffer buf = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN);

        Integer sampleRate = null;
        Integer channels = null;
        Integer blockAlign = null;
        String codec = "unknown";

        int pos = 12;
        long dataBytes = -1;
        while (pos + 8 <= head.length) {
            String chunkId = ascii(head, pos, 4);
            long chunkSize = buf.getInt(pos + 4) & 0xFFFFFFFFL;

            if ("fmt ".equals(chunkId) && pos + 8 + 16 <= head.length) {
                int audioFormat = buf.getShort(pos + 8) & 0xFFFF;
                channels = buf.getShort(pos + 10) & 0xFFFF;
                sampleRate = buf.getInt(pos + 12);
                blockAlign = buf.getShort(pos + 20) & 0xFFFF;
                codec = switch (audioFormat) {
                    case 1 -> "pcm";
                    case 3 -> "pcm_float";
                    case 6 -> "alaw";
                    case 7 -> "mulaw";
                    case 0x55 -> "mp3";
                    default -> "unknown";
                };
            } else if ("data".equals(chunkId)) {
                dataBytes = chunkSize > 0 ? chunkSize : size - (pos + 8L);
                break;
            }

            long next = pos + 8L + chunkSize + (chunkSize % 2);
            if (next <= pos || next >= head.length) {
                break;
            }
            pos = (int) next;
        }

        Long durationMs = null;
        Long bitRate = null;
        if (dataBytes > 0 && sampleRate != null && sampleRate > 0 && blockAlign != null && blockAlign > 0) {
            long frames = dataBytes / blockAlign;
            durationMs = Math.round(frames * 1000.0 / sampleRate);
            bitRate = Math.round(dataBytes * 8.0 * 1000.0 / Math.max(1, durationMs));
        }

        return new AudioInfo("wav", codec, sampleRate, channels, bitRate, durationMs, size);
    }

    // --- MP4 / M4A ------------------------------------------------------------------------

    private static AudioInfo inspectMp4(Path file, byte[] head, long size) throws IOException {
        String brand = head.length >= 12 ? ascii(head, 8, 4).trim() : "";

        byte[] mvhdSource = head;
        int mvhd = indexOf(head, "mvhd");
        if (mvhd < 0 && size > head.length) {
            // A non-faststart file keeps "moov" at the end.
            int tailLen = (int) Math.min(size, SCAN_BYTES);
            byte[] tail = readRange(file, size - tailLen, tailLen);
            int tailIdx = indexOf(tail, "mvhd");
            if (tailIdx >= 0) {
                mvhdSource = tail;
                mvhd = tailIdx;
            }
        }

        Long durationMs = null;
        if (mvhd >= 0 && mvhd + 24 <= mvhdSource.length) {
            ByteBuffer buf = ByteBuffer.wrap(mvhdSource).order(ByteOrder.BIG_ENDIAN);
            int version = mvhdSource[mvhd + 4] & 0xFF;
            long timescale;
            long duration;
            if (version == 1 && mvhd + 36 <= mvhdSource.length) {
                timescale = buf.getInt(mvhd + 24) & 0xFFFFFFFFL;
                duration = buf.getLong(mvhd + 28);
            } else {
                timescale = buf.getInt(mvhd + 16) & 0xFFFFFFFFL;
                duration = buf.getInt(mvhd + 20) & 0xFFFFFFFFL;
            }
            if (timescale > 0 && duration > 0) {
                durationMs = Math.round(duration * 1000.0 / timescale);
            }
        }

        Long bitRate = (durationMs != null && durationMs > 0)
                ? Math.round(size * 8.0 * 1000.0 / durationMs)
                : null;

        // "M4A " is the MPEG-4 Audio brand, which implies AAC. A generic mp4 container carries
        // video as well, so its audio codec cannot be named without decoding it.
        String codec = "M4A".equalsIgnoreCase(brand) ? "aac" : "unknown";
        String format = brand.isEmpty() ? "mp4" : brand.toLowerCase();

        return new AudioInfo(format, codec, null, null, bitRate, durationMs, size);
    }

    // --- helpers ---------------------------------------------------------------------------

    private static byte[] readRange(Path file, long offset, int length) throws IOException {
        byte[] buffer = new byte[length];
        try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "r")) {
            raf.seek(offset);
            int read = 0;
            while (read < length) {
                int n = raf.read(buffer, read, length - read);
                if (n < 0) break;
                read += n;
            }
            if (read < length) {
                byte[] trimmed = new byte[read];
                System.arraycopy(buffer, 0, trimmed, 0, read);
                return trimmed;
            }
        }
        return buffer;
    }

    private static String ascii(byte[] buf, int offset, int length) {
        if (offset < 0 || offset + length > buf.length) return "";
        return new String(buf, offset, length, StandardCharsets.ISO_8859_1);
    }

    private static int indexOf(byte[] buf, String type) {
        byte[] needle = type.getBytes(StandardCharsets.ISO_8859_1);
        outer:
        for (int i = 0; i + needle.length <= buf.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (buf[i + j] != needle[j]) continue outer;
            }
            return i;
        }
        return -1;
    }

    private static String extensionOf(Path file) {
        String name = file.getFileName().toString();
        int dot = name.lastIndexOf('.');
        return dot > 0 && dot < name.length() - 1
                ? name.substring(dot + 1).toLowerCase()
                : "unknown";
    }
}
