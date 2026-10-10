package com.aquamusic.app;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

/**
 * High-performance offline-first and online lyrics fetcher.
 * Mirrors the desktop/deb AquaMusic LRCLIB synchronization engine:
 * 1. Checks companion .lrc file next to local audio file
 * 2. Checks internal persistent cache (<filesDir>/lyrics/<track_id>.lrc)
 * 3. Online fetch via LRCLIB REST API (https://lrclib.net/api/search?q=...)
 * 4. Automatically caches retrieved synchronized LRC lyrics to disk for offline playback
 */
public class LyricsFetcher {
    private static final String TAG = "LyricsFetcher";
    private static final ExecutorService executor = Executors.newFixedThreadPool(2);
    private static final Handler mainHandler = new Handler(Looper.getMainLooper());

    private static final Pattern CLEAN_PATTERN = Pattern.compile(
        "\\(Official.*?\\)|\\[Official.*?\\]|\\(Music Video\\)|\\(Audio\\)|\\[Audio\\]|\\(Visualizer\\)|\\(Lyric Video\\)|ft\\..*|feat\\..*",
        Pattern.CASE_INSENSITIVE
    );

    public interface Callback {
        void onLyricsFetched(String lrcContent, boolean isSynced);
    }

    public static void fetch(Context context, MusicTrack track, Callback callback) {
        if (track == null) {
            if (callback != null) callback.onLyricsFetched(null, false);
            return;
        }

        // If track already has valid LRC with timestamps, use it immediately
        if (track.lrcLyrics != null && !track.lrcLyrics.trim().isEmpty() && track.lrcLyrics.contains("[")) {
            if (callback != null) callback.onLyricsFetched(track.lrcLyrics, true);
            return;
        }

        Context appContext = (context != null) ? context.getApplicationContext() : null;
        executor.execute(new FetchRunnable(appContext, track, callback));
    }

    public static String fetchSynchronous(Context context, String trackId, String title, String artist, String dataPath) {
        // 1. Companion .lrc file next to audio file
        if (dataPath != null && !dataPath.isEmpty()) {
            try {
                int dotIdx = dataPath.lastIndexOf('.');
                if (dotIdx > 0) {
                    String lrcPath = dataPath.substring(0, dotIdx) + ".lrc";
                    File f = new File(lrcPath);
                    if (f.exists() && f.canRead()) {
                        String content = readFileToString(f);
                        if (!content.trim().isEmpty()) return content;
                    }
                }
            } catch (Exception ignored) {}
        }

        // 2. Cache directory
        if (context != null && trackId != null && !trackId.isEmpty()) {
            try {
                File cacheDir = new File(context.getFilesDir(), "lyrics");
                File cacheFile = new File(cacheDir, trackId + ".lrc");
                if (cacheFile.exists() && cacheFile.canRead()) {
                    String content = readFileToString(cacheFile);
                    if (!content.trim().isEmpty()) return content;
                }
            } catch (Exception ignored) {}
        }

        // 3. Online fetch from LRCLIB
        String onlineLrc = queryLrcLib(title, artist);
        if (onlineLrc != null && !onlineLrc.trim().isEmpty()) {
            // Cache to disk
            if (context != null && trackId != null && !trackId.isEmpty()) {
                saveToCache(context, trackId, onlineLrc);
            }
            if (dataPath != null && !dataPath.isEmpty()) {
                try {
                    int dotIdx = dataPath.lastIndexOf('.');
                    if (dotIdx > 0) {
                        File companion = new File(dataPath.substring(0, dotIdx) + ".lrc");
                        saveStringToFile(companion, onlineLrc);
                    }
                } catch (Exception ignored) {}
            }
            return onlineLrc;
        }

        return null;
    }

    private static class FetchRunnable implements Runnable {
        private final Context context;
        private final MusicTrack track;
        private final Callback callback;

        public FetchRunnable(Context context, MusicTrack track, Callback callback) {
            this.context = context;
            this.track = track;
            this.callback = callback;
        }

