package com.aquamusic.app;

import android.content.Context;
import android.media.MediaScannerConnection;
import android.os.Environment;
import android.util.Log;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Self-contained native audio download manager for AquaMusic Android APK.
 * Downloads YouTube audio streams directly into /sdcard/Downloads/AquaMusic/
 * (with playlist subfolder support) and registers them via Android MediaScanner.
 */
public class NativeDownloadManager {

    private static final String TAG = "NativeDownloadManager";
    private static NativeDownloadManager instance;

    private final Context context;
    private final ExecutorService executor;
    private final Map<String, Task> tasks = new ConcurrentHashMap<String, Task>();

    public static class Task {
        public String videoId;
        public String title = "Unknown Title";
        public String artist = "YouTube Music";
        public String playlistTitle = null;
        public String status = "starting"; // "starting", "downloading", "completed", "failed"
        public int percent = 0;
        public String error = null;
        public String filePath = null;
        public long totalBytes = 0;
        public long downloadedBytes = 0;
        public long completedAt = 0;
    }

    public static synchronized NativeDownloadManager getInstance(Context context) {
        if (instance == null) {
            instance = new NativeDownloadManager(context.getApplicationContext());
        }
        return instance;
    }

    private NativeDownloadManager(Context context) {
        this.context = context;
        this.executor = Executors.newFixedThreadPool(3);
    }

    public File getDownloadDir() {
        File dir = null;
        try {
            File downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
            if (downloadsDir != null) {
                dir = new File(downloadsDir, "AquaMusic");
            }
        } catch (Exception ignored) {}

        if (dir == null) {
            dir = new File("/storage/emulated/0/Download/AquaMusic");
        }
        if (!dir.exists()) {
            dir.mkdirs();
        }
        if (!dir.canWrite()) {
            File ext = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
            if (ext != null && ext.canWrite()) {
                dir = ext;
            } else {
                dir = new File(context.getFilesDir(), "Downloads");
            }
            if (!dir.exists()) dir.mkdirs();
        }
        return dir;
    }

    public synchronized void migrateExternalFiles() {
        executor.submit(new MigrationWorker(this));
    }

    public static class MigrationWorker implements Runnable {
        private final NativeDownloadManager manager;
        public MigrationWorker(NativeDownloadManager manager) {
            this.manager = manager;
        }
        @Override
        public void run() {
            manager.doMigrateExternalFiles();
        }
    }

    private void doMigrateExternalFiles() {
        try {
            File targetDir = getDownloadDir();
            if (targetDir == null || !targetDir.exists() || !targetDir.canWrite()) return;

            List<File> sourceDirs = new ArrayList<File>();
            File extDir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
            if (extDir != null && extDir.exists() && !extDir.getAbsolutePath().equals(targetDir.getAbsolutePath())) {
                sourceDirs.add(extDir);
            }
            File intDir = new File(context.getFilesDir(), "Downloads");
            if (intDir.exists() && !intDir.getAbsolutePath().equals(targetDir.getAbsolutePath())) {
                sourceDirs.add(intDir);
            }

            for (File src : sourceDirs) {
                migrateDirRecursive(src, targetDir);
            }
        } catch (Exception e) {
            Log.e(TAG, "Error migrating download files: " + e.getMessage());
        }
    }

    private void migrateDirRecursive(File src, File destRoot) {
        if (src == null || !src.exists()) return;
        File[] files = src.listFiles();
        if (files == null) return;

        for (File f : files) {
            if (f.isDirectory()) {
                migrateDirRecursive(f, destRoot);
                f.delete();
            } else if (f.isFile()) {
                if (isAudioFile(f.getName())) {
                    File target = new File(destRoot, f.getName());
                    if (target.exists()) target.delete();
                    if (f.renameTo(target) || copyFile(f, target)) {
                        f.delete();
                        Log.i(TAG, "Migrated audio file to public storage: " + target.getAbsolutePath());
                        try {
                            MediaScannerConnection.scanFile(context, new String[]{target.getAbsolutePath()}, null, null);
                        } catch (Exception ignored) {}
                    }
                } else if (f.getName().endsWith(".jpg") || f.getName().endsWith(".part") || f.getName().endsWith(".tmp")) {
                    f.delete();
                }
            }
        }
    }

