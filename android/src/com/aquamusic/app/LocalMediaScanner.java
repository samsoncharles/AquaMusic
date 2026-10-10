package com.aquamusic.app;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import android.util.Log;
import android.util.Size;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * High-performance MediaStore audio scanner and local metadata resolver.
 * Indexes all music tracks on device storage, resolving file streams,
 * album art thumbnails, and durations.
 */
public class LocalMediaScanner {

    private static final String TAG = "LocalMediaScanner";

    public static class DeviceTrack {
        public long id;
        public String title;
        public String artist;
        public String album;
        public long durationMs;
        public String dataPath;
        public String folderName;
        public Uri contentUri;

        public JSONObject toJson() {
            JSONObject obj = new JSONObject();
            try {
                String strId = "local_" + id;
                String displayTitle = (title != null && !title.isEmpty()) ? title : "Unknown Title";
                String displayArtist = (artist != null && !artist.equals("<unknown>")) ? artist : "Unknown Artist";
                String displayAlbum = (album != null && !album.equals("<unknown>")) ? album : "Local Music";
                String displayFolder = (folderName != null && !folderName.isEmpty()) ? folderName : "Music";

                obj.put("id", strId);
                obj.put("title", displayTitle);
                obj.put("artist", displayArtist);
                obj.put("album", displayAlbum);
                obj.put("album_artist", displayArtist);
                obj.put("year", "");
                obj.put("genre", "Music");
                obj.put("folder", displayFolder);
                obj.put("track_number", 0);
                obj.put("disc_number", 0);
                obj.put("duration", durationMs / 1000.0);
                obj.put("duration_ms", durationMs);
                obj.put("bitrate", 320);
                obj.put("sample_rate", 44100);
                obj.put("channels", 2);
                obj.put("codec", "MP3");
                obj.put("has_art", true);
                obj.put("has_lyrics", false);
                obj.put("path", dataPath != null ? dataPath : "");
                obj.put("stream_url", "/api/stream/" + strId);
                obj.put("art_url", "/api/art/" + strId);
                obj.put("is_local", true);
            } catch (Exception ignored) {}
            return obj;
        }

        public MusicTrack toMusicTrack() {
            MusicTrack t = new MusicTrack();
            t.id = "local_" + id;
            t.title = (title != null && !title.isEmpty()) ? title : "Unknown Title";
            t.artist = (artist != null && !artist.equals("<unknown>")) ? artist : "Local Music";
            t.album = (album != null && !album.equals("<unknown>")) ? album : "Local Album";
            t.durationMs = durationMs;
            t.audioUrl = (contentUri != null) ? contentUri.toString() : (dataPath != null ? dataPath : "");
            t.coverArtUrl = "/api/art/local_" + id;
            return t;
        }
    }

    private static final Map<String, DeviceTrack> trackCache = new HashMap<String, DeviceTrack>();
    private static long lastScanTime = 0;

    public static synchronized List<DeviceTrack> getTracks() {
        return new ArrayList<DeviceTrack>(trackCache.values());
    }

