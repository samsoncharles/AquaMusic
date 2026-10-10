package com.aquamusic.app;

import android.util.Log;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * High-performance in-process loopback stream proxy.
 * Pipes upstream YouTube audio streams into Android MediaPlayer with
 * perfect byte-range seeking, User-Agent authentication, and zero buffering jitter.
 */
public class LocalStreamProxy {

    private static final String TAG = "LocalStreamProxy";
    private static LocalStreamProxy instance;
    private ServerSocket serverSocket;
    private int port = 0;
    private volatile boolean isRunning = false;

    public static synchronized LocalStreamProxy getInstance() {
        if (instance == null) {
            instance = new LocalStreamProxy();
            instance.start();
        }
        return instance;
    }

    public synchronized void start() {
        if (isRunning) return;
        try {
            serverSocket = new ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"));
            port = serverSocket.getLocalPort();
            isRunning = true;
            Log.i(TAG, "LocalStreamProxy active on loopback port: " + port);

            Thread acceptThread = new Thread(new ProxyAcceptRunnable(this));
            acceptThread.setDaemon(true);
            acceptThread.setName("AquaStreamProxy");
            acceptThread.start();
        } catch (Exception e) {
            Log.e(TAG, "Failed to start LocalStreamProxy: " + e.getMessage());
        }
    }

    public static class ProxyAcceptRunnable implements Runnable {
        private final LocalStreamProxy proxy;

        public ProxyAcceptRunnable(LocalStreamProxy proxy) {
            this.proxy = proxy;
        }

        @Override
        public void run() {
            while (proxy.isRunning) {
                try {
                    Socket client = proxy.serverSocket.accept();
                    Thread clientThread = new Thread(new ProxyClientHandler(client));
                    clientThread.start();
                } catch (Exception e) {
                    if (!proxy.isRunning) break;
                }
            }
        }
    }

    public String getStreamUrl(String videoId) {
        if (!isRunning || port == 0) start();
        return "http://127.0.0.1:" + port + "/stream/" + videoId + ".m4a";
    }

    public static class ProxyClientHandler implements Runnable {
        private final Socket client;

        public ProxyClientHandler(Socket client) {
            this.client = client;
        }

        @Override
        public void run() {
            try {
                BufferedReader reader = new BufferedReader(new InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8));
                String requestLine = reader.readLine();
                if (requestLine == null) {
                    client.close();
                    return;
                }

                String[] parts = requestLine.split(" ");
                if (parts.length < 2) {
                    client.close();
                    return;
                }

                String method = parts[0];
                String path = parts[1];
                String rangeHeader = null;
                String headerLine;
                while ((headerLine = reader.readLine()) != null && !headerLine.isEmpty()) {
                    if (headerLine.toLowerCase().startsWith("range:")) {
                        rangeHeader = headerLine.substring(6).trim();
                    }
                }

                Log.i(TAG, "Proxy handling request: " + method + " " + path + " range=" + rangeHeader);

                String videoId = path;
                if (videoId.startsWith("/stream/")) {
                    videoId = videoId.substring(8);
                }
                if (videoId.contains("?")) {
                    videoId = videoId.substring(0, videoId.indexOf("?"));
                }
                if (videoId.endsWith(".m4a")) {
                    videoId = videoId.substring(0, videoId.length() - 4);
                } else if (videoId.endsWith(".webm")) {
                    videoId = videoId.substring(0, videoId.length() - 5);
                } else if (videoId.endsWith(".mp3")) {
                    videoId = videoId.substring(0, videoId.length() - 4);
                }

                StreamExtractor.CachedStream stream = StreamExtractor.getStreamUrl(videoId);
                if (stream == null || stream.streamUrl == null) {
                    Log.w(TAG, "Stream not found for videoId: " + videoId);
                    OutputStream os = client.getOutputStream();
                    os.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n".getBytes(StandardCharsets.UTF_8));
                    os.flush();
                    client.close();
                    return;
                }

                HttpURLConnection upstreamConn = null;
                InputStream upstreamIs = null;
                OutputStream clientOut = new BufferedOutputStream(client.getOutputStream());
                try {
                    URL url = new URL(stream.streamUrl);
                    upstreamConn = (HttpURLConnection) url.openConnection();
                    upstreamConn.setRequestMethod(method.equalsIgnoreCase("HEAD") ? "HEAD" : "GET");
                    upstreamConn.setRequestProperty("User-Agent", "com.google.android.youtube/21.02.35 (Linux; U; Android 11) gzip");
                    upstreamConn.setRequestProperty("Accept-Encoding", "identity");
                    if (rangeHeader != null) {
                        upstreamConn.setRequestProperty("Range", rangeHeader);
                    }
                    upstreamConn.setConnectTimeout(10000);
                    upstreamConn.setReadTimeout(30000);

                    int code = upstreamConn.getResponseCode();
                    if (code != 200 && code != 206) {
                        Log.w(TAG, "Upstream returned HTTP " + code + " for " + videoId);
                        clientOut.write(("HTTP/1.1 " + code + " Upstream Error\r\nContent-Length: 0\r\n\r\n").getBytes(StandardCharsets.UTF_8));
                        clientOut.flush();
                        return;
                    }

                    String upstreamContentType = upstreamConn.getHeaderField("Content-Type");
                    if (upstreamContentType == null || upstreamContentType.isEmpty()) {
                        upstreamContentType = (stream.mimeType != null && stream.mimeType.contains("webm")) ? "audio/webm" : "audio/mp4";
                    }

                    String upstreamContentLength = upstreamConn.getHeaderField("Content-Length");
                    String upstreamContentRange = upstreamConn.getHeaderField("Content-Range");

                    StringBuilder respHeaders = new StringBuilder();
                    if (code == 206) {
                        respHeaders.append("HTTP/1.1 206 Partial Content\r\n");
                        if (upstreamContentRange != null) {
                            respHeaders.append("Content-Range: ").append(upstreamContentRange).append("\r\n");
                        }
                    } else {
                        respHeaders.append("HTTP/1.1 200 OK\r\n");
                    }

                    if (upstreamContentLength != null) {
                        respHeaders.append("Content-Length: ").append(upstreamContentLength).append("\r\n");
                    }
                    respHeaders.append("Content-Type: ").append(upstreamContentType).append("\r\n");
                    respHeaders.append("Accept-Ranges: bytes\r\n");
                    respHeaders.append("Connection: close\r\n\r\n");

                    clientOut.write(respHeaders.toString().getBytes(StandardCharsets.UTF_8));
                    clientOut.flush();

                    if (method.equalsIgnoreCase("HEAD")) {
                        return;
                    }

                    byte[] buffer = new byte[65536];
                    upstreamIs = new BufferedInputStream(upstreamConn.getInputStream(), 131072);
                    int read;
                    while ((read = upstreamIs.read(buffer)) != -1) {
                        clientOut.write(buffer, 0, read);
                    }
                    clientOut.flush();
                } catch (Exception e) {
                    Log.d(TAG, "Stream pipe completed/disconnected: " + e.getMessage());
                } finally {
                    if (upstreamIs != null) { try { upstreamIs.close(); } catch (Exception ignored) {} }
                    if (upstreamConn != null) { upstreamConn.disconnect(); }
                }
            } catch (Exception e) {
                Log.d(TAG, "Client socket closed / seek: " + e.getMessage());
            } finally {
                try { client.close(); } catch (Exception ignored) {}
            }
        }
    }
}