    public synchronized JSONObject startDownload(final String videoId) {
        return startDownload(videoId, null);
    }

    public synchronized JSONObject startDownload(final String videoId, final String playlistTitle) {
        JSONObject res = new JSONObject();
        try {
            if (videoId == null || videoId.trim().isEmpty()) {
                res.put("status", "error");
                res.put("message", "Invalid track ID");
                return res;
            }

            final String cleanId = videoId.trim();

            // Check if already completed on disk
            File existing = findDownloadedFile(cleanId);
            if (existing != null && existing.exists() && existing.length() > 1024) {
                res.put("status", "ok");
                res.put("download_ready", true);
                res.put("download_url", "/api/download/file/" + cleanId);
                res.put("message", "Already downloaded in Safe Folder");
                return res;
            }

            Task task = tasks.get(cleanId);
            if (task != null && ("downloading".equals(task.status) || "starting".equals(task.status))) {
                res.put("status", "ok");
                res.put("message", "Download already in progress");
                return res;
            }

            final Task newTask = new Task();
            newTask.videoId = cleanId;
            newTask.playlistTitle = playlistTitle;
            newTask.status = "starting";
            tasks.put(cleanId, newTask);

            executor.submit(new DownloadWorker(this, newTask));

            res.put("status", "ok");
            res.put("message", "Download started");
            res.put("download_ready", false);
        } catch (Exception e) {
            Log.e(TAG, "Error starting download: " + e.getMessage(), e);
        }
        return res;
    }

    public static class DownloadWorker implements Runnable {
        private final NativeDownloadManager manager;
        private final Task task;

        public DownloadWorker(NativeDownloadManager manager, Task task) {
            this.manager = manager;
            this.task = task;
        }

        @Override
        public void run() {
            manager.executeDownload(task);
        }
    }

