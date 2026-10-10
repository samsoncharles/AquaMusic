package com.aquamusic.app;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * High-performance timestamp parser and live locator for synchronized LRC lyrics.
 * Supports standard formats: [mm:ss.xx] and [mm:ss.xxx], including multiple timestamps per line.
 */
public class LyricsSyncEngine {

    public static class LyricLine {
        public final long timeMs;
        public final String text;

        public LyricLine(long timeMs, String text) {
            this.timeMs = timeMs;
            this.text = text;
        }
    }

    private final List<LyricLine> lines = new ArrayList<>();
    private static final Pattern TIMESTAMP_PATTERN = Pattern.compile("\\[(\\d{1,2}):(\\d{2})(?:\\.(\\d{1,3}))?\\]");

    public LyricsSyncEngine() {}

    public synchronized void loadLrc(String lrcText) {
        lines.clear();
        if (lrcText == null || lrcText.trim().isEmpty()) {
            return;
        }

        String[] rawLines = lrcText.split("\\r?\\n");
        for (String raw : rawLines) {
            if (raw.trim().isEmpty()) continue;

            Matcher matcher = TIMESTAMP_PATTERN.matcher(raw);
            List<Long> timestamps = new ArrayList<>();
            int lastMatchEnd = 0;

            while (matcher.find()) {
                try {
                    long minutes = Long.parseLong(matcher.group(1));
                    long seconds = Long.parseLong(matcher.group(2));
                    long millis = 0;
                    String msStr = matcher.group(3);
                    if (msStr != null) {
                        if (msStr.length() == 1) millis = Long.parseLong(msStr) * 100;
                        else if (msStr.length() == 2) millis = Long.parseLong(msStr) * 10;
                        else if (msStr.length() >= 3) millis = Long.parseLong(msStr.substring(0, 3));
                    }
                    long totalMs = (minutes * 60 * 1000) + (seconds * 1000) + millis;
                    timestamps.add(totalMs);
                    lastMatchEnd = matcher.end();
                } catch (Exception ignored) {}
            }

            if (!timestamps.isEmpty()) {
                String lyricContent = raw.substring(lastMatchEnd).trim();
                for (Long time : timestamps) {
                    lines.add(new LyricLine(time, lyricContent));
                }
            }
        }

        if (lines.isEmpty()) {
            // Unsynchronized / plain-text lyrics fallback
            for (String raw : rawLines) {
                String trimmed = raw.trim();
                if (!trimmed.isEmpty()) {
                    lines.add(new LyricLine(-1, trimmed));
                }
            }
            return;
        }

        // Sort chronologically
        for (int i = 0; i < lines.size() - 1; i++) {
            for (int j = i + 1; j < lines.size(); j++) {
                if (lines.get(i).timeMs > lines.get(j).timeMs) {
                    LyricLine tmp = lines.get(i);
                    lines.set(i, lines.get(j));
                    lines.set(j, tmp);
                }
            }
        }
    }

    public synchronized List<LyricLine> getLines() {
        return new ArrayList<>(lines);
    }

    public synchronized int getActiveLineIndex(long positionMs) {
        if (lines.isEmpty()) return -1;
        int activeIdx = -1;
        for (int i = 0; i < lines.size(); i++) {
            if (positionMs >= lines.get(i).timeMs) {
                activeIdx = i;
            } else {
                break;
            }
        }
        return activeIdx;
    }

    public synchronized String getActiveLineText(long positionMs) {
        int idx = getActiveLineIndex(positionMs);
        if (idx >= 0 && idx < lines.size()) {
            return lines.get(idx).text;
        }
        return "";
    }

    public static String formatDuration(long millis) {
        long totalSeconds = millis / 1000;
        long minutes = totalSeconds / 60;
        long seconds = totalSeconds % 60;
        return String.format("%02d:%02d", minutes, seconds);
    }
}