        @Override
        public void run() {
            String lrc = null;

            // 1. Companion .lrc file next to local file
            if (track.audioUrl != null && (track.audioUrl.startsWith("/") || track.audioUrl.startsWith("file://"))) {
                String path = track.audioUrl.startsWith("file://") ? track.audioUrl.substring(7) : track.audioUrl;
                try {
                    int dot = path.lastIndexOf('.');
                    if (dot > 0) {
                        File lrcFile = new File(path.substring(0, dot) + ".lrc");
                        if (lrcFile.exists() && lrcFile.canRead()) {
                            lrc = readFileToString(lrcFile);
                        }
                    }
                } catch (Exception ignored) {}
            }

            // 2. Check cached file by track ID
            if (lrc == null && context != null && track.id != null && !track.id.isEmpty()) {
                try {
                    File cacheDir = new File(context.getFilesDir(), "lyrics");
                    File cacheFile = new File(cacheDir, track.id + ".lrc");
                    if (cacheFile.exists() && cacheFile.canRead()) {
                        lrc = readFileToString(cacheFile);
                    }
                } catch (Exception ignored) {}
            }

            // 3. Query LRCLIB online REST API
            if (lrc == null) {
                lrc = queryLrcLib(track.title, track.artist);
                if (lrc != null && !lrc.trim().isEmpty()) {
                    if (context != null && track.id != null && !track.id.isEmpty()) {
                        saveToCache(context, track.id, lrc);
                    }
                }
            }

            final String finalLrc = lrc;
            final boolean isSynced = (finalLrc != null && finalLrc.contains("["));

            if (finalLrc != null && !finalLrc.trim().isEmpty()) {
                track.lrcLyrics = finalLrc;
            }

            mainHandler.post(new DeliverResultRunnable(callback, finalLrc, isSynced));
        }
    }

    private static class DeliverResultRunnable implements Runnable {
        private final Callback callback;
        private final String lrcContent;
        private final boolean isSynced;

        public DeliverResultRunnable(Callback callback, String lrcContent, boolean isSynced) {
            this.callback = callback;
            this.lrcContent = lrcContent;
            this.isSynced = isSynced;
        }

        @Override
        public void run() {
            if (callback != null) {
                callback.onLyricsFetched(lrcContent, isSynced);
            }
        }
    }

    private static String queryLrcLib(String title, String artist) {
        if (title == null || title.trim().isEmpty()) return null;

        try {
            String cleanTitle = CLEAN_PATTERN.matcher(title).replaceAll("").trim();
            cleanTitle = cleanTitle.replaceAll("[\\(\\[\\{][^\\)\\]\\}]*$", "").trim();
            String cleanArtist = (artist != null) ? artist.replaceAll("(?i)VEVO|Official", "").trim() : "";

            String query = (cleanArtist + " " + cleanTitle).trim();
            if (query.isEmpty()) query = title.trim();

            String urlStr = "https://lrclib.net/api/search?q=" + URLEncoder.encode(query, "UTF-8");
            URL url = new URL(urlStr);
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(5000);
            conn.setRequestProperty("User-Agent", "AquaMusic/2.0 (Android; Linux)");

            int code = conn.getResponseCode();
            if (code == 200) {
                BufferedReader reader = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8));
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = reader.readLine()) != null) {
                    sb.append(line).append('\n');
                }
                reader.close();

                JSONArray array = new JSONArray(sb.toString());
                if (array.length() > 0) {
                    // Find first with syncedLyrics
                    for (int i = 0; i < array.length(); i++) {
                        JSONObject item = array.getJSONObject(i);
                        if (item.has("syncedLyrics") && !item.isNull("syncedLyrics")) {
                            String syn = item.getString("syncedLyrics").trim();
                            if (!syn.isEmpty()) return syn;
                        }
                    }
                    // Fallback to plainLyrics
                    JSONObject first = array.getJSONObject(0);
                    if (first.has("plainLyrics") && !first.isNull("plainLyrics")) {
                        String plain = first.getString("plainLyrics").trim();
                        if (!plain.isEmpty()) return plain;
                    }
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "LRCLIB fetch error: " + e.getMessage());
        }
        return null;
    }

    private static String readFileToString(File file) {
        try {
            FileInputStream fis = new FileInputStream(file);
            byte[] data = new byte[(int) file.length()];
            fis.read(data);
            fis.close();
            return new String(data, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
    }

    private static void saveToCache(Context context, String trackId, String content) {
        try {
            File cacheDir = new File(context.getFilesDir(), "lyrics");
            if (!cacheDir.exists()) cacheDir.mkdirs();
            File f = new File(cacheDir, trackId + ".lrc");
            saveStringToFile(f, content);
        } catch (Exception ignored) {}
    }

    private static void saveStringToFile(File file, String content) {
        try {
            FileOutputStream fos = new FileOutputStream(file);
            fos.write(content.getBytes(StandardCharsets.UTF_8));
            fos.flush();
            fos.close();
        } catch (Exception ignored) {}
    }
}