    private void executeDownload(Task task) {
        HttpURLConnection conn = null;
        InputStream is = null;
        FileOutputStream fos = null;
        File tempFile = null;
        try {
            task.status = "starting";
            task.percent = 2;

            // 1. Resolve track metadata and stream URL
            JSONObject info = StreamExtractor.getTrackInfo(task.videoId);
            if (info != null) {
                task.title = info.optString("title", task.title);
                task.artist = info.optString("artist", task.artist);
            }

            StreamExtractor.CachedStream stream = StreamExtractor.getStreamUrl(task.videoId);
            if (stream == null || stream.streamUrl == null) {
                throw new Exception("Unable to extract direct audio stream from YouTube");
            }

            if (stream.title != null && !stream.title.isEmpty()) {
                task.title = stream.title;
            }
            if (stream.artist != null && !stream.artist.isEmpty()) {
                task.artist = stream.artist;
            }

            String ext = ".mp3";
            String safeTitle = sanitizeFilename(task.title + " - " + task.artist) + " [" + task.videoId + "]" + ext;

            File targetDir = getDownloadDir();
            if (task.playlistTitle != null && !task.playlistTitle.trim().isEmpty()) {
                targetDir = new File(targetDir, sanitizeFilename(task.playlistTitle.trim()));
                if (!targetDir.exists()) targetDir.mkdirs();
            }

            File destFile = new File(targetDir, safeTitle);
            File cacheDir = context.getCacheDir();
            if (cacheDir == null) cacheDir = targetDir;
            File tempRawFile = new File(cacheDir, "raw_" + task.videoId + "_" + System.currentTimeMillis() + ".tmp");
            File tempThumbFile = new File(cacheDir, "thumb_" + task.videoId + "_" + System.currentTimeMillis() + ".jpg");
            File tempConvertedFile = new File(cacheDir, "conv_" + task.videoId + "_" + System.currentTimeMillis() + ".mp3");

            // 2. Connect to direct GoogleVideo stream URL
            URL url = new URL(stream.streamUrl);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setRequestProperty("User-Agent", "com.google.android.youtube/21.02.35 (Linux; U; Android 11) gzip");
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(30000);

            int code = conn.getResponseCode();
            if (code != 200 && code != 206) {
                throw new Exception("Upstream HTTP error: " + code);
            }

            long contentLength = conn.getContentLength();
            if (contentLength <= 0 && conn.getHeaderField("Content-Length") != null) {
                try {
                    contentLength = Long.parseLong(conn.getHeaderField("Content-Length"));
                } catch (Exception ignored) {}
            }
            task.totalBytes = contentLength;
            task.status = "downloading";

            // 2b. Download thumbnail to temporary cache (NOT to safe downloads folder - no loose .jpg)
            byte[] coverBytes = downloadThumbnailBytes(task.videoId);
            boolean hasCoverFile = false;
            if (coverBytes != null && coverBytes.length > 0) {
                try {
                    FileOutputStream cfos = new FileOutputStream(tempThumbFile);
                    cfos.write(coverBytes);
                    cfos.flush();
                    cfos.close();
                    hasCoverFile = tempThumbFile.exists() && tempThumbFile.length() > 0;
                } catch (Exception ignored) {}
            }

            // Download raw audio stream into cache
            is = new BufferedInputStream(conn.getInputStream(), 65536);
            fos = new FileOutputStream(tempRawFile);

            byte[] buffer = new byte[32768];
            long totalRead = 0;
            int read;
            long lastProgressUpdate = System.currentTimeMillis();

            while ((read = is.read(buffer)) != -1) {
                fos.write(buffer, 0, read);
                totalRead += read;
                task.downloadedBytes = totalRead;

                long now = System.currentTimeMillis();
                if (now - lastProgressUpdate > 250) {
                    if (contentLength > 0) {
                        task.percent = (int) Math.min(90, Math.max(5, (totalRead * 90) / contentLength));
                    } else {
                        task.percent = Math.min(85, task.percent + 2);
                    }
                    lastProgressUpdate = now;
                }
            }
            fos.flush();
            fos.close();
            fos = null;

            // 3. Transcode and embed ID3v2 APIC cover art + tags using native ffmpeg
            String albumName = (task.playlistTitle != null && !task.playlistTitle.trim().isEmpty())
                ? task.playlistTitle.trim() : "AquaMusic Safe";
            task.percent = 92;

            boolean convertedWithFfmpeg = false;
            String ffmpegBin = getFfmpegPath();

            if (ffmpegBin != null && tempRawFile.exists() && tempRawFile.length() > 1024) {
                try {
                    Log.i(TAG, "Transcoding audio and embedding cover art via native ffmpeg: " + ffmpegBin);
                    List<String> cmd = new ArrayList<String>();
                    cmd.add(ffmpegBin);
                    cmd.add("-y");
                    cmd.add("-i");
                    cmd.add(tempRawFile.getAbsolutePath());

                    if (hasCoverFile) {
                        cmd.add("-i");
                        cmd.add(tempThumbFile.getAbsolutePath());
                        cmd.add("-map");
                        cmd.add("0:a");
                        cmd.add("-map");
                        cmd.add("1:0");
                        cmd.add("-c:a");
                        cmd.add("libmp3lame");
                        cmd.add("-b:a");
                        cmd.add("320k");
                        cmd.add("-c:v");
                        cmd.add("mjpeg");
                        cmd.add("-q:v");
                        cmd.add("2");
                        cmd.add("-id3v2_version");
                        cmd.add("3");
                        cmd.add("-metadata");
                        cmd.add("title=" + task.title);
                        cmd.add("-metadata");
                        cmd.add("artist=" + task.artist);
                        cmd.add("-metadata");
                        cmd.add("album=" + albumName);
                        cmd.add("-metadata:s:v");
                        cmd.add("title=Album cover");
                        cmd.add("-metadata:s:v");
                        cmd.add("comment=Cover (front)");
                        cmd.add("-disposition:v:0");
                        cmd.add("attached_pic");
                    } else {
                        cmd.add("-map");
                        cmd.add("0:a");
                        cmd.add("-c:a");
                        cmd.add("libmp3lame");
                        cmd.add("-b:a");
                        cmd.add("320k");
                        cmd.add("-id3v2_version");
                        cmd.add("3");
                        cmd.add("-metadata");
                        cmd.add("title=" + task.title);
                        cmd.add("-metadata");
                        cmd.add("artist=" + task.artist);
                        cmd.add("-metadata");
                        cmd.add("album=" + albumName);
                    }
                    cmd.add(tempConvertedFile.getAbsolutePath());

                    ProcessBuilder pb = new ProcessBuilder(cmd);
                    pb.redirectErrorStream(true);
                    Process proc = pb.start();
                    // Drain stdout/stderr so process buffer doesn't block
                    drainProcessOutput(proc);
                    int exitCode = proc.waitFor();

                    if (exitCode == 0 && tempConvertedFile.exists() && tempConvertedFile.length() > 1024) {
                        if (destFile.exists()) destFile.delete();
                        if (tempConvertedFile.renameTo(destFile) || copyFile(tempConvertedFile, destFile)) {
                            task.filePath = destFile.getAbsolutePath();
                            convertedWithFfmpeg = true;
                            Log.i(TAG, "FFmpeg conversion & cover embedding succeeded: " + task.filePath);
                        }
                    } else {
                        Log.w(TAG, "FFmpeg exited with code " + exitCode + ", falling back to direct ID3 tagging");
                    }
                } catch (Exception ffmpegEx) {
                    Log.w(TAG, "FFmpeg execution failed: " + ffmpegEx.getMessage());
                }
            }

            // Fallback: Pure Java ID3v2 tag prepending if FFmpeg is unavailable or failed
            if (!convertedWithFfmpeg) {
                byte[] id3Tag = buildId3v2Tag(task.title, task.artist, albumName, coverBytes);
                FileOutputStream dfos = new FileOutputStream(destFile);
                if (id3Tag != null && id3Tag.length > 0) {
                    dfos.write(id3Tag);
                }
                InputStream ris = new java.io.FileInputStream(tempRawFile);
                byte[] b = new byte[32768];
                int n;
                while ((n = ris.read(b)) != -1) {
                    dfos.write(b, 0, n);
                }
                ris.close();
                dfos.flush();
                dfos.close();
                task.filePath = destFile.getAbsolutePath();
            }

            // Clean up temporary cache files
            if (tempRawFile.exists()) tempRawFile.delete();
            if (tempThumbFile.exists()) tempThumbFile.delete();
            if (tempConvertedFile.exists()) tempConvertedFile.delete();

            // Clean up any legacy loose .jpg files left in target directory for this track
            try {
                String legacyCoverName = sanitizeFilename(task.title + " - " + task.artist) + " [" + task.videoId + "].jpg";
                File legacyCover = new File(targetDir, legacyCoverName);
                if (legacyCover.exists()) legacyCover.delete();
            } catch (Exception ignored) {}

            task.status = "completed";
            task.percent = 100;
            task.completedAt = System.currentTimeMillis();
            Log.i(TAG, "Download finished successfully: " + task.filePath);

            // Register with system MediaStore & internal scanner
            try {
                MediaScannerConnection.scanFile(context, new String[]{task.filePath}, null, null);
                LocalMediaScanner.scanTracks(context, false);
            } catch (Exception ignored) {}

        } catch (Exception e) {
            Log.e(TAG, "Download failed for " + task.videoId + ": " + e.getMessage(), e);
            task.status = "failed";
            task.error = e.getMessage();
        } finally {
            if (is != null) { try { is.close(); } catch (Exception ignored) {} }
            if (fos != null) { try { fos.close(); } catch (Exception ignored) {} }
            if (conn != null) { conn.disconnect(); }
        }
    }

