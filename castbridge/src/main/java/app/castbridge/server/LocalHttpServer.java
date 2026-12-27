package app.castbridge.server;

import android.util.Log;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.nio.charset.Charset;
import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Small HTTP/1.1 server on the LAN: GET, HEAD and OPTIONS, byte ranges (seeking), keep-alive, CORS for the Cast
 * receiver and the DLNA headers TVs look for. Serves only the paths registered, which carry a random token.
 */
public final class LocalHttpServer {
    private static final String TAG = "CastBridge.Http";
    private static final Charset ASCII = Charset.forName("US-ASCII");
    private static final int[] PREFERRED_PORTS = {8090, 8091, 8092, 8093, 0};
    private static final int SOCKET_TIMEOUT_MS = 120_000;
    private static final int MAX_CONNECTIONS = 16;
    private static final int CHUNK = 256 * 1024;

    private final Map<String, MediaResource> mRoutes = new ConcurrentHashMap<>();
    /** Open connections: stopping closes them, or they would stay for as long as the TV keeps them */
    private final Set<Socket> mSockets = Collections.newSetFromMap(new ConcurrentHashMap<Socket, Boolean>());
    private ServerSocket mServerSocket;
    private ExecutorService mPool;
    private Thread mAcceptThread;
    private volatile boolean mRunning;
    private volatile HttpLog mLog;

    public synchronized void start() throws IOException {
        if (mRunning) {
            return;
        }
        IOException last = null;
        for (int port : PREFERRED_PORTS) {
            try {
                ServerSocket socket = new ServerSocket();
                socket.setReuseAddress(true);
                socket.bind(new InetSocketAddress(port));
                mServerSocket = socket;
                break;
            } catch (IOException e) {
                last = e;
            }
        }
        if (mServerSocket == null) {
            throw last != null ? last : new IOException("No port");
        }
        mPool = new ThreadPoolExecutor(0, MAX_CONNECTIONS, 30, TimeUnit.SECONDS, new SynchronousQueue<Runnable>(), r -> {
            Thread t = new Thread(r, "CastBridge-http");
            t.setDaemon(true);
            return t;
        }, new ThreadPoolExecutor.AbortPolicy());
        mRunning = true;
        mAcceptThread = new Thread(this::acceptLoop, "CastBridge-accept");
        mAcceptThread.setDaemon(true);
        mAcceptThread.start();
        Log.d(TAG, "Listening on port " + getPort());
    }

    public synchronized void stop() {
        mRunning = false;
        mRoutes.clear();
        if (mServerSocket != null) {
            try {
                mServerSocket.close();
            } catch (IOException ignored) {
            }
            mServerSocket = null;
        }
        if (mPool != null) {
            mPool.shutdownNow();
            mPool = null;
        }
        for (Socket socket : mSockets) {
            closeQuietly(socket);
        }
    }

    public boolean isRunning() {
        return mRunning;
    }

    public int getPort() {
        ServerSocket s = mServerSocket;
        return s != null ? s.getLocalPort() : -1;
    }

    /** Notes every request from now on; null: none */
    public void setLog(HttpLog log) {
        mLog = log;
    }

    /** path must start with "/" */
    public void register(String path, MediaResource resource) {
        mRoutes.put(path, resource);
    }

    /** What is served at path, or null */
    public MediaResource get(String path) {
        return mRoutes.get(path);
    }

    /** Removes every path that starts with prefix */
    public void unregisterPrefix(String prefix) {
        for (String path : mRoutes.keySet()) {
            if (path.startsWith(prefix)) {
                mRoutes.remove(path);
            }
        }
    }

    private void acceptLoop() {
        ServerSocket server = mServerSocket;
        while (mRunning && server != null) {
            Socket socket;
            try {
                socket = server.accept();
            } catch (IOException e) {
                if (!mRunning || server.isClosed()) {
                    return;
                }
                // One connection that failed (e.g. dropped before it was taken) must not end the server
                Log.w(TAG, "accept: " + e.getMessage());
                try {
                    Thread.sleep(100);
                } catch (InterruptedException ie) {
                    return;
                }
                continue;
            }
            try {
                mPool.execute(() -> handle(socket));
            } catch (Exception e) {
                // Too many connections or stopped
                closeQuietly(socket);
            }
        }
    }

