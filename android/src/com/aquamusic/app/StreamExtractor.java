package com.aquamusic.app;

import android.util.Log;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Standalone YouTube Innertube search and direct audio stream extraction engine.
 * Tailored directly into the AquaMusic APK without requiring external desktop servers.
 * Resolves searches, track metadata, and unthrottled direct audio stream URLs.
 */
public class StreamExtractor {

    private static final String TAG = "StreamExtractor";

    private static final String SEARCH_ENDPOINT = "https://www.youtube.com/youtubei/v1/search";
    private static final String PLAYER_ENDPOINT = "https://www.youtube.com/youtubei/v1/player";

    private static final String IOS_USER_AGENT = "com.google.ios.youtube/21.02.3 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)";
    private static final String ANDROID_USER_AGENT = "com.google.android.youtube/21.02.35 (Linux; U; Android 11) gzip";
    private static final String WEB_USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36";

    // Caching
    private static final Map<String, CachedStream> streamCache = new ConcurrentHashMap<String, CachedStream>();
    private static final Map<String, CachedSearch> searchCache = new ConcurrentHashMap<String, CachedSearch>();
    private static final long STREAM_TTL_MS = 15 * 60 * 1000L; // 15 minutes
    private static final long SEARCH_TTL_MS = 5 * 60 * 1000L;  // 5 minutes

    public static class CachedStream {
        public String videoId;
        public String streamUrl;
        public String mimeType;
        public int bitrate;
        public long durationSec;
        public String title;
        public String artist;
        public long cachedAt;

        public CachedStream(String videoId, String streamUrl, String mimeType, int bitrate, long durationSec) {
            this(videoId, streamUrl, mimeType, bitrate, durationSec, "", "");
        }

        public CachedStream(String videoId, String streamUrl, String mimeType, int bitrate, long durationSec, String title, String artist) {
            this.videoId = videoId;
            this.streamUrl = streamUrl;
            this.mimeType = mimeType;
            this.bitrate = bitrate;
            this.durationSec = durationSec;
            this.title = title;
            this.artist = artist;
            this.cachedAt = System.currentTimeMillis();
        }

        public boolean isExpired() {
            return (System.currentTimeMillis() - cachedAt) > STREAM_TTL_MS;
        }
    }

    public static class CachedSearch {
        public String jsonResponse;
        public long cachedAt;

        public CachedSearch(String jsonResponse) {
            this.jsonResponse = jsonResponse;
            this.cachedAt = System.currentTimeMillis();
        }

        public boolean isExpired() {
            return (System.currentTimeMillis() - cachedAt) > SEARCH_TTL_MS;
        }
    }