    public JSONObject getStatus(String videoId) {
        JSONObject res = new JSONObject();
        try {
            if (videoId == null) return res;
            String cleanId = videoId.trim();
            Task task = tasks.get(cleanId);
            if (task != null) {
                res.put("status", task.status);
                res.put("percent", task.percent);
                res.put("title", task.title);
                res.put("artist", task.artist);
                res.put("error", task.error);
                res.put("download_ready", "completed".equals(task.status));
                res.put("download_url", "/api/download/file/" + cleanId);
                return res;
            }

            // Check if file is on disk
            File file = findDownloadedFile(cleanId);
            if (file != null && file.exists() && file.length() > 0) {
                res.put("status", "completed");
                res.put("percent", 100);
                res.put("download_ready", true);
                res.put("download_url", "/api/download/file/" + cleanId);
                res.put("title", file.getName());
                return res;
            }

            res.put("status", "idle");
            res.put("percent", 0);
            res.put("download_ready", false);
        } catch (Exception e) {
            Log.e(TAG, "Error getting status: " + e.getMessage());
        }
        return res;
    }

    public JSONObject getDownloadsList() {
        JSONObject res = new JSONObject();
        try {
            File dir = getDownloadDir();
            JSONArray list = new JSONArray();
            long[] totalSizeHolder = new long[]{0};

            collectDownloads(dir, list, "Safe Folder", totalSizeHolder);

            res.put("status", "ok");
            res.put("downloads", list);
            res.put("folder", dir.getAbsolutePath());
            res.put("total_size", totalSizeHolder[0]);
            res.put("total_size_fmt", String.format("%.1f MB", totalSizeHolder[0] / (1024.0 * 1024.0)));
        } catch (Exception e) {
            Log.e(TAG, "Error listing downloads: " + e.getMessage());
        }
        return res;
    }

