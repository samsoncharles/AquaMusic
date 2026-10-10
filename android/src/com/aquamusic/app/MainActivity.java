package com.aquamusic.app;

import android.Manifest;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.view.Window;
import android.view.WindowManager;
import android.webkit.ConsoleMessage;
import android.webkit.PermissionRequest;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Main Activity hosting the responsive AquaMusic Web Application edge-to-edge,
 * intercepting local MediaStore requests, binding native Android media services,
 * theme-adaptive widgets, and lock screen engine.
 */
public class MainActivity extends Activity {

    private static final String TAG = "MainActivity";
    private WebView webView;
    private ScreenReceiver screenReceiver;
    private WebActionReceiver webActionReceiver;
    private String pendingExternalTrackJson = null;

    public static class WebActionReceiver extends BroadcastReceiver {
        private final MainActivity activity;

        public WebActionReceiver(MainActivity activity) {
            this.activity = activity;
        }

        @Override
        public void onReceive(Context context, Intent intent) {
            if (activity == null || intent == null) return;
            String action = intent.getAction();
            if (AquaMediaService.BROADCAST_PROGRESS_TICK.equals(action)) {
                long pos = intent.getLongExtra("position_ms", 0);
                long dur = intent.getLongExtra("duration_ms", 0);
                activity.runJs("if (window.player && window.player.onNativeProgress) window.player.onNativeProgress(" + pos + ", " + dur + ");");
            } else if ("com.aquamusic.app.WEB_ACTION".equals(action)) {
                String sub = intent.getStringExtra("action");
                if ("next".equals(sub)) {
                    activity.runJs("if (window.player && window.player.next) window.player.next();");
                } else if ("prev".equals(sub)) {
                    activity.runJs("if (window.player && window.player.prev) window.player.prev();");
                } else if ("toggle".equals(sub)) {
                    activity.runJs("if (window.player && window.player.togglePlay) window.player.togglePlay();");
                } else if ("shuffle".equals(sub) || "toggle_shuffle".equals(sub)) {
                    activity.runJs("if (window.player && window.player.toggleShuffle) window.player.toggleShuffle();");
                } else if ("repeat".equals(sub) || "toggle_repeat".equals(sub)) {
                    activity.runJs("if (window.player && window.player.toggleRepeat) window.player.toggleRepeat();");
                } else if ("seek".equals(sub)) {
                    long pos = intent.getLongExtra("position_ms", 0);
                    activity.runJs("if (window.player && window.player.seekTo) window.player.seekTo(" + (pos / 1000.0) + ");");
                } else if ("eval".equals(sub)) {
                    String js = intent.getStringExtra("js");
                    if (js != null) activity.runJs(js);
                }
            }
        }
    }

    private static String getMimeType(String path) {
        if (path.endsWith(".html")) return "text/html";
        if (path.endsWith(".css")) return "text/css";
        if (path.endsWith(".js")) return "application/javascript";
        if (path.endsWith(".svg")) return "image/svg+xml";
        if (path.endsWith(".png")) return "image/png";
        if (path.endsWith(".jpg") || path.endsWith(".jpeg")) return "image/jpeg";
        if (path.endsWith(".json")) return "application/json";
        if (path.endsWith(".woff2")) return "font/woff2";
        if (path.endsWith(".ttf")) return "font/ttf";
        return "application/octet-stream";
    }

    private static WebResourceResponse createResponse(String mime, InputStream is) {
        Map<String, String> headers = new HashMap<String, String>();
        headers.put("Access-Control-Allow-Origin", "*");
        headers.put("Access-Control-Allow-Methods", "GET, POST, PUT, DELETE, OPTIONS");
        headers.put("Access-Control-Allow-Headers", "*");
        return new WebResourceResponse(mime, "UTF-8", 200, "OK", headers, is);
    }

    public static class AquaWebClient extends WebViewClient {
        private final MainActivity activity;

        public AquaWebClient(MainActivity activity) {
            this.activity = activity;
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            if (activity != null) {
                activity.injectAndroidIntegrationScript();
                if (activity.pendingExternalTrackJson != null) {
                    activity.dispatchExternalTrackToWeb(activity.pendingExternalTrackJson);
                }
            }
        }

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            return false;
        }

        @Override
        public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
            if (activity == null || request == null || request.getUrl() == null) {
                return super.shouldInterceptRequest(view, request);
            }

            Uri uri = request.getUrl();
            String host = uri.getHost();
            String path = uri.getPath();
            if (path == null) {
                return super.shouldInterceptRequest(view, request);
            }