    /**
     * Search YouTube via Innertube WEB client JSON API.
     * Returns a JSON string matching AquaMusic's {type: "search", query: "...", results: [...]}.
     */
    public static String search(String query, int maxResults) {
        if (query == null || query.trim().isEmpty()) {
            return "{\"type\":\"search\",\"query\":\"\",\"results\":[]}";
        }
        query = query.trim();

        // 1. YouTube Playlist URLs (e.g. https://www.youtube.com/playlist?list=PL...)
        if (isPlaylistUrl(query)) {
            return getPlaylist(extractPlaylistId(query));
        }

        // 2. Direct single video URLs (e.g. https://youtu.be/xxx or watch?v=xxx)
        if (isVideoUrl(query)) {
            String vid = extractVideoId(query);
            JSONObject singleTrack = getTrackInfo(vid);
            JSONArray arr = new JSONArray();
            if (singleTrack != null) arr.put(singleTrack);
            JSONObject out = new JSONObject();
            try {
                out.put("type", "track");
                out.put("query", query);
                out.put("results", arr);
                return out.toString();
            } catch (Exception ignored) {}
        }

        String cacheKey = query.toLowerCase() + ":" + maxResults;
        CachedSearch cached = searchCache.get(cacheKey);
        if (cached != null && !cached.isExpired()) {
            return cached.jsonResponse;
        }

        try {
            JSONObject clientObj = new JSONObject();
            clientObj.put("clientName", "WEB");
            clientObj.put("clientVersion", "2.20240101.00.00");
            clientObj.put("hl", "en");
            clientObj.put("gl", "US");

            JSONObject contextObj = new JSONObject();
            contextObj.put("client", clientObj);

            JSONObject payload = new JSONObject();
            payload.put("context", contextObj);
            payload.put("query", query);

            String responseStr = executeHttpPost(SEARCH_ENDPOINT, payload.toString(), WEB_USER_AGENT);
            if (responseStr == null || responseStr.isEmpty()) {
                return "{\"type\":\"search\",\"query\":\"" + escapeJson(query) + "\",\"results\":[]}";
            }

            JSONObject respJson = new JSONObject(responseStr);
            JSONArray resultsArray = parseInnertubeSearchResults(respJson, maxResults);

            JSONObject output = new JSONObject();
            output.put("type", "search");
            output.put("query", query);
            output.put("results", resultsArray);

            String finalJson = output.toString();
            searchCache.put(cacheKey, new CachedSearch(finalJson));
            return finalJson;
        } catch (Exception e) {
            Log.e(TAG, "Search failed for query: " + query, e);
            return "{\"type\":\"search\",\"query\":\"" + escapeJson(query) + "\",\"results\":[],\"error\":\"" + escapeJson(e.getMessage()) + "\"}";
        }
    }

    /**
     * Resolve direct unthrottled audio stream URL for a given YouTube video ID.
     * Uses Innertube ANDROID player endpoint (format 140 M4A preferred, format 18 muxed mp4 fallback).
     * ANDROID client URLs support unlimited range requests unlike iOS client (1MB CDN limit).
     */
    public static CachedStream getStreamUrl(String videoId) {
        if (videoId == null || videoId.isEmpty()) return null;

        // Strip full URLs if passed by mistake
        videoId = extractVideoId(videoId);

        CachedStream cached = streamCache.get(videoId);
        if (cached != null && !cached.isExpired()) {
            return cached;
        }

        try {
            JSONObject clientObj = new JSONObject();
            clientObj.put("clientName", "ANDROID");
            clientObj.put("clientVersion", "21.02.35");
            clientObj.put("androidSdkVersion", 30);
            clientObj.put("userAgent", ANDROID_USER_AGENT);
            clientObj.put("osName", "Android");
            clientObj.put("osVersion", "11");
            clientObj.put("hl", "en");
            clientObj.put("gl", "US");

            JSONObject contextObj = new JSONObject();
            contextObj.put("client", clientObj);

            JSONObject payload = new JSONObject();
            payload.put("context", contextObj);
            payload.put("videoId", videoId);

            String responseStr = executeHttpPost(PLAYER_ENDPOINT, payload.toString(), ANDROID_USER_AGENT);
            if (responseStr == null || responseStr.isEmpty()) {
                return null;
            }

            JSONObject respJson = new JSONObject(responseStr);
            JSONObject streamingData = respJson.optJSONObject("streamingData");
            if (streamingData == null) {
                Log.w(TAG, "No streamingData in player response for: " + videoId);
                return null;
            }

            JSONObject videoDetails = respJson.optJSONObject("videoDetails");
            String resolvedTitle = "";
            String resolvedAuthor = "";
            if (videoDetails != null) {
                resolvedTitle = videoDetails.optString("title", "");
                resolvedAuthor = videoDetails.optString("author", "");
            }

            String bestUrl = null;
            String bestMime = "audio/mp4";
            int bestBitrate = 0;
            long durationSec = (videoDetails != null) ? videoDetails.optLong("lengthSeconds", 0) : 0;

            // Check both adaptiveFormats and formats arrays
            JSONArray adaptiveFormats = streamingData.optJSONArray("adaptiveFormats");
            JSONArray muxedFormats = streamingData.optJSONArray("formats");

            // First try adaptive audio-only formats
            if (adaptiveFormats != null) {
                for (int i = 0; i < adaptiveFormats.length(); i++) {
                    JSONObject f = adaptiveFormats.optJSONObject(i);
                    if (f == null) continue;
                    String mime = f.optString("mimeType", "");
                    if (!mime.contains("audio")) continue;
                    String url = f.optString("url", "");
                    if (url.isEmpty()) continue;
                    int itag = f.optInt("itag", 0);
                    int bitrate = f.optInt("bitrate", 0);
                    if (itag == 140 || bitrate > bestBitrate) {
                        bestUrl = url;
                        bestMime = mime;
                        bestBitrate = bitrate;
                        if (f.has("approxDurationMs")) {
                            durationSec = f.optLong("approxDurationMs") / 1000L;
                        }
                        if (itag == 140) break;
                    }
                }
            }

            // Fallback to muxed formats (format 18 from ANDROID client)
            if (bestUrl == null && muxedFormats != null) {
                for (int i = 0; i < muxedFormats.length(); i++) {
                    JSONObject f = muxedFormats.optJSONObject(i);
                    if (f == null) continue;
                    String url = f.optString("url", "");
                    if (url.isEmpty()) continue;
                    int itag = f.optInt("itag", 0);
                    String mime = f.optString("mimeType", "");
                    int bitrate = f.optInt("bitrate", 0);
                    // Prefer itag 18 (360p mp4 with AAC audio)
                    if (itag == 18 || bitrate > bestBitrate) {
                        bestUrl = url;
                        bestMime = "audio/mp4"; // MediaPlayer will extract audio from muxed mp4
                        bestBitrate = bitrate;
                        if (f.has("approxDurationMs")) {
                            durationSec = f.optLong("approxDurationMs") / 1000L;
                        }
                        if (itag == 18) break;
                    }
                }
            }

            if (bestUrl != null) {
                CachedStream stream = new CachedStream(videoId, bestUrl, bestMime, bestBitrate, durationSec, resolvedTitle, resolvedAuthor);
                streamCache.put(videoId, stream);
                Log.i(TAG, "Successfully extracted direct audio stream for " + videoId + " (" + resolvedTitle + " by " + resolvedAuthor + ", bitrate=" + bestBitrate + ")");
                return stream;
            }
        } catch (Exception e) {
            Log.e(TAG, "Error resolving stream for video: " + videoId, e);
        }
        return null;
    }