    private void collectDownloads(File dir, JSONArray list, String folderName, long[] totalSizeHolder) {
        if (dir == null || !dir.exists()) return;
        File[] files = dir.listFiles();
        if (files == null) return;

        for (File f : files) {
            if (f.isDirectory()) {
                collectDownloads(f, list, f.getName(), totalSizeHolder);
            } else if (f.isFile() && f.getName().toLowerCase().endsWith(".jpg")) {
                // Delete legacy loose jpg files to keep directory clean
                f.delete();
            } else if (f.isFile() && !f.getName().endsWith(".part") && isAudioFile(f.getName())) {
                JSONObject item = new JSONObject();
                String name = f.getName();
                int dot = name.lastIndexOf(".");
                String baseName = dot > 0 ? name.substring(0, dot) : name;

                String videoId = null;
                if (baseName.contains("[") && baseName.endsWith("]")) {
                    int bOpen = baseName.lastIndexOf("[");
                    videoId = baseName.substring(bOpen + 1, baseName.length() - 1);
                    baseName = baseName.substring(0, bOpen).trim();
                }

                String artist = "AquaMusic";
                String title = baseName;
                if (baseName.contains(" - ")) {
                    String[] parts = baseName.split(" - ", 2);
                    title = parts[0].trim();
                    artist = parts[1].trim();
                }

                String trackId = (videoId != null && !videoId.isEmpty()) ? videoId : ("dl_" + f.getName().hashCode());
                try {
                    String thumbUrl = "/api/art/" + trackId;

                    item.put("id", trackId);
                    item.put("youtube_id", videoId != null ? videoId : "");
                    item.put("filename", f.getName());
                    item.put("title", title);
                    item.put("artist", artist);
                    item.put("album", folderName != null ? folderName : "Safe Folder");
                    item.put("folder", folderName != null ? folderName : "Downloads");
                    item.put("path", f.getAbsolutePath());
                    item.put("audio_url", "file://" + f.getAbsolutePath());
                    item.put("stream_url", "file://" + f.getAbsolutePath());
                    item.put("thumbnail", thumbUrl);
                    item.put("art_url", thumbUrl);
                    item.put("cover_art_url", thumbUrl);
                    item.put("size", f.length());
                    item.put("size_fmt", String.format("%.1f MB", f.length() / (1024.0 * 1024.0)));
                    item.put("downloaded_at", f.lastModified());
                    list.put(item);
                    totalSizeHolder[0] += f.length();
                } catch (Exception ignored) {}
            }
        }
    }