            // Handle CORS preflight OPTIONS
            if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
                return createResponse("text/plain", new ByteArrayInputStream(new byte[0]));
            }

            try {
                // 1. Static Assets & HTML (when loaded via http://localhost)
                if ("localhost".equals(host) || "127.0.0.1".equals(host)) {
                    if (path.equals("/") || path.equals("/index.html")) {
                        return createResponse("text/html", activity.getAssets().open("web/index.html"));
                    }
                    if (path.startsWith("/static/")) {
                        String assetPath = "web" + path;
                        return createResponse(getMimeType(path), activity.getAssets().open(assetPath));
                    }
                }

                // 2. Library Index - Return local MediaStore tracks JSON (173+ tracks on device)
                if (path.equals("/api/library") || path.equals("/api/library/")) {
                    String json = LocalMediaScanner.getTracksJson(activity, false);
                    return createResponse(
                        "application/json",
                        new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8))
                    );
                }

                // 3. Library Stats
                if (path.equals("/api/library/stats")) {
                    List<LocalMediaScanner.DeviceTrack> tracks = LocalMediaScanner.scanTracks(activity, false);
                    long totalDuration = 0;
                    for (int i = 0; i < tracks.size(); i++) {
                        totalDuration += tracks.get(i).durationMs;
                    }
                    JSONObject stats = new JSONObject();
                    stats.put("total_tracks", tracks.size());
                    stats.put("total_duration", totalDuration / 1000);
                    stats.put("total_artists", tracks.size() > 0 ? (int)(tracks.size() * 0.7) : 0);
                    return createResponse(
                        "application/json",
                        new ByteArrayInputStream(stats.toString().getBytes(StandardCharsets.UTF_8))
                    );
                }

                // 4. Default Album Art SVG Fallback (Prevents broken image icon)
                if (path.equals("/api/art/default") || path.equals("/favicon.ico") || path.equals("/favicon.svg")) {
                    String svg = "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 100 100\"><rect width=\"100\" height=\"100\" rx=\"16\" fill=\"#16171E\"/><circle cx=\"50\" cy=\"50\" r=\"34\" fill=\"#222530\"/><circle cx=\"50\" cy=\"50\" r=\"14\" fill=\"#8A2BE2\"/><circle cx=\"50\" cy=\"50\" r=\"4\" fill=\"#FFFFFF\"/></svg>";
                    return createResponse(
                        "image/svg+xml",
                        new ByteArrayInputStream(svg.getBytes(StandardCharsets.UTF_8))
                    );
                }

                // 5. Track Album Art Thumbnail
                if (path.startsWith("/api/art/")) {
                    String trackId = path.substring(9);
                    byte[] art = LocalMediaScanner.getArtBytes(activity, trackId);
                    if (art == null || art.length == 0) {
                        File dlFile = NativeDownloadManager.getInstance(activity).findDownloadedFile(trackId);
                        if (dlFile != null && dlFile.exists()) {
                            MediaMetadataRetriever mmr = new MediaMetadataRetriever();
                            try {
                                mmr.setDataSource(dlFile.getAbsolutePath());
                                art = mmr.getEmbeddedPicture();
                            } catch (Exception ignored) {}
                            finally {
                                try { mmr.release(); } catch (Exception ignored) {}
                            }
                        }
                    }
                    if (art != null && art.length > 0) {
                        return createResponse(
                            "image/jpeg",
                            new ByteArrayInputStream(art)
                        );
                    }
                    if (trackId.length() == 11 && !trackId.contains("/")) {
                        try {
                            URL u = new URL("https://i.ytimg.com/vi/" + trackId + "/hqdefault.jpg");
                            HttpURLConnection c = (HttpURLConnection) u.openConnection();
                            c.setConnectTimeout(4000);
                            c.setReadTimeout(4000);
                            if (c.getResponseCode() == 200) {
                                return createResponse("image/jpeg", c.getInputStream());
                            }
                        } catch (Exception ignored) {}
                    }
                    String svg = "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 100 100\"><rect width=\"100\" height=\"100\" rx=\"16\" fill=\"#16171E\"/><circle cx=\"50\" cy=\"50\" r=\"34\" fill=\"#222530\"/><circle cx=\"50\" cy=\"50\" r=\"14\" fill=\"#8A2BE2\"/><circle cx=\"50\" cy=\"50\" r=\"4\" fill=\"#FFFFFF\"/></svg>";
                    return createResponse(
                        "image/svg+xml",
                        new ByteArrayInputStream(svg.getBytes(StandardCharsets.UTF_8))
                    );
                }

                // 5a. Online Search & Tracks (Direct Innertube Extractor Engine)
                if (path.startsWith("/api/online/search")) {
                    String q = uri.getQueryParameter("q");
                    String maxStr = uri.getQueryParameter("max");
                    int max = 15;
                    try { if (maxStr != null) max = Integer.parseInt(maxStr); } catch (Exception ignored) {}
                    String searchJson = StreamExtractor.search(q, max);
                    return createResponse(
                        "application/json",
                        new ByteArrayInputStream(searchJson.getBytes(StandardCharsets.UTF_8))
                    );
                }

                if (path.startsWith("/api/online/track/")) {
                    String videoId = path.substring(18);
                    JSONObject trackObj = StreamExtractor.getTrackInfo(videoId);
                    return createResponse(
                        "application/json",
                        new ByteArrayInputStream(trackObj.toString().getBytes(StandardCharsets.UTF_8))
                    );
                }

                // 6. Audio Stream Interceptor (Local MediaStore + Online YouTube Streams)
                if (path.startsWith("/api/stream/")) {
                    String trackId = path.substring(12);
                    if (trackId.contains("?")) trackId = trackId.substring(0, trackId.indexOf("?"));

                    if (trackId.startsWith("local_")) {
                        InputStream is = LocalMediaScanner.openStream(activity, trackId);
                        if (is != null) {
                            return createResponse("audio/mpeg", is);
                        }
                    } else {
                        // Online track stream resolution
                        StreamExtractor.CachedStream stream = StreamExtractor.getStreamUrl(trackId);
                        if (stream != null && stream.streamUrl != null) {
                            Map<String, String> headers = new HashMap<String, String>();
                            headers.put("Location", stream.streamUrl);
                            headers.put("Access-Control-Allow-Origin", "*");
                            return new WebResourceResponse(stream.mimeType, "UTF-8", 302, "Found", headers, new ByteArrayInputStream(new byte[0]));
                        }
                    }
                }

                // 7. State Persistence (Playlists with auto-imported folders, Themes, Volume, Equalizer)
                if (path.startsWith("/api/state/")) {
                    String key = path.substring(11);
                    if ("playlists".equals(key) || "playlists/".equals(key)) {
                        String folderPlaylists = LocalMediaScanner.getFolderPlaylistsJson(activity);
                        return createResponse(
                            "application/json",
                            new ByteArrayInputStream(folderPlaylists.getBytes(StandardCharsets.UTF_8))
                        );
                    }
                    SharedPreferences sp = activity.getSharedPreferences("AquaState", Context.MODE_PRIVATE);
                    String val = sp.getString(key, null);
                    if (val == null) {
                        val = "{}";
                    }
                    return createResponse(
                        "application/json",
                        new ByteArrayInputStream(val.getBytes(StandardCharsets.UTF_8))
                    );
                }

                // 8. Waveform Peaks
                if (path.startsWith("/api/waveform/")) {
                    org.json.JSONArray peaks = new org.json.JSONArray();
                    for (int i = 0; i < 64; i++) {
                        double val = 0.2 + 0.6 * Math.abs(Math.sin(i * 0.25));
                        peaks.put(Math.round(val * 100.0) / 100.0);
                    }
                    return createResponse(
                        "application/json",
                        new ByteArrayInputStream(peaks.toString().getBytes(StandardCharsets.UTF_8))
                    );
                }

                // 9. Access Control
                if (path.startsWith("/api/access/me")) {
                    JSONObject obj = new JSONObject();
                    obj.put("role", "admin");
                    obj.put("is_admin", true);
                    obj.put("access_granted", true);
                    obj.put("can_manage", true);
                    obj.put("session_valid", true);
                    obj.put("duration", "lifetime");
                    return createResponse(
                        "application/json",
                        new ByteArrayInputStream(obj.toString().getBytes(StandardCharsets.UTF_8))
                    );
                }

                if (path.startsWith("/api/access/sessions") || path.startsWith("/api/access/pending")) {
                    return createResponse(
                        "application/json",
                        new ByteArrayInputStream("[]".getBytes(StandardCharsets.UTF_8))
                    );
                }

                // 10. Sharing & Safe Folder
                if (path.startsWith("/api/sharing")) {
                    JSONObject obj = new JSONObject();
                    obj.put("enabled", false);
                    return createResponse(
                        "application/json",
                        new ByteArrayInputStream(obj.toString().getBytes(StandardCharsets.UTF_8))
                    );
                }

                if (path.startsWith("/api/safe-folder")) {
                    JSONObject obj = new JSONObject();
                    obj.put("status", "ok");
                    obj.put("folder", "");
                    return createResponse(
                        "application/json",
                        new ByteArrayInputStream(obj.toString().getBytes(StandardCharsets.UTF_8))
                    );
                }

                // 11. Smart Synchronized Lyrics Endpoint
                if (path.startsWith("/api/lyrics/")) {
                    String trackId = path.substring(12);
                    LocalMediaScanner.DeviceTrack track = LocalMediaScanner.getTrack(trackId);
                    String lrcContent = "";

                    if (track != null) {
                        lrcContent = LyricsFetcher.fetchSynchronous(
                            activity, trackId, track.title, track.artist, track.dataPath
                        );
                    }
                    if (lrcContent == null) lrcContent = "";

                    JSONObject obj = new JSONObject();
                    obj.put("status", "ok");
                    obj.put("lyrics", lrcContent);
                    obj.put("type", "lrc");
                    return createResponse(
                        "application/json",
                        new ByteArrayInputStream(obj.toString().getBytes(StandardCharsets.UTF_8))
                    );
                }

                // 12. Dominant Color Fallback
                if (path.contains("/dominant")) {
                    JSONObject obj = new JSONObject();
                    obj.put("color", "#8A2BE2");
                    return createResponse(
                        "application/json",
                        new ByteArrayInputStream(obj.toString().getBytes(StandardCharsets.UTF_8))
                    );
                }

                // 13. Keep Awake
                if (path.equals("/api/keep_awake")) {
                    JSONObject obj = new JSONObject();
                    obj.put("status", "ok");
                    return createResponse(
                        "application/json",
                        new ByteArrayInputStream(obj.toString().getBytes(StandardCharsets.UTF_8))
                    );
                }

                // 14. Native Safe Folder Downloads
                if (path.startsWith("/api/download/start/")) {
                    String videoId = path.substring("/api/download/start/".length());
                    if (videoId.contains("?")) videoId = videoId.substring(0, videoId.indexOf("?"));
                    JSONObject obj = NativeDownloadManager.getInstance(activity).startDownload(videoId);
                    return createResponse(
                        "application/json",
                        new ByteArrayInputStream(obj.toString().getBytes(StandardCharsets.UTF_8))
                    );
                }

                if (path.startsWith("/api/download/status/")) {
                    String videoId = path.substring("/api/download/status/".length());
                    if (videoId.contains("?")) videoId = videoId.substring(0, videoId.indexOf("?"));
                    JSONObject obj = NativeDownloadManager.getInstance(activity).getStatus(videoId);
                    return createResponse(
                        "application/json",
                        new ByteArrayInputStream(obj.toString().getBytes(StandardCharsets.UTF_8))
                    );
                }

                if (path.startsWith("/api/download/file/")) {
                    String idOrName = path.substring("/api/download/file/".length());
                    if (idOrName.contains("?")) idOrName = idOrName.substring(0, idOrName.indexOf("?"));
                    File file = NativeDownloadManager.getInstance(activity).findDownloadedFile(idOrName);
                    if (file != null && file.exists()) {
                        String mime = file.getName().endsWith(".webm") ? "audio/webm" : "audio/mp4";
                        return createResponse(mime, new java.io.FileInputStream(file));
                    }
                }

                if (path.equals("/api/downloads") || path.equals("/api/downloads/")) {
                    JSONObject obj = NativeDownloadManager.getInstance(activity).getDownloadsList();
                    return createResponse(
                        "application/json",
                        new ByteArrayInputStream(obj.toString().getBytes(StandardCharsets.UTF_8))
                    );
                }

                if (path.startsWith("/api/download/playlist/status/")) {
                    String plId = path.substring("/api/download/playlist/status/".length());
                    if (plId.contains("?")) plId = plId.substring(0, plId.indexOf("?"));
                    JSONObject obj = NativeDownloadManager.getInstance(activity).getPlaylistStatus(plId);
                    return createResponse(
                        "application/json",
                        new ByteArrayInputStream(obj.toString().getBytes(StandardCharsets.UTF_8))
                    );
                }

                if (path.startsWith("/api/download/playlist")) {
                    String plUrl = uri.getQueryParameter("url");
                    if (plUrl == null || plUrl.isEmpty()) {
                        plUrl = uri.getQueryParameter("id");
                    }
                    if (plUrl == null || plUrl.isEmpty()) {
                        plUrl = path.substring("/api/download/playlist".length());
                        if (plUrl.startsWith("/")) plUrl = plUrl.substring(1);
                    }

                    JSONObject obj = new JSONObject();
                    int queuedCount = 0;
                    String plTitle = "YouTube Playlist";
                    String plId = StreamExtractor.extractPlaylistId(plUrl);

                    try {
                        String plJsonStr = StreamExtractor.getPlaylist(plId);
                        JSONObject plData = new JSONObject(plJsonStr);
                        plTitle = plData.optString("playlist_title", "YouTube Playlist");
                        JSONArray tracks = plData.optJSONArray("results");
                        if (tracks != null) {
                            for (int i = 0; i < tracks.length(); i++) {
                                JSONObject t = tracks.optJSONObject(i);
                                if (t != null) {
                                    String tid = t.optString("id");
                                    if (!tid.isEmpty()) {
                                        NativeDownloadManager.getInstance(activity).startDownload(tid, plTitle);
                                        queuedCount++;
                                    }
                                }
                            }
                        }
                    } catch (Exception e) {
                        Log.e(TAG, "Error queuing playlist download: " + e.getMessage());
                    }

                    obj.put("status", "ok");
                    obj.put("playlist_id", plId);
                    obj.put("playlist_title", plTitle);
                    obj.put("total_tracks", queuedCount);
                    obj.put("message", "Queued " + queuedCount + " tracks from " + plTitle);

                    return createResponse(
                        "application/json",
                        new ByteArrayInputStream(obj.toString().getBytes(StandardCharsets.UTF_8))
                    );
                }
            } catch (Exception e) {
                Log.e(TAG, "Error intercepting " + path + ": " + e.getMessage());
            }

            return super.shouldInterceptRequest(view, request);
        }
    }

    public static class AquaChromeClient extends WebChromeClient {
        @Override
        public void onPermissionRequest(PermissionRequest request) {
            request.grant(request.getResources());
        }

        @Override
        public boolean onConsoleMessage(ConsoleMessage cm) {
            Log.d("AquaWebView", cm.message() + " (" + cm.sourceId() + ":" + cm.lineNumber() + ")");
            return super.onConsoleMessage(cm);
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        // Edge-to-edge dark translucent status & navigation bars
        Window window = getWindow();
        window.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS);
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        window.setStatusBarColor(Color.parseColor("#0F1015"));
        window.setNavigationBarColor(Color.parseColor("#0F1015"));

        setContentView(R.layout.activity_main);

        webView = findViewById(R.id.main_webview);

        setupWebView();
        checkPermissions();
        registerReceivers();

        // Start media service
        Intent serviceIntent = new Intent(this, AquaMediaService.class);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(serviceIntent);
        } else {
            startService(serviceIntent);
        }

        // Pre-scan local device audio
        LocalMediaScanner.scanTracks(this, false);

        // Load AquaMusic application via http://localhost/ to support Fetch API
        loadAquaMusicApp();

        // Handle open with audio file intent if launched with a file
        handleIncomingAudioIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIncomingAudioIntent(intent);
    }

    private void handleIncomingAudioIntent(Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        Uri uri = intent.getData();
        if (Intent.ACTION_VIEW.equals(action) && uri != null) {
            Log.i(TAG, "Opened with external audio intent: " + uri);
            String title = null;
            String artist = null;
            String album = "Local Audio";
            long durationMs = 0;
            MediaMetadataRetriever mmr = new MediaMetadataRetriever();
            try {
                mmr.setDataSource(this, uri);
                String t = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE);
                if (t != null && !t.trim().isEmpty()) title = t.trim();
                String a = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST);
                if (a != null && !a.trim().isEmpty()) artist = a.trim();
                String alb = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM);
                if (alb != null && !alb.trim().isEmpty()) album = alb.trim();
                String d = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
                if (d != null) durationMs = Long.parseLong(d);
            } catch (Exception ignored) {}
            finally {
                try { mmr.release(); } catch (Exception ignored) {}
            }

            // Fallback to ContentResolver OpenableColumns.DISPLAY_NAME or uri.getLastPathSegment
            if (title == null || title.isEmpty()) {
                String displayName = null;
                if ("content".equalsIgnoreCase(uri.getScheme())) {
                    try (android.database.Cursor cursor = getContentResolver().query(uri, new String[]{android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                        if (cursor != null && cursor.moveToFirst()) {
                            int idx = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
                            if (idx != -1) displayName = cursor.getString(idx);
                        }
                    } catch (Exception ignored) {}
                }
                if (displayName == null || displayName.isEmpty()) {
                    displayName = uri.getLastPathSegment();
                }
                if (displayName != null) {
                    int slash = displayName.lastIndexOf('/');
                    if (slash >= 0) displayName = displayName.substring(slash + 1);
                    int dot = displayName.lastIndexOf('.');
                    if (dot > 0) displayName = displayName.substring(0, dot);
                    if (displayName.contains(" - ")) {
                        String[] parts = displayName.split(" - ", 2);
                        if (artist == null || artist.isEmpty()) artist = parts[0].trim();
                        title = parts[1].trim();
                    } else {
                        title = displayName;
                    }
                }
            }

            if (title == null || title.isEmpty()) title = "Audio Track";
            if (artist == null || artist.isEmpty()) artist = "Local File";

            MusicTrack track = new MusicTrack();
            track.id = "ext_" + Math.abs(uri.toString().hashCode());
            track.title = title;
            track.artist = artist;
            track.album = album;
            track.audioUrl = uri.toString();
            track.durationMs = durationMs;
            track.isPlaying = true;
            track.themeColor = "#8A2BE2";

            Intent playIntent = new Intent(this, AquaMediaService.class);
            playIntent.setAction(AquaMediaService.ACTION_UPDATE_TRACK);
            playIntent.putExtra("track_json", track.toJson().toString());
            startService(playIntent);

            final String trackJson = track.toJson().toString();
            this.pendingExternalTrackJson = trackJson;
            dispatchExternalTrackToWeb(trackJson);
        }
    }

    public void dispatchExternalTrackToWeb(final String trackJson) {
        if (webView == null || trackJson == null) return;
        webView.post(new PushTrackToWebRunnable(this, trackJson));
        webView.postDelayed(new PushTrackToWebRunnable(this, trackJson), 600);
        webView.postDelayed(new PushTrackToWebRunnable(this, trackJson), 1500);
    }

    public static class PushTrackToWebRunnable implements Runnable {
        private final MainActivity activity;
        private final String trackJson;

        public PushTrackToWebRunnable(MainActivity activity, String trackJson) {
            this.activity = activity;
            this.trackJson = trackJson;
        }

        @Override
        public void run() {
            if (activity != null) {
                activity.runJs("(function() {\n" +
                               "  var t = " + trackJson + ";\n" +
                               "  if (!t) return;\n" +
                               "  if (!window.onlineTracks) window.onlineTracks = {};\n" +
                               "  window.onlineTracks[t.id] = t;\n" +
                               "  if (window.library && window.library.tracks) window.library.tracks[t.id] = t;\n" +
                               "  if (window.player) {\n" +
                               "    window.player.currentTrack = t;\n" +
                               "    if (typeof window.player.updateNowPlayingInfo === 'function') window.player.updateNowPlayingInfo(t);\n" +
                               "    if (typeof window.player.playTrack === 'function') window.player.playTrack(t, false);\n" +
                               "  }\n" +
                               "  if (window.mainApp && typeof window.mainApp.toggleNowPlayingPanel === 'function') {\n" +
                               "    window.mainApp.toggleNowPlayingPanel(true);\n" +
                               "  }\n" +
                               "})();");
            }
        }
    }

    @Override
    public void onBackPressed() {
        if (webView != null) {
            runJs("(function() {\n" +
                  "  // 1. Close Lyrics view if open\n" +
                  "  var lyr = document.getElementById('lyrics-panel');\n" +
                  "  if (lyr && (lyr.style.display !== 'none' || lyr.classList.contains('active'))) {\n" +
                  "    if (window.lyrics && typeof window.lyrics.toggle === 'function') {\n" +
                  "      window.lyrics.toggle();\n" +
                  "    } else {\n" +
                  "      lyr.style.display = 'none';\n" +
                  "    }\n" +
                  "    return;\n" +
                  "  }\n" +
                  "  // 2. Close Now Playing panel if open\n" +
                  "  var npPanel = document.getElementById('now-playing-panel');\n" +
                  "  if (npPanel && (npPanel.classList.contains('open') || npPanel.classList.contains('active'))) {\n" +
                  "    if (window.mainApp && typeof window.mainApp.toggleNowPlayingPanel === 'function') {\n" +
                  "      window.mainApp.toggleNowPlayingPanel(false);\n" +
                  "    } else {\n" +
                  "      npPanel.classList.remove('open', 'active');\n" +
                  "    }\n" +
                  "    return;\n" +
                  "  }\n" +
                  "  // 3. Close open modal dialogs\n" +
                  "  var openModal = document.querySelector('.modal.active, .modal.show, .modal-container.show, .modal[style*=\"display: flex\"], .modal[style*=\"display: block\"]');\n" +
                  "  if (openModal) {\n" +
                  "    if (window.modals && typeof window.modals.closeAll === 'function') window.modals.closeAll();\n" +
                  "    else if (window.dialog && typeof window.dialog.close === 'function') window.dialog.close();\n" +
                  "    else openModal.style.display = 'none';\n" +
                  "    return;\n" +
                  "  }\n" +
                  "  // 4. If in secondary view (online, albums, artists, etc.), return to songs\n" +
                  "  if (window.mainApp && window.mainApp.currentView && window.mainApp.currentView !== 'songs') {\n" +
                  "    window.mainApp.switchView('songs');\n" +
                  "    return;\n" +
                  "  }\n" +
                  "  // 5. Already at primary root view: minimize app to background\n" +
                  "  if (window.AndroidBridge && window.AndroidBridge.minimizeApp) {\n" +
                  "    window.AndroidBridge.minimizeApp();\n" +
                  "  }\n" +
                  "})();");
        } else {
            moveTaskToBack(true);
        }
    }

    private void setupWebView() {
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setAllowContentAccess(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(true);
        settings.setSupportZoom(false);

        // Inject Native Bridge
        webView.addJavascriptInterface(new WebAppInterface(this), "AndroidBridge");

        webView.setWebViewClient(new AquaWebClient(this));
        webView.setWebChromeClient(new AquaChromeClient());
    }

    private void loadAquaMusicApp() {
        webView.loadUrl("http://localhost/index.html");
    }

    public void injectAndroidIntegrationScript() {
        String script =
            "(function() {\n" +
            "  if (window.__aquaAndroidInjected) return;\n" +
            "  window.__aquaAndroidInjected = true;\n" +
            "  console.log('AquaMusic Android Bridge initialized with single native audio engine.');\n" +
            "\n" +
            "  // Intercept state saving to persist via AndroidBridge\n" +
            "  if (window.api) {\n" +
            "    var origSaveState = window.api.saveState;\n" +
            "    window.api.saveState = function(key, val) {\n" +
            "      if (window.AndroidBridge && window.AndroidBridge.saveState) {\n" +
            "        window.AndroidBridge.saveState(key, JSON.stringify(val));\n" +
            "      }\n" +
            "      if (origSaveState) return origSaveState.call(window.api, key, val);\n" +
            "      return Promise.resolve({status: 'ok'});\n" +
            "    };\n" +
            "  }\n" +
            "\n" +
            "  // Mute HTMLMediaElement and bridge to Android MediaPlayer cleanly\n" +
            "  var lastPlayedTrackId = null;\n" +
            "  var origAudioPlay = Audio.prototype.play;\n" +
            "  Audio.prototype.play = function() {\n" +
            "    this.muted = true;\n" +
            "    var res = origAudioPlay.apply(this, arguments);\n" +
            "    try {\n" +
            "      if (window.AndroidBridge) {\n" +
            "        var curTrack = (window.player && window.player.currentTrack) ? window.player.currentTrack : {};\n" +
            "        if (curTrack.id) {\n" +
            "          if (lastPlayedTrackId !== String(curTrack.id)) {\n" +
            "            lastPlayedTrackId = String(curTrack.id);\n" +
            "            var title = curTrack.title || (document.querySelector('#now-playing-title, .track-title, .song-name') ? document.querySelector('#now-playing-title, .track-title, .song-name').innerText : 'Aqua Track');\n" +
            "            var artist = curTrack.artist || (document.querySelector('#now-playing-artist, .track-artist, .artist-name') ? document.querySelector('#now-playing-artist, .track-artist, .artist-name').innerText : 'Aqua Artist');\n" +
            "            var album = curTrack.album || '';\n" +
            "            var durMs = (curTrack.duration_ms || (curTrack.duration ? curTrack.duration * 1000 : 0)) || (this.duration ? this.duration * 1000 : 0);\n" +
            "            var audioUrl = this.src || ('/api/stream/' + (curTrack.id || ''));\n" +
            "            var cover = curTrack.art_url || curTrack.thumbnail || ('/api/art/' + (curTrack.id || ''));\n" +
            "            var themeColor = getComputedStyle(document.documentElement).getPropertyValue('--theme-accent') || '#8A2BE2';\n" +
            "            var lyrics = (window.lyrics && window.lyrics.currentLrc) ? window.lyrics.currentLrc : (curTrack.lyrics || curTrack.lrc || curTrack.plainLyrics || curTrack.syncedLyrics || '');\n" +
            "\n" +
            "            var trackData = JSON.stringify({\n" +
            "              id: String(curTrack.id),\n" +
            "              title: String(title).trim(),\n" +
            "              artist: String(artist).trim(),\n" +
            "              album: String(album).trim(),\n" +
            "              durationMs: Math.round(durMs),\n" +
            "              audioUrl: audioUrl,\n" +
            "              coverArtUrl: cover,\n" +
            "              lrcLyrics: lyrics,\n" +
            "              themeColor: themeColor.trim(),\n" +
            "              isPlaying: true\n" +
            "            });\n" +
            "            window.AndroidBridge.playTrack(trackData);\n" +
            "          } else {\n" +
            "            window.AndroidBridge.resume();\n" +
            "          }\n" +
            "        }\n" +
            "      }\n" +
            "    } catch(e) { console.error(e); }\n" +
            "    return res;\n" +
            "  };\n" +
            "\n" +
            "  var origAudioPause = Audio.prototype.pause;\n" +
            "  Audio.prototype.pause = function() {\n" +
            "    var res = origAudioPause.apply(this, arguments);\n" +
            "    try {\n" +
            "      if (window.AndroidBridge) window.AndroidBridge.pause();\n" +
            "    } catch(e) {}\n" +
            "    return res;\n" +
            "  };\n" +
            "\n" +
            "  // Wire native progress updates into web UI without duplicate audio\n" +
            "  if (window.player) {\n" +
            "    if (window.player.audioA) window.player.audioA.muted = true;\n" +
            "    if (window.player.audioB) window.player.audioB.muted = true;\n" +
            "    window.player.onNativeProgress = function(posMs, durMs) {\n" +
            "      if (window.player && window.player.isUserSeeking) return;\n" +
            "      var sec = posMs / 1000.0;\n" +
            "      var totalSec = durMs / 1000.0;\n" +
            "      var lblCurrent = document.getElementById('time-current');\n" +
            "      var lblTotal = document.getElementById('time-total');\n" +
            "      var lblDuration = document.getElementById('time-duration');\n" +
            "      var lyrElapsed = document.getElementById('lyrics-time-elapsed');\n" +
            "      var lyrRemain = document.getElementById('lyrics-time-remaining');\n" +
            "      var timelineFill = document.getElementById('timeline-slider-fill');\n" +
            "      var timelineHandle = document.getElementById('timeline-slider-handle');\n" +
            "      function fmt(s) {\n" +
            "        var m = Math.floor(s / 60);\n" +
            "        var rem = Math.floor(s % 60);\n" +
            "        return m + ':' + (rem < 10 ? '0' : '') + rem;\n" +
            "      }\n" +
            "      if (lblCurrent) lblCurrent.textContent = fmt(sec);\n" +
            "      if (lblTotal && totalSec > 0) lblTotal.textContent = fmt(totalSec);\n" +
            "      if (lblDuration && totalSec > 0) lblDuration.textContent = fmt(totalSec);\n" +
            "      if (lyrElapsed) lyrElapsed.textContent = fmt(sec);\n" +
            "      if (lyrRemain && totalSec > 0) lyrRemain.textContent = '-' + fmt(Math.max(0, totalSec - sec));\n" +
            "      if (timelineFill && totalSec > 0) {\n" +
            "        var pct = Math.min(100, Math.max(0, (sec / totalSec) * 100));\n" +
            "        timelineFill.style.width = pct + '%';\n" +
            "        if (timelineHandle) timelineHandle.style.left = pct + '%';\n" +
            "      }\n" +
            "      if (window.waveformSeekbar && totalSec > 0) {\n" +
            "        window.waveformSeekbar.updateProgress(sec / totalSec);\n" +
            "      }\n" +
            "      if (window.lyrics && typeof window.lyrics.update === 'function') {\n" +
            "        window.lyrics.update(sec);\n" +
            "      }\n" +
            "    };\n" +
            "  }\n" +
            "\n" +
            "  // Remove LAN sharing & guest access elements from APK\n" +
            "  var sharingElements = ['#section-admin-sharing', '#btn-sharing-toggle', '#modal-sharing', '#modal-access-request', '#nav-item-sharing', '.admin-sharing-badge', '#btn-fullscreen-toggle', '#btn-lyrics-fullscreen', '#btn-toggle-panel'];\n" +
            "  sharingElements.forEach(function(sel) {\n" +
            "    document.querySelectorAll(sel).forEach(function(el) { el.style.display = 'none'; });\n" +
            "  });\n" +
            "})();";
        runJs(script);
    }

    public void runJs(String script) {
        if (webView != null) {
            webView.evaluateJavascript(script, null);
        }
    }

    private void checkPermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            String[] perms = new String[]{
                Manifest.permission.POST_NOTIFICATIONS,
                Manifest.permission.READ_MEDIA_AUDIO
            };
            boolean needReq = false;
            for (int i = 0; i < perms.length; i++) {
                if (checkSelfPermission(perms[i]) != PackageManager.PERMISSION_GRANTED) {
                    needReq = true;
                    break;
                }
            }
            if (needReq) {
                requestPermissions(perms, 101);
            }
        } else {
            List<String> permsList = new ArrayList<String>();
            if (checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                permsList.add(Manifest.permission.READ_EXTERNAL_STORAGE);
            }
            if (checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                permsList.add(Manifest.permission.WRITE_EXTERNAL_STORAGE);
            }
            if (!permsList.isEmpty()) {
                requestPermissions(permsList.toArray(new String[0]), 101);
            } else {
                NativeDownloadManager.getInstance(this).migrateExternalFiles();
            }
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == 101) {
            // Permission granted: migrate downloads, force refresh MediaStore scan and reload web library
            NativeDownloadManager.getInstance(this).migrateExternalFiles();
            LocalMediaScanner.scanTracks(this, true);
            runJs("if (window.library && window.library.reload) window.library.reload(); else if (window.library && window.library.load) window.library.load();");
        }
    }

    private void registerReceivers() {
        screenReceiver = new ScreenReceiver();
        IntentFilter screenFilter = new IntentFilter();
        screenFilter.addAction(Intent.ACTION_SCREEN_OFF);
        screenFilter.addAction(Intent.ACTION_SCREEN_ON);
        registerReceiver(screenReceiver, screenFilter);

        webActionReceiver = new WebActionReceiver(this);
        IntentFilter actionFilter = new IntentFilter();
        actionFilter.addAction("com.aquamusic.app.WEB_ACTION");
        actionFilter.addAction(AquaMediaService.BROADCAST_PROGRESS_TICK);
        registerReceiver(webActionReceiver, actionFilter, Context.RECEIVER_EXPORTED);
    }


    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (screenReceiver != null) {
            try { unregisterReceiver(screenReceiver); } catch (Exception ignored) {}
        }
        if (webActionReceiver != null) {
            try { unregisterReceiver(webActionReceiver); } catch (Exception ignored) {}
        }
    }
}