    /**
     * Get track metadata info object for a given video ID.
     */
    public static JSONObject getTrackInfo(String videoId) {
        videoId = extractVideoId(videoId);
        JSONObject obj = new JSONObject();
        try {
            CachedStream stream = getStreamUrl(videoId);
            String title = (stream != null && stream.title != null && !stream.title.isEmpty()) ? stream.title : ("Online Track (" + videoId + ")");
            String artist = (stream != null && stream.artist != null && !stream.artist.isEmpty()) ? stream.artist : "YouTube Music";
            obj.put("id", videoId);
            obj.put("title", title);
            obj.put("artist", artist);
            obj.put("album", "AquaMusic Online");
            obj.put("duration", stream != null ? stream.durationSec : 180);
            obj.put("duration_str", formatDuration(stream != null ? stream.durationSec : 180));
            obj.put("thumbnail", "https://i.ytimg.com/vi/" + videoId + "/hqdefault.jpg");
            obj.put("is_online", true);
            obj.put("stream_url", "/api/stream/" + videoId);
        } catch (Exception ignored) {}
        return obj;
    }

    private static JSONArray parseInnertubeSearchResults(JSONObject data, int maxResults) {
        JSONArray results = new JSONArray();
        try {
            JSONObject contents = data.optJSONObject("contents");
            if (contents == null) return results;
            JSONObject twoCol = contents.optJSONObject("twoColumnSearchResultsRenderer");
            if (twoCol == null) return results;
            JSONObject primary = twoCol.optJSONObject("primaryContents");
            if (primary == null) return results;
            JSONObject sectionList = primary.optJSONObject("sectionListRenderer");
            if (sectionList == null) return results;
            JSONArray secContents = sectionList.optJSONArray("contents");
            if (secContents == null) return results;

            for (int s = 0; s < secContents.length(); s++) {
                JSONObject sec = secContents.optJSONObject(s);
                if (sec == null) continue;
                JSONObject itemSection = sec.optJSONObject("itemSectionRenderer");
                if (itemSection == null) continue;
                JSONArray items = itemSection.optJSONArray("contents");
                if (items == null) continue;

                for (int i = 0; i < items.length(); i++) {
                    JSONObject item = items.optJSONObject(i);
                    if (item == null) continue;
                    JSONObject vr = item.optJSONObject("videoRenderer");
                    if (vr == null) continue;

                    String vid = vr.optString("videoId", "");
                    if (vid.isEmpty()) continue;

                    String title = "";
                    JSONObject titleObj = vr.optJSONObject("title");
                    if (titleObj != null) {
                        JSONArray runs = titleObj.optJSONArray("runs");
                        if (runs != null && runs.length() > 0) {
                            StringBuilder sb = new StringBuilder();
                            for (int r = 0; r < runs.length(); r++) {
                                sb.append(runs.getJSONObject(r).optString("text", ""));
                            }
                            title = sb.toString();
                        }
                    }
                    if (title.isEmpty()) title = "Unknown Title";

                    String artist = "";
                    JSONObject ownerObj = vr.optJSONObject("ownerText");
                    if (ownerObj != null) {
                        JSONArray runs = ownerObj.optJSONArray("runs");
                        if (runs != null && runs.length() > 0) {
                            StringBuilder sb = new StringBuilder();
                            for (int r = 0; r < runs.length(); r++) {
                                sb.append(runs.getJSONObject(r).optString("text", ""));
                            }
                            artist = sb.toString();
                        }
                    }
                    if (artist.isEmpty()) artist = "Unknown Artist";

                    String durationStr = "0:00";
                    JSONObject lengthObj = vr.optJSONObject("lengthText");
                    if (lengthObj != null) {
                        durationStr = lengthObj.optString("simpleText", "0:00");
                    }
                    long durationSec = parseDurationSeconds(durationStr);

                    String thumb = "https://i.ytimg.com/vi/" + vid + "/hqdefault.jpg";
                    JSONObject thumbObj = vr.optJSONObject("thumbnail");
                    if (thumbObj != null) {
                        JSONArray thumbs = thumbObj.optJSONArray("thumbnails");
                        if (thumbs != null && thumbs.length() > 0) {
                            thumb = thumbs.getJSONObject(thumbs.length() - 1).optString("url", thumb);
                        }
                    }

                    JSONObject track = new JSONObject();
                    track.put("id", vid);
                    track.put("title", title);
                    track.put("artist", artist);
                    track.put("album", "YouTube");
                    track.put("duration", durationSec);
                    track.put("duration_str", durationStr);
                    track.put("duration_fmt", durationStr);
                    track.put("thumbnail", thumb);
                    track.put("url", "https://music.youtube.com/watch?v=" + vid);
                    track.put("webpage_url", "https://www.youtube.com/watch?v=" + vid);
                    track.put("is_online", true);

                    results.put(track);
                    if (results.length() >= maxResults) break;
                }
                if (results.length() >= maxResults) break;
            }
        } catch (Exception e) {
            Log.e(TAG, "Error parsing search results", e);
        }
        return results;
    }

