package com.aquamusic.app;

import org.json.JSONObject;
import java.io.Serializable;

/**
 * Encapsulates track information, playback status, theme styling,
 * and synchronized lyrics for AquaMusic.
 */
public class MusicTrack implements Serializable {
    private static final long serialVersionUID = 1L;

    public String id = "";
    public String title = "AquaMusic";
    public String artist = "AquaMusic Audio Engine";
    public String album = "High Fidelity";
    public String audioUrl = "";
    public String coverArtUrl = "";
    public long durationMs = 0;
    public long currentPositionMs = 0;
    public boolean isPlaying = false;
    public String lrcLyrics = "";
    public String themeColor = "#8A2BE2"; // Default Aqua Violet
    public String codec = "MP3";
    public int bitrate = 320;

    public MusicTrack() {}

    public static MusicTrack fromJson(String jsonStr) {
        MusicTrack track = new MusicTrack();
        if (jsonStr == null || jsonStr.trim().isEmpty()) {
            return track;
        }
        try {
            JSONObject obj = new JSONObject(jsonStr);
            if (obj.has("id")) track.id = obj.optString("id", "");
            if (obj.has("title")) track.title = obj.optString("title", "Unknown Title");
            if (obj.has("artist")) track.artist = obj.optString("artist", "Unknown Artist");
            if (obj.has("album")) track.album = obj.optString("album", "AquaMusic");
            if (obj.has("audioUrl")) track.audioUrl = obj.optString("audioUrl", "");
            if (obj.has("stream_url") && track.audioUrl.isEmpty()) track.audioUrl = obj.optString("stream_url", "");

            if (obj.has("coverArtUrl")) track.coverArtUrl = obj.optString("coverArtUrl", "");
            if (track.coverArtUrl.isEmpty() && obj.has("art_url")) track.coverArtUrl = obj.optString("art_url", "");
            if (track.coverArtUrl.isEmpty() && obj.has("thumbnail")) track.coverArtUrl = obj.optString("thumbnail", "");
            if (track.coverArtUrl.isEmpty() && obj.has("cover_art_url")) track.coverArtUrl = obj.optString("cover_art_url", "");
            if (track.coverArtUrl.isEmpty() && obj.has("cover")) track.coverArtUrl = obj.optString("cover", "");
            if (track.coverArtUrl.isEmpty() && obj.has("artUrl")) track.coverArtUrl = obj.optString("artUrl", "");
            if (track.coverArtUrl.isEmpty() && !track.id.isEmpty()) track.coverArtUrl = "/api/art/" + track.id;

            if (obj.has("durationMs")) track.durationMs = obj.optLong("durationMs", 0);
            if (track.durationMs == 0 && obj.has("duration_ms")) track.durationMs = obj.optLong("duration_ms", 0);
            if (track.durationMs == 0 && obj.has("duration")) track.durationMs = (long)(obj.optDouble("duration", 0) * 1000);

            if (obj.has("currentPositionMs")) track.currentPositionMs = obj.optLong("currentPositionMs", 0);
            if (obj.has("isPlaying")) track.isPlaying = obj.optBoolean("isPlaying", false);

            if (obj.has("lrcLyrics")) track.lrcLyrics = obj.optString("lrcLyrics", "");
            if (track.lrcLyrics.isEmpty() && obj.has("lyrics")) track.lrcLyrics = obj.optString("lyrics", "");
            if (track.lrcLyrics.isEmpty() && obj.has("lrc")) track.lrcLyrics = obj.optString("lrc", "");
            if (track.lrcLyrics.isEmpty() && obj.has("syncedLyrics")) track.lrcLyrics = obj.optString("syncedLyrics", "");
            if (track.lrcLyrics.isEmpty() && obj.has("plainLyrics")) track.lrcLyrics = obj.optString("plainLyrics", "");

            if (obj.has("themeColor")) track.themeColor = obj.optString("themeColor", "#8A2BE2");
            if (obj.has("theme_color") && (track.themeColor == null || track.themeColor.isEmpty() || track.themeColor.equals("#8A2BE2"))) {
                track.themeColor = obj.optString("theme_color", "#8A2BE2");
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        return track;
    }

    public JSONObject toJson() {
        JSONObject obj = new JSONObject();
        try {
            obj.put("id", id);
            obj.put("title", title);
            obj.put("artist", artist);
            obj.put("album", album);
            obj.put("audioUrl", audioUrl);
            obj.put("coverArtUrl", coverArtUrl);
            obj.put("durationMs", durationMs);
            obj.put("currentPositionMs", currentPositionMs);
            obj.put("isPlaying", isPlaying);
            obj.put("lyrics", lrcLyrics);
            obj.put("themeColor", themeColor);
        } catch (Exception e) {
            e.printStackTrace();
        }
        return obj;
    }
}