    public static synchronized List<DeviceTrack> scanTracks(Context context, boolean forceRefresh) {
        long now = System.currentTimeMillis();
        if (!forceRefresh && !trackCache.isEmpty() && (now - lastScanTime < 60000)) {
            return new ArrayList<DeviceTrack>(trackCache.values());
        }

        List<DeviceTrack> trackList = new ArrayList<DeviceTrack>();
        ContentResolver resolver = context.getContentResolver();
        Uri uri = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;

        String[] projection = new String[]{
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.DATA
        };

        String selection = MediaStore.Audio.Media.IS_MUSIC + " != 0 OR " + MediaStore.Audio.Media.DURATION + " > 15000";
        String sortOrder = MediaStore.Audio.Media.TITLE + " COLLATE NOCASE ASC";

        Cursor cursor = null;
        try {
            cursor = resolver.query(uri, projection, selection, null, sortOrder);
            if (cursor != null && cursor.moveToFirst()) {
                int idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID);
                int titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE);
                int artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST);
                int albumCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM);
                int durCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION);
                int dataCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATA);

                trackCache.clear();

                do {
                    long id = cursor.getLong(idCol);
                    String title = cursor.getString(titleCol);
                    String artist = cursor.getString(artistCol);
                    String album = cursor.getString(albumCol);
                    long duration = cursor.getLong(durCol);
                    String data = cursor.getString(dataCol);

                    // Skip short audio chirps (< 10s)
                    if (duration > 0 && duration < 10000) {
                        continue;
                    }

                    DeviceTrack t = new DeviceTrack();
                    t.id = id;
                    t.title = title;
                    t.artist = artist;
                    t.album = album;
                    t.durationMs = duration;
                    t.dataPath = data;
                    if (data != null) {
                        try {
                            File parent = new File(data).getParentFile();
                            t.folderName = (parent != null) ? parent.getName() : "Music";
                        } catch (Exception ignored) {
                            t.folderName = "Music";
                        }
                    } else {
                        t.folderName = "Music";
                    }
                    t.contentUri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id);

                    trackList.add(t);
                    trackCache.put("local_" + id, t);
                } while (cursor.moveToNext());

                lastScanTime = now;
                Log.d(TAG, "Scanned " + trackList.size() + " audio tracks from MediaStore.");
            }
        } catch (Exception e) {
            Log.e(TAG, "Error scanning MediaStore: " + e.getMessage());
        } finally {
            if (cursor != null) {
                try { cursor.close(); } catch (Exception ignored) {}
            }
        }

        return trackList;
    }

    public static synchronized String getFolderPlaylistsJson(Context context) {
        List<DeviceTrack> tracks = scanTracks(context, false);
        Map<String, List<String>> folderMap = new HashMap<String, List<String>>();
        for (int i = 0; i < tracks.size(); i++) {
            DeviceTrack t = tracks.get(i);
            String folder = (t.folderName != null && !t.folderName.isEmpty()) ? t.folderName : "Music";
            List<String> list = folderMap.get(folder);
            if (list == null) {
                list = new ArrayList<String>();
                folderMap.put(folder, list);
            }
            list.add("local_" + t.id);
        }

        org.json.JSONArray playlistsArray = new org.json.JSONArray();
        for (Map.Entry<String, List<String>> entry : folderMap.entrySet()) {
            String folderName = entry.getKey();
            List<String> ids = entry.getValue();
            try {
                JSONObject pl = new JSONObject();
                String slug = folderName.replaceAll("[^a-zA-Z0-9_]", "_").toLowerCase();
                pl.put("id", "folder_" + slug);
                pl.put("name", folderName);
                pl.put("created", System.currentTimeMillis() / 1000L);
                pl.put("is_folder", true);
                pl.put("isFolder", true);
                org.json.JSONArray tIds = new org.json.JSONArray();
                for (int j = 0; j < ids.size(); j++) {
                    tIds.put(ids.get(j));
                }
                pl.put("trackIds", tIds);
                playlistsArray.put(pl);
            } catch (Exception ignored) {}
        }
        return playlistsArray.toString();
    }

    public static synchronized String getTracksJson(Context context, boolean forceRefresh) {
        List<DeviceTrack> tracks = scanTracks(context, forceRefresh);
        JSONObject root = new JSONObject();
        for (int i = 0; i < tracks.size(); i++) {
            DeviceTrack t = tracks.get(i);
            try {
                root.put("local_" + t.id, t.toJson());
            } catch (Exception ignored) {}
        }
        return root.toString();
    }

    public static synchronized DeviceTrack getTrack(String trackId) {
        return trackCache.get(trackId);
    }

    public static InputStream openStream(Context context, String trackId) {
        DeviceTrack track = getTrack(trackId);
        if (track == null) {
            scanTracks(context, false);
            track = getTrack(trackId);
        }
        if (track == null) return null;

        try {
            if (track.dataPath != null) {
                File f = new File(track.dataPath);
                if (f.exists() && f.canRead()) {
                    return new FileInputStream(f);
                }
            }
            if (track.contentUri != null) {
                return context.getContentResolver().openInputStream(track.contentUri);
            }
        } catch (Exception e) {
            Log.e(TAG, "Error opening stream for " + trackId + ": " + e.getMessage());
        }
        return null;
    }

    public static byte[] getArtBytes(Context context, String trackId) {
        DeviceTrack track = getTrack(trackId);
        if (track == null) return null;

        // Try Android 10+ ContentResolver thumbnail loader
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && track.contentUri != null) {
            try {
                Bitmap bmp = context.getContentResolver().loadThumbnail(track.contentUri, new Size(512, 512), null);
                if (bmp != null) {
                    ByteArrayOutputStream stream = new ByteArrayOutputStream();
                    bmp.compress(Bitmap.CompressFormat.JPEG, 85, stream);
                    return stream.toByteArray();
                }
            } catch (Exception ignored) {}
        }

        // Try MediaMetadataRetriever embedded picture
        if (track.dataPath != null) {
            MediaMetadataRetriever mmr = new MediaMetadataRetriever();
            try {
                mmr.setDataSource(track.dataPath);
                byte[] art = mmr.getEmbeddedPicture();
                if (art != null && art.length > 0) {
                    return art;
                }
            } catch (Exception ignored) {}
            finally {
                try { mmr.release(); } catch (Exception ignored) {}
            }
        }

        return null;
    }
}