    public File findDownloadedFile(String videoIdOrFilename) {
        if (videoIdOrFilename == null) return null;
        File dir = getDownloadDir();
        if (dir == null || !dir.exists()) return null;
        return scanDirForFile(dir, videoIdOrFilename);
    }

    private File scanDirForFile(File dir, String query) {
        File[] files = dir.listFiles();
        if (files == null) return null;
        for (File f : files) {
            if (f.isDirectory()) {
                File sub = scanDirForFile(f, query);
                if (sub != null) return sub;
            } else if (!f.getName().endsWith(".part")) {
                if (f.getName().contains(query) || f.getAbsolutePath().contains(query)) {
                    return f;
                }
            }
        }
        return null;
    }

    private boolean isAudioFile(String name) {
        String lower = name.toLowerCase();
        return lower.endsWith(".m4a") || lower.endsWith(".mp3") || lower.endsWith(".webm") ||
               lower.endsWith(".ogg") || lower.endsWith(".flac") || lower.endsWith(".wav");
    }

    private String sanitizeFilename(String name) {
        if (name == null) return "track";
        return name.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
    }

    private byte[] downloadThumbnailBytes(String videoId) {
        if (videoId == null || videoId.isEmpty()) return null;
        HttpURLConnection conn = null;
        InputStream is = null;
        try {
            URL url = new URL("https://i.ytimg.com/vi/" + videoId + "/hqdefault.jpg");
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(8000);
            if (conn.getResponseCode() == 200) {
                is = conn.getInputStream();
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                byte[] b = new byte[8192];
                int n;
                while ((n = is.read(b)) != -1) {
                    baos.write(b, 0, n);
                }
                return baos.toByteArray();
            }
        } catch (Exception ignored) {
        } finally {
            if (is != null) { try { is.close(); } catch (Exception ignored) {} }
            if (conn != null) conn.disconnect();
        }
        return null;
    }

    private byte[] buildId3v2Tag(String title, String artist, String album, byte[] coverBytes) {
        try {
            ByteArrayOutputStream frames = new ByteArrayOutputStream();
            writeTextFrame(frames, "TIT2", title);
            writeTextFrame(frames, "TPE1", artist);
            writeTextFrame(frames, "TALB", album);

            if (coverBytes != null && coverBytes.length > 0) {
                ByteArrayOutputStream apic = new ByteArrayOutputStream();
                apic.write(0x00); // ISO-8859-1 encoding for mime & description
                apic.write("image/jpeg\0".getBytes(StandardCharsets.ISO_8859_1));
                apic.write(0x03); // Picture type: Front cover
                apic.write(0x00); // Description: empty \0
                apic.write(coverBytes);

                byte[] apicData = apic.toByteArray();
                frames.write("APIC".getBytes(StandardCharsets.US_ASCII));
                frames.write((apicData.length >> 24) & 0xFF);
                frames.write((apicData.length >> 16) & 0xFF);
                frames.write((apicData.length >> 8) & 0xFF);
                frames.write(apicData.length & 0xFF);
                frames.write(0x00);
                frames.write(0x00);
                frames.write(apicData);
            }

            byte[] framesBytes = frames.toByteArray();
            int s = framesBytes.length;

            ByteArrayOutputStream header = new ByteArrayOutputStream();
            header.write(new byte[]{'I', 'D', '3', 0x03, 0x00, 0x00});
            header.write((s >> 21) & 0x7F);
            header.write((s >> 14) & 0x7F);
            header.write((s >> 7) & 0x7F);
            header.write(s & 0x7F);
            header.write(framesBytes);

            return header.toByteArray();
        } catch (Exception e) {
            Log.w(TAG, "Error building ID3 tag: " + e.getMessage());
            return new byte[0];
        }
    }