    private void handle(Socket socket) {
        mSockets.add(socket); // before looking at mRunning, so that stop() misses none
        try {
            socket.setSoTimeout(SOCKET_TIMEOUT_MS);
            socket.setTcpNoDelay(true);
            InputStream in = new BufferedInputStream(socket.getInputStream());
            OutputStream out = new BufferedOutputStream(socket.getOutputStream(), 64 * 1024);
            while (mRunning) {
                Request request = Request.read(in);
                if (request == null) {
                    break;
                }
                boolean keepAlive = respond(request, out);
                out.flush();
                if (!keepAlive) {
                    break;
                }
            }
        } catch (SocketException ignored) {
            // the TV closed the connection, usually to seek
        } catch (IOException e) {
            Log.d(TAG, "connection: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            // Only this connection ends: uncaught, it would close the app
            Log.w(TAG, "connection failed", e);
        } finally {
            mSockets.remove(socket);
            closeQuietly(socket);
        }
    }

    /** @return whether to keep the connection open */
    private boolean respond(Request request, OutputStream out) throws IOException, InterruptedException {
        boolean keepAlive = request.keepAlive();

        if ("OPTIONS".equals(request.method)) {
            writeHead(out, "204 No Content", null, 0, null, keepAlive, null);
            return keepAlive;
        }

        if (!"GET".equals(request.method) && !"HEAD".equals(request.method)) {
            writeHead(out, "405 Method Not Allowed", null, 0, null, false, null);
            return false;
        }

        HttpLog log = mLog;
        HttpLog.Line line = log != null ? log.request(describe(request)) : null;

        MediaResource resource = mRoutes.get(request.path);
        if (resource == null) {
            if (line != null) {
                line.result("404");
            }
            writeHead(out, "404 Not Found", "text/plain", 0, null, keepAlive, null);
            return keepAlive;
        }

        long length = resource.length();
        long start = 0;
        long end = length - 1;
        boolean partial = false;

        String range = request.headers.get("range");
        if (range != null && range.startsWith("bytes=")) {
            String spec = range.substring(6).trim();
            int comma = spec.indexOf(',');
            if (comma >= 0) {
                spec = spec.substring(0, comma); // multiple ranges: serve the first one
            }
            int dash = spec.indexOf('-');
            try {
                if (dash == 0) {
                    long suffix = Long.parseLong(spec.substring(1).trim());
                    start = Math.max(0, length - suffix);
                } else if (dash > 0) {
                    start = Long.parseLong(spec.substring(0, dash).trim());
                    String e = spec.substring(dash + 1).trim();
                    if (!e.isEmpty()) {
                        end = Math.min(Long.parseLong(e), length - 1);
                    }
                }
                partial = true;
            } catch (NumberFormatException ignored) {
                // serve everything
            }
            if (partial && (start >= length || start > end)) {
                if (line != null) {
                    line.result("416, the file has " + length);
                }
                writeHead(out, "416 Range Not Satisfiable", null, 0, "bytes */" + length, keepAlive, null);
                return keepAlive;
            }
        }

        long count = end - start + 1;
        writeHead(out, partial ? "206 Partial Content" : "200 OK", resource.contentType(), count,
                partial ? "bytes " + start + "-" + end + "/" + length : null, keepAlive, resource);

        String answer = (partial ? "206 " : "200 ") + resource.contentType() + ", ";
        if ("HEAD".equals(request.method)) {
            if (line != null) {
                line.result(answer + count + " bytes");
            }
            return keepAlive;
        }

        byte[] buf = new byte[CHUNK];
        long pos = start;
        long startNs = System.nanoTime();
        String how = "stopped: ";
        try {
            while (pos <= end) {
                if (line != null) {
                    line.result(answer + sent(pos - start, count, startNs) + ", waiting for the video at " + pos);
                }
                int n = resource.read(pos, buf, 0, (int) Math.min(buf.length, end - pos + 1));
                if (n < 0) {
                    throw new IOException("Resource ended early at " + pos);
                }
                if (line != null) {
                    line.result(answer + sent(pos - start, count, startNs) + ", sending");
                }
                out.write(buf, 0, n);
                pos += n;
            }
            how = "complete: ";
        } catch (SocketException e) {
            how = "closed by the TV: ";
            throw e;
        } catch (IOException e) {
            how = "failed (" + e.getMessage() + "): ";
            throw e;
        } finally {
            if (line != null) {
                line.result(answer + how + sent(pos - start, count, startNs));
            }
        }
        return keepAlive;
    }

    private static String sent(long bytes, long count, long startNs) {
        return bytes + " of " + count + " bytes in " + (System.nanoTime() - startNs) / 1_000_000 + " ms";
    }

    /** "GET video.mp4 range=bytes=0- agent=..." for the log: without the address or the token */
    private static String describe(Request request) {
        StringBuilder sb = new StringBuilder(request.method).append(' ')
                .append(request.path.substring(request.path.lastIndexOf('/') + 1));
        for (String name : new String[] {"range", "user-agent", "transfermode.dlna.org", "getcontentfeatures.dlna.org",
                "timeseekrange.dlna.org", "getcaptioninfo.sec", "getmediainfo.sec"}) {
            String value = request.headers.get(name);
            if (value != null) {
                sb.append(' ').append(name).append('=').append(value);
            }
        }
        return sb.toString();
    }

    private static void writeHead(OutputStream out, String status, String contentType, long contentLength,
                                  String contentRange, boolean keepAlive, MediaResource resource) throws IOException {
        StringBuilder sb = new StringBuilder(512);
        sb.append("HTTP/1.1 ").append(status).append("\r\n");
        sb.append("Server: CastBridge\r\n");
        if (contentType != null) {
            sb.append("Content-Type: ").append(contentType).append("\r\n");
        }
        sb.append("Content-Length: ").append(contentLength).append("\r\n");
        if (contentRange != null) {
            sb.append("Content-Range: ").append(contentRange).append("\r\n");
        }
        sb.append("Accept-Ranges: bytes\r\n");
        sb.append("Access-Control-Allow-Origin: *\r\n");
        sb.append("Access-Control-Allow-Methods: GET, HEAD, OPTIONS\r\n");
        sb.append("Access-Control-Allow-Headers: Range, Content-Type, Accept, Origin\r\n");
        sb.append("Access-Control-Expose-Headers: Content-Length, Content-Range, Accept-Ranges\r\n");
        sb.append("Cache-Control: no-cache\r\n");
        if (resource != null && contentType != null && contentType.startsWith("video/")) {
            sb.append("transferMode.dlna.org: Streaming\r\n");
            sb.append("contentFeatures.dlna.org: DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000\r\n");
        }
        if (resource instanceof HeaderResource) {
            for (java.util.Map.Entry<String, String> h : ((HeaderResource) resource).extraHeaders().entrySet()) {
                String value = h.getValue();
                if (value != null && value.indexOf('\r') < 0 && value.indexOf('\n') < 0) {
                    sb.append(h.getKey()).append(": ").append(value).append("\r\n");
                }
            }
        }
        sb.append("Connection: ").append(keepAlive ? "keep-alive" : "close").append("\r\n");
        sb.append("\r\n");
        out.write(sb.toString().getBytes(ASCII));
    }

    private static void closeQuietly(Socket socket) {
        try {
            socket.close();
        } catch (IOException ignored) {
        }
    }

    static final class Request {
        String method;
        String path;
        String version;
        final Map<String, String> headers = new HashMap<>();

        boolean keepAlive() {
            String c = headers.get("connection");
            if ("HTTP/1.0".equals(version)) {
                return c != null && c.equalsIgnoreCase("keep-alive");
            }
            return c == null || !c.equalsIgnoreCase("close");
        }

        /** null when the connection closed before a request */
        static Request read(InputStream in) throws IOException {
            String line = readLine(in);
            while (line != null && line.isEmpty()) {
                line = readLine(in); // stray CRLF between requests
            }
            if (line == null) {
                return null;
            }
            String[] parts = line.split(" ");
            if (parts.length < 2) {
                throw new IOException("Bad request line: " + line);
            }
            Request r = new Request();
            r.method = parts[0].toUpperCase(Locale.US);
            String target = parts[1];
            int q = target.indexOf('?');
            r.path = q >= 0 ? target.substring(0, q) : target;
            r.version = parts.length > 2 ? parts[2] : "HTTP/1.0";
            for (int i = 0; i < 100; i++) {
                String h = readLine(in);
                if (h == null || h.isEmpty()) {
                    break;
                }
                int colon = h.indexOf(':');
                if (colon > 0) {
                    r.headers.put(h.substring(0, colon).trim().toLowerCase(Locale.US), h.substring(colon + 1).trim());
                }
            }
            return r;
        }

        private static String readLine(InputStream in) throws IOException {
            StringBuilder sb = new StringBuilder();
            int c;
            while ((c = in.read()) >= 0) {
                if (c == '\n') {
                    int len = sb.length();
                    if (len > 0 && sb.charAt(len - 1) == '\r') {
                        sb.setLength(len - 1);
                    }
                    return sb.toString();
                }
                if (sb.length() > 8192) {
                    throw new IOException("Header line too long");
                }
                sb.append((char) c);
            }
            return sb.length() > 0 ? sb.toString() : null;
        }
    }
}
