package com.aquamusic.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import java.io.File;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Thread-safe asynchronous cover art loader supporting remote HTTP URLs,
 * local MediaStore audio art, embedded tags, and YouTube thumbnail resolution.
 * Automatically removes letterbox black bars from 4:3 YouTube thumbnails.
 */
public class CoverArtLoader {

    private static final ExecutorService executor = Executors.newFixedThreadPool(2);
    private static final Handler mainHandler = new Handler(Looper.getMainLooper());

    public interface Callback {
        void onLoaded(Bitmap bitmap);
    }

    public static void load(String urlStr, Callback callback) {
        load(null, urlStr, callback);
    }

    public static void load(Context context, String urlStr, Callback callback) {
        if (urlStr == null || urlStr.trim().isEmpty()) {
            if (callback != null) callback.onLoaded(null);
            return;
        }
        Context appContext = (context != null) ? context.getApplicationContext() : null;
        executor.execute(new LoaderRunnable(appContext, urlStr, callback));
    }

    private static class LoaderRunnable implements Runnable {
        private final Context context;
        private final String url;
        private final Callback callback;

        public LoaderRunnable(Context context, String url, Callback callback) {
            this.context = context;
            this.url = url;
            this.callback = callback;
        }

        @Override
        public void run() {
            Bitmap bmp = null;
            try {
                String cleanUrl = url.trim();

                // 1. Direct local file path
                if (cleanUrl.startsWith("file://") || cleanUrl.startsWith("/storage/") ||
                    cleanUrl.startsWith("/sdcard/") || cleanUrl.startsWith("/data/")) {
                    String filePath = cleanUrl.startsWith("file://") ? cleanUrl.substring(7) : cleanUrl;
                    File file = new File(filePath);
                    if (file.exists() && file.canRead()) {
                        String lower = file.getName().toLowerCase();
                        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png") || lower.endsWith(".webp")) {
                            bmp = BitmapFactory.decodeFile(file.getAbsolutePath());
                        } else {
                            // Extract embedded picture from audio container
                            android.media.MediaMetadataRetriever mmr = new android.media.MediaMetadataRetriever();
                            try {
                                mmr.setDataSource(file.getAbsolutePath());
                                byte[] art = mmr.getEmbeddedPicture();
                                if (art != null && art.length > 0) {
                                    bmp = BitmapFactory.decodeByteArray(art, 0, art.length);
                                }
                            } catch (Exception ignored) {}
                            finally {
                                try { mmr.release(); } catch (Exception ignored) {}
                            }
                        }
                    }
                }

                // 2. /api/art/<id> or local_<id> or track ID
                if (bmp == null && (cleanUrl.contains("/api/art/") || cleanUrl.startsWith("local_") || (!cleanUrl.startsWith("http://") && !cleanUrl.startsWith("https://")))) {
                    String trackId = cleanUrl;
                    if (trackId.contains("/api/art/")) {
                        trackId = trackId.substring(trackId.indexOf("/api/art/") + 9);
                        if (trackId.contains("?")) trackId = trackId.substring(0, trackId.indexOf("?"));
                    }
                    if (context != null) {
                        byte[] artBytes = LocalMediaScanner.getArtBytes(context, trackId);
                        if (artBytes != null && artBytes.length > 0) {
                            bmp = BitmapFactory.decodeByteArray(artBytes, 0, artBytes.length);
                        }

                        if (bmp == null) {
                            File dlFile = NativeDownloadManager.getInstance(context).findDownloadedFile(trackId);
                            if (dlFile != null && dlFile.exists()) {
                                android.media.MediaMetadataRetriever mmr = new android.media.MediaMetadataRetriever();
                                try {
                                    mmr.setDataSource(dlFile.getAbsolutePath());
                                    byte[] art = mmr.getEmbeddedPicture();
                                    if (art != null && art.length > 0) {
                                        bmp = BitmapFactory.decodeByteArray(art, 0, art.length);
                                    }
                                } catch (Exception ignored) {}
                                finally {
                                    try { mmr.release(); } catch (Exception ignored) {}
                                }
                            }
                        }
                    }

                    // Fallback for YouTube ID: Try maxresdefault first, then hqdefault
                    if (bmp == null && trackId.length() == 11 && !trackId.contains("/")) {
                        bmp = downloadHttpBitmap("https://i.ytimg.com/vi/" + trackId + "/maxresdefault.jpg");
                        if (bmp == null) {
                            bmp = downloadHttpBitmap("https://i.ytimg.com/vi/" + trackId + "/hqdefault.jpg");
                        }
                    }
                }

                // 3. Remote HTTP / HTTPS stream
                if (bmp == null && (cleanUrl.startsWith("http://") || cleanUrl.startsWith("https://"))) {
                    bmp = downloadHttpBitmap(cleanUrl);
                }

                // Remove black letterbox borders if present (common in 4:3 YouTube hqdefault thumbnails)
                if (bmp != null) {
                    bmp = trimBlackBorders(bmp);
                }
            } catch (Exception ignored) {}