    private static String executeHttpPost(String endpoint, String postData, String userAgent) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(endpoint);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setRequestProperty("User-Agent", userAgent);
            conn.setDoOutput(true);
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(12000);

            try (OutputStream os = conn.getOutputStream()) {
                os.write(postData.getBytes(StandardCharsets.UTF_8));
            }

            int code = conn.getResponseCode();
            if (code >= 200 && code < 300) {
                InputStream is = conn.getInputStream();
                BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8));
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = br.readLine()) != null) {
                    sb.append(line);
                }
                return sb.toString();
            } else {
                Log.w(TAG, "HTTP error " + code + " from " + endpoint);
            }
        } catch (Exception e) {
            Log.e(TAG, "HTTP POST failed: " + endpoint, e);
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
        return null;
    }

    public static String extractVideoId(String input) {
        if (input == null) return "";
        input = input.trim();
        if (input.length() == 11 && !input.contains("/") && !input.contains("?")) {
            return input;
        }
        Pattern p = Pattern.compile("(?:v=|/watch\\?v=|/embed/|/v/|youtu\\.be/|/shorts/)([a-zA-Z0-9_-]{11})");
        Matcher m = p.matcher(input);
        if (m.find()) {
            return m.group(1);
        }
        return input;
    }

    private static long parseDurationSeconds(String text) {
        if (text == null || text.isEmpty()) return 0;
        String[] parts = text.split(":");
        try {
            if (parts.length == 2) {
                return Long.parseLong(parts[0]) * 60 + Long.parseLong(parts[1]);
            } else if (parts.length == 3) {
                return Long.parseLong(parts[0]) * 3600 + Long.parseLong(parts[1]) * 60 + Long.parseLong(parts[2]);
            } else {
                return Long.parseLong(parts[0]);
            }
        } catch (Exception ignored) {}
        return 0;
    }

    private static String formatDuration(long seconds) {
        long m = seconds / 60;
        long s = seconds % 60;
        return String.format("%d:%02d", m, s);
    }

    public static boolean isPlaylistUrl(String url) {
        if (url == null) return false;
        return url.contains("list=") || url.contains("/playlist");
    }

    public static String extractPlaylistId(String input) {
        if (input == null) return "";
        input = input.trim();
        Pattern p = Pattern.compile("(?:list=)([a-zA-Z0-9_-]+)");
        Matcher m = p.matcher(input);
        if (m.find()) {
            return m.group(1);
        }
        return input;
    }

    public static boolean isVideoUrl(String url) {
        if (url == null) return false;
        return url.contains("watch?v=") || url.contains("youtu.be/") || url.contains("/shorts/") || url.contains("/v/") || url.contains("/embed/");
    }

    public static String getPlaylist(String playlistId) {
        if (playlistId == null || playlistId.trim().isEmpty()) {
            return "{\"type\":\"playlist\",\"query\":\"\",\"results\":[],\"playlist_title\":\"Playlist\",\"total_tracks\":0}";
        }
        playlistId = extractPlaylistId(playlistId);
        String url = "https://www.youtube.com/playlist?list=" + playlistId;

        HttpURLConnection conn = null;
        try {
            URL u = new URL(url);
            conn = (HttpURLConnection) u.openConnection();
            conn.setRequestMethod("GET");
            conn.setRequestProperty("User-Agent", WEB_USER_AGENT);
            conn.setRequestProperty("Accept-Language", "en-US,en;q=0.9");
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(15000);

            int code = conn.getResponseCode();
            if (code >= 200 && code < 300) {
                BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8));
                StringBuilder html = new StringBuilder();
                String line;
                while ((line = br.readLine()) != null) {
                    html.append(line);
                }
                String pageHtml = html.toString();

                // Extract ytInitialData JSON
                String jsonStr = null;
                Pattern pData = Pattern.compile("var ytInitialData\\s*=\\s*(\\{.+?\\});<\\/script>");
                Matcher mData = pData.matcher(pageHtml);
                if (mData.find()) {
                    jsonStr = mData.group(1);
                } else {
                    Pattern pAlt = Pattern.compile("ytInitialData\\s*=\\s*(\\{.+?\\});");
                    Matcher mAlt = pAlt.matcher(pageHtml);
                    if (mAlt.find()) {
                        jsonStr = mAlt.group(1);
                    }
                }

                if (jsonStr == null) {
                    Log.w(TAG, "ytInitialData not found in playlist HTML for " + playlistId);
                    return "{\"type\":\"playlist\",\"query\":\"" + escapeJson(url) + "\",\"results\":[],\"playlist_title\":\"Playlist\",\"total_tracks\":0}";
                }

                JSONObject root = new JSONObject(jsonStr);

                // Extract playlist title
                String playlistTitle = "YouTube Playlist";
                JSONObject metadata = root.optJSONObject("metadata");
                if (metadata != null) {
                    JSONObject plMeta = metadata.optJSONObject("playlistMetadataRenderer");
                    if (plMeta != null) {
                        playlistTitle = plMeta.optString("title", playlistTitle);
                    }
                }
                if ("YouTube Playlist".equals(playlistTitle)) {
                    Pattern pTitle = Pattern.compile("<title>(.*?)(?: - YouTube)?<\\/title>");
                    Matcher mTitle = pTitle.matcher(pageHtml);
                    if (mTitle.find()) {
                        playlistTitle = mTitle.group(1).replace(" - YouTube", "").trim();
                    }
                }

                JSONArray results = new JSONArray();

                // 1. Modern YouTube lockupViewModel extraction
                List<JSONObject> lockupModels = new ArrayList<JSONObject>();
                collectJsonObjects(root, "lockupViewModel", lockupModels);

                for (JSONObject lm : lockupModels) {
                    String vid = lm.optString("contentId", "");
                    String cType = lm.optString("contentType", "");
                    if (vid.isEmpty() || (!cType.isEmpty() && !"LOCKUP_CONTENT_TYPE_VIDEO".equals(cType))) continue;

                    JSONObject meta = lm.optJSONObject("metadata");
                    JSONObject lockupMeta = (meta != null) ? meta.optJSONObject("lockupMetadataViewModel") : null;
                    String title = "Track";
                    if (lockupMeta != null) {
                        JSONObject titleObj = lockupMeta.optJSONObject("title");
                        if (titleObj != null) title = titleObj.optString("content", title);
                    }

                    String artist = "YouTube Music";
                    if (lockupMeta != null) {
                        JSONObject innerMeta = lockupMeta.optJSONObject("metadata");
                        if (innerMeta != null) {
                            JSONObject contentMeta = innerMeta.optJSONObject("contentMetadataViewModel");
                            if (contentMeta != null) {
                                JSONArray rows = contentMeta.optJSONArray("metadataRows");
                                if (rows != null) {
                                    for (int r = 0; r < rows.length(); r++) {
                                        JSONObject row = rows.optJSONObject(r);
                                        if (row == null) continue;
                                        JSONArray parts = row.optJSONArray("metadataParts");
                                        if (parts != null) {
                                            for (int p = 0; p < parts.length(); p++) {
                                                JSONObject part = parts.optJSONObject(p);
                                                if (part == null) continue;
                                                JSONObject textObj = part.optJSONObject("text");
                                                if (textObj != null) {
                                                    String text = textObj.optString("content", "");
                                                    if (!text.isEmpty() && !text.contains("views") && !text.contains("ago") && !text.contains("streamed")) {
                                                        artist = text;
                                                        break;
                                                    }
                                                }
                                            }
                                        }
                                        if (!"YouTube Music".equals(artist)) break;
                                    }
                                }
                            }
                        }
                    }

                    JSONObject track = new JSONObject();
                    track.put("id", vid);
                    track.put("title", title);
                    track.put("artist", artist);
                    track.put("album", playlistTitle);
                    track.put("duration", 210);
                    track.put("duration_str", "3:30");
                    track.put("duration_fmt", "3:30");
                    track.put("thumbnail", "https://i.ytimg.com/vi/" + vid + "/hqdefault.jpg");
                    track.put("url", "https://music.youtube.com/watch?v=" + vid);
                    track.put("webpage_url", "https://www.youtube.com/watch?v=" + vid);
                    track.put("playlist_index", results.length() + 1);
                    track.put("is_online", true);

                    results.put(track);
                }

                // 2. Legacy playlistVideoRenderer fallback
                if (results.length() == 0) {
                    List<JSONObject> vrModels = new ArrayList<JSONObject>();
                    collectJsonObjects(root, "playlistVideoRenderer", vrModels);
                    for (JSONObject vr : vrModels) {
                        String vid = vr.optString("videoId", "");
                        if (vid.isEmpty()) continue;

                        String title = "Track";
                        JSONObject titleObj = vr.optJSONObject("title");
                        if (titleObj != null) {
                            JSONArray runs = titleObj.optJSONArray("runs");
                            if (runs != null && runs.length() > 0) {
                                StringBuilder sb = new StringBuilder();
                                for (int r = 0; r < runs.length(); r++) {
                                    sb.append(runs.getJSONObject(r).optString("text", ""));
                                }
                                title = sb.toString();
                            } else {
                                title = titleObj.optString("simpleText", title);
                            }
                        }

                        String artist = "YouTube Music";
                        JSONObject ownerObj = vr.optJSONObject("shortBylineText");
                        if (ownerObj != null) {
                            JSONArray runs = ownerObj.optJSONArray("runs");
                            if (runs != null && runs.length() > 0) {
                                artist = runs.getJSONObject(0).optString("text", artist);
                            }
                        }

                        String durationStr = "0:00";
                        JSONObject lenObj = vr.optJSONObject("lengthText");
                        if (lenObj != null) durationStr = lenObj.optString("simpleText", "0:00");

                        JSONObject track = new JSONObject();
                        track.put("id", vid);
                        track.put("title", title);
                        track.put("artist", artist);
                        track.put("album", playlistTitle);
                        track.put("duration", parseDurationSeconds(durationStr));
                        track.put("duration_str", durationStr);
                        track.put("duration_fmt", durationStr);
                        track.put("thumbnail", "https://i.ytimg.com/vi/" + vid + "/hqdefault.jpg");
                        track.put("url", "https://music.youtube.com/watch?v=" + vid);
                        track.put("webpage_url", "https://www.youtube.com/watch?v=" + vid);
                        track.put("playlist_index", results.length() + 1);
                        track.put("is_online", true);

                        results.put(track);
                    }
                }

                JSONObject out = new JSONObject();
                out.put("type", "playlist");
                out.put("query", url);
                out.put("playlist_title", playlistTitle);
                out.put("playlist_id", playlistId);
                out.put("total_tracks", results.length());
                out.put("results", results);

                Log.i(TAG, "Extracted playlist: " + playlistTitle + " (" + results.length() + " tracks)");
                return out.toString();
            }
        } catch (Exception e) {
            Log.e(TAG, "Error extracting playlist " + playlistId, e);
        } finally {
            if (conn != null) conn.disconnect();
        }
        return "{\"type\":\"playlist\",\"query\":\"" + escapeJson(url) + "\",\"results\":[],\"playlist_title\":\"Playlist\",\"total_tracks\":0}";
    }

    private static void collectJsonObjects(Object json, String targetKey, List<JSONObject> results) {
        if (json instanceof JSONObject) {
            JSONObject obj = (JSONObject) json;
            if (obj.has(targetKey)) {
                JSONObject target = obj.optJSONObject(targetKey);
                if (target != null) results.add(target);
            }
            Iterator<String> keys = obj.keys();
            while (keys.hasNext()) {
                collectJsonObjects(obj.opt(keys.next()), targetKey, results);
            }
        } else if (json instanceof JSONArray) {
            JSONArray arr = (JSONArray) json;
            for (int i = 0; i < arr.length(); i++) {
                collectJsonObjects(arr.opt(i), targetKey, results);
            }
        }
    }

    private static String escapeJson(String s) {
        if (s == null) return "";
        return s.replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "");
    }
}