    private static void writeTextFrame(ByteArrayOutputStream out, String frameId, String text) throws Exception {
        if (text == null) text = "";
        ByteArrayOutputStream payload = new ByteArrayOutputStream();
        payload.write(0x01); // UTF-16 with BOM
        payload.write(0xFF);
        payload.write(0xFE);
        payload.write(text.getBytes(StandardCharsets.UTF_16LE));

        byte[] data = payload.toByteArray();
        out.write(frameId.getBytes(StandardCharsets.US_ASCII));
        out.write((data.length >> 24) & 0xFF);
        out.write((data.length >> 16) & 0xFF);
        out.write((data.length >> 8) & 0xFF);
        out.write(data.length & 0xFF);
        out.write(0x00);
        out.write(0x00);
        out.write(data);
    }

    public String getFfmpegPath() {
        try {
            if (context != null && context.getApplicationInfo() != null && context.getApplicationInfo().nativeLibraryDir != null) {
                File nativeLib = new File(context.getApplicationInfo().nativeLibraryDir, "libffmpeg.so");
                if (nativeLib.exists() && nativeLib.canExecute()) {
                    return nativeLib.getAbsolutePath();
                }
            }
        } catch (Exception ignored) {}

        // Fallback checks
        try {
            File localTmp = new File("/data/local/tmp/ffmpeg");
            if (localTmp.exists() && localTmp.canExecute()) {
                return localTmp.getAbsolutePath();
            }
        } catch (Exception ignored) {}

        return null;
    }

    public static class ProcessDrainer implements Runnable {
        private final Process proc;
        public ProcessDrainer(Process proc) {
            this.proc = proc;
        }
        @Override
        public void run() {
            try {
                InputStream is = proc.getInputStream();
                byte[] buf = new byte[4096];
                while (is.read(buf) != -1) {}
                is.close();
            } catch (Exception ignored) {}
        }
    }

    private static void drainProcessOutput(final Process proc) {
        new Thread(new ProcessDrainer(proc)).start();
    }

    private static boolean copyFile(File src, File dst) {
        try (InputStream in = new java.io.FileInputStream(src);
             FileOutputStream out = new FileOutputStream(dst)) {
            byte[] buf = new byte[32768];
            int len;
            while ((len = in.read(buf)) > 0) {
                out.write(buf, 0, len);
            }
            out.flush();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public JSONObject getPlaylistStatus(String playlistIdOrTitle) {
        JSONObject res = new JSONObject();
        try {
            int total = 0;
            int completed = 0;
            int failed = 0;
            int inProgress = 0;
            String lastTrack = "";

            for (Task t : tasks.values()) {
                boolean match = false;
                if (playlistIdOrTitle == null || playlistIdOrTitle.isEmpty()) {
                    match = true;
                } else if (t.playlistTitle != null && (t.playlistTitle.equalsIgnoreCase(playlistIdOrTitle) || playlistIdOrTitle.contains(t.playlistTitle))) {
                    match = true;
                }
                if (match) {
                    total++;
                    if ("completed".equals(t.status)) {
                        completed++;
                        lastTrack = t.title;
                    } else if ("failed".equals(t.status)) {
                        failed++;
                    } else {
                        inProgress++;
                        lastTrack = t.title;
                    }
                }
            }

            int pct = (total > 0) ? Math.min(100, Math.max(0, ((completed + failed) * 100) / total)) : 0;
            res.put("status", "ok");
            res.put("playlist_id", playlistIdOrTitle);
            res.put("total", total);
            res.put("completed", completed);
            res.put("failed", failed);
            res.put("in_progress", inProgress);
            res.put("percent", pct);
            res.put("last_track", lastTrack);
        } catch (Exception e) {
            Log.e(TAG, "Error getting playlist status: " + e.getMessage());
        }
        return res;
    }
}