            mainHandler.post(new DeliveryRunnable(callback, bmp));
        }
    }

    private static Bitmap downloadHttpBitmap(String urlStr) {
        try {
            URL u = new URL(urlStr);
            HttpURLConnection conn = (HttpURLConnection) u.openConnection();
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(5000);
            conn.setDoInput(true);
            conn.connect();
            if (conn.getResponseCode() == 200) {
                InputStream is = conn.getInputStream();
                Bitmap b = BitmapFactory.decodeStream(is);
                try { is.close(); } catch (Exception ignored) {}
                return b;
            }
        } catch (Exception ignored) {}
        return null;
    }

    /**
     * Detects and trims black letterboxing (top and bottom black bars) from video thumbnails.
     */
    private static Bitmap trimBlackBorders(Bitmap src) {
        if (src == null) return null;
        int width = src.getWidth();
        int height = src.getHeight();
        if (width < 50 || height < 50) return src;

        // Check if top and bottom are letterboxed (e.g. 480x360 with ~45px black borders)
        int topCrop = 0;
        int bottomCrop = height;

        int stepX = Math.max(1, width / 8);

        // Scan down from top
        for (int y = 0; y < height / 4; y += 2) {
            boolean isRowBlack = true;
            for (int x = stepX; x < width - stepX; x += stepX) {
                int pixel = src.getPixel(x, y);
                int r = Color.red(pixel);
                int g = Color.green(pixel);
                int b = Color.blue(pixel);
                if (r > 25 || g > 25 || b > 25) {
                    isRowBlack = false;
                    break;
                }
            }
            if (isRowBlack) {
                topCrop = y;
            } else {
                break;
            }
        }

        // Scan up from bottom
        for (int y = height - 1; y > height * 3 / 4; y -= 2) {
            boolean isRowBlack = true;
            for (int x = stepX; x < width - stepX; x += stepX) {
                int pixel = src.getPixel(x, y);
                int r = Color.red(pixel);
                int g = Color.green(pixel);
                int b = Color.blue(pixel);
                if (r > 25 || g > 25 || b > 25) {
                    isRowBlack = false;
                    break;
                }
            }
            if (isRowBlack) {
                bottomCrop = y;
            } else {
                break;
            }
        }

        int croppedHeight = bottomCrop - topCrop;
        if (topCrop > 10 && croppedHeight > height / 2 && croppedHeight < height) {
            try {
                return Bitmap.createBitmap(src, 0, topCrop, width, croppedHeight);
            } catch (Exception ignored) {}
        }

        return src;
    }

    private static class DeliveryRunnable implements Runnable {
        private final Callback callback;
        private final Bitmap bitmap;

        public DeliveryRunnable(Callback callback, Bitmap bitmap) {
            this.callback = callback;
            this.bitmap = bitmap;
        }

        @Override
        public void run() {
            if (callback != null) {
                callback.onLoaded(bitmap);
            }
        }
    }
}
