package com.fileshare.app;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.*;

/** A small HTTP server in plain Java, so it can be tested off the phone. */
public final class TransferServer {

    public static final class Item {
        public final String id, name, source;
        public final long size; // -1 = unknown
        public final long modified; // ms since 1970, 0 = unknown
        public Item(String id, String name, long size, String source) {
            this(id, name, size, source, 0);
        }
        public Item(String id, String name, long size, String source, long modified) {
            this.id = id; this.name = name; this.size = size; this.source = source; this.modified = modified;
        }
    }

    /** A file the browser wants to send. Nothing is transferred until the phone accepts it. */
    public static final class Offer {
        public enum State { PENDING, ACCEPTED, UPLOADING, DONE, DECLINED, FAILED }
        public final String id, name;
        public final long size;
        public volatile State state = State.PENDING;
        public volatile long received;
        volatile long seen = System.currentTimeMillis();
        /** The sender's last-modified time in ms since 1970, 0 = unknown. */
        public final long modified;
        Offer(String id, String name, long size, long modified) {
            this.id = id; this.name = name; this.size = size; this.modified = modified;
        }
        /** False when the sender's page is closed or asleep. */
        public boolean senderActive() { return System.currentTimeMillis() - seen < 10000; }
    }

    public interface Upload {
        OutputStream stream();
        void commit() throws IOException;
        void abort();
    }

    public interface Store {
        List<Item> shared();
        InputStream open(Item item) throws IOException;
        /** modified is the original file's time in ms since 1970, or 0 if unknown. */
        Upload create(String name, long modified) throws IOException;
        /** "title" or "body" web font, or null. */
        default byte[] font(String name) { return null; }
        /** New files are waiting for the user's decision. */
        default void offered(List<Offer> added) { }
        default void offersChanged() { }
    }

    private static final int MAX_HEADER = 16 * 1024;
    private static final int BUF = 64 * 1024;

    private final Store store;
    private final String pin;
    private final String session;
    private final Map<String, int[]> failures = new HashMap<>();
    private final Map<String, Long> blockedUntil = new HashMap<>();
    private int totalFailures;
    private final Map<String, Offer> offers = new LinkedHashMap<>();
    private final SecureRandom random = new SecureRandom();
    private static final int MAX_WAITING = 200;
    private final Set<Socket> clients = ConcurrentHashMap.newKeySet();
    private ServerSocket serverSocket;
    private ThreadPoolExecutor pool;

    public TransferServer(Store store) {
        this.store = store;
        SecureRandom r = new SecureRandom();
        pin = String.format(Locale.US, "%06d", r.nextInt(1000000));
        byte[] b = new byte[24];
        r.nextBytes(b);
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(String.format(Locale.US, "%02x", x & 0xff));
        session = s.toString();
    }

    public String pin() { return pin; }

    public int port() { return serverSocket == null ? 0 : serverSocket.getLocalPort(); }

    public List<Offer> offers() {
        synchronized (offers) { return new ArrayList<>(offers.values()); }
    }

    public void accept(Collection<String> ids) { decide(ids, true); }

    public void decline(Collection<String> ids) { decide(ids, false); }

    private void decide(Collection<String> ids, boolean yes) {
        synchronized (offers) {
            for (String id : ids) {
                Offer o = offers.get(id);
                if (o == null) continue;
                if (o.state == Offer.State.PENDING || o.state == Offer.State.FAILED) {
                    o.state = yes ? Offer.State.ACCEPTED : Offer.State.DECLINED;
                } else if (!yes && o.state == Offer.State.ACCEPTED) {
                    o.state = Offer.State.DECLINED;
                }
            }
        }
        store.offersChanged();
    }

    private static boolean finished(Offer o) {
        return o.state == Offer.State.DONE || o.state == Offer.State.DECLINED;
    }

    public void start() throws IOException {
        IOException last = null;
        for (int p = 8080; p <= 8090 && serverSocket == null; p++) {
            try { serverSocket = new ServerSocket(p); } catch (IOException e) { last = e; }
        }
        if (serverSocket == null) {
            try { serverSocket = new ServerSocket(0); } catch (IOException e) { throw last != null ? last : e; }
        }
        pool = new ThreadPoolExecutor(0, 24, 30, TimeUnit.SECONDS, new SynchronousQueue<Runnable>());
        final ServerSocket ss = serverSocket;
        Thread t = new Thread(() -> {
            while (!ss.isClosed()) {
                Socket c;
                try { c = ss.accept(); } catch (IOException e) { break; }
                clients.add(c);
                try {
                    pool.execute(() -> serve(c));
                } catch (RejectedExecutionException e) {
                    close(c);
                }
            }
        }, "accept");
        t.setDaemon(true);
        t.start();
    }

    public void stop() {
        try { if (serverSocket != null) serverSocket.close(); } catch (IOException ignored) { }
        for (Socket c : clients) close(c);
        if (pool != null) pool.shutdownNow();
    }

    private void close(Socket c) {
        clients.remove(c);
        try { c.close(); } catch (IOException ignored) { }
    }

    private void serve(Socket c) {
        try {
            c.setSoTimeout(60000);
            InputStream in = new BufferedInputStream(c.getInputStream(), BUF);
            OutputStream out = new BufferedOutputStream(c.getOutputStream(), BUF);
            handle(in, out, c.getInetAddress().getHostAddress());
            out.flush();
            // closing with unread data would stop the browser from seeing the reply
            c.shutdownOutput();
            c.setSoTimeout(2000);
            byte[] sink = new byte[BUF];
            long drained = 0;
            int n;
            while (drained < 8 * 1024 * 1024 && (n = in.read(sink)) != -1) drained += n;
        } catch (IOException ignored) {
        } finally {
            close(c);
        }
    }

    private static String readLine(InputStream in, int[] budget) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int ch;
        while ((ch = in.read()) != -1 && ch != '\n') {
            if (--budget[0] < 0) throw new IOException("header too large");
            if (ch != '\r') b.write(ch);
        }
        if (ch == -1 && b.size() == 0) throw new EOFException();
        return new String(b.toByteArray(), StandardCharsets.ISO_8859_1);
    }

    private void handle(InputStream in, OutputStream out, String ip) throws IOException {
        int[] budget = {MAX_HEADER};
        String[] req = readLine(in, budget).split(" ");
        if (req.length < 2) return;
        String method = req[0], target = req[1];
        Map<String, String> h = new HashMap<>();
        for (String line; !(line = readLine(in, budget)).isEmpty(); ) {
            int i = line.indexOf(':');
            if (i > 0) h.put(line.substring(0, i).trim().toLowerCase(Locale.US), line.substring(i + 1).trim());
        }
        int q = target.indexOf('?');
        String path = q < 0 ? target : target.substring(0, q);
        Map<String, String> query = params(q < 0 ? "" : target.substring(q + 1));
        boolean authed = authed(h.get("cookie"));

        if (method.equals("GET") && (path.equals("/font/title") || path.equals("/font/body"))) {
            byte[] font = store.font(path.substring(6));
            if (font == null) { text(out, 404, "text/plain", "not found", null); return; }
            head(out, 200, "Content-Type: font/ttf\r\nContent-Length: " + font.length + "\r\n");
            out.write(font);
        } else if (method.equals("GET") && path.equals("/")) {
            if (!authed && query.containsKey("pin")) { login(out, ip, query.get("pin")); return; }
            text(out, 200, "text/html", authed ? Pages.MAIN : Pages.login(""), null);
        } else if (method.equals("POST") && path.equals("/login")) {
            long len = length(h);
            if (len < 0 || len > 1024) { text(out, 400, "text/plain", "bad request", null); return; }
            byte[] body = new byte[(int) len];
            new DataInputStream(in).readFully(body);
            login(out, ip, params(new String(body, StandardCharsets.UTF_8)).get("pin"));
        } else if (!authed) {
            text(out, 403, "text/plain", "forbidden", null);
        } else if (method.equals("GET") && path.equals("/api/list")) {
            text(out, 200, "application/json", listJson(), null);
        } else if ((method.equals("GET") || method.equals("HEAD")) && path.startsWith("/f/")) {
            download(out, path.substring(3), h.get("range"), method.equals("HEAD"));
        } else if (method.equals("POST") && path.equals("/offer")) {
            String body = body(in, h, 256 * 1024);
            if (body == null) { text(out, 400, "text/plain", "bad request", null); return; }
            offer(out, body);
        } else if (method.equals("GET") && path.equals("/offers")) {
            text(out, 200, "application/json", states(query.get("ids")), null);
        } else if (method.equals("POST") && path.equals("/cancel")) {
            String body = body(in, h, 16 * 1024);
            if (body == null) { text(out, 400, "text/plain", "bad request", null); return; }
            cancel(body);
            text(out, 200, "text/plain", "ok", null);
        } else if (method.equals("PUT") && path.equals("/upload")) {
            if ("100-continue".equalsIgnoreCase(h.get("expect"))) {
                out.write("HTTP/1.1 100 Continue\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                out.flush();
            }
            upload(in, out, query.get("id"), length(h));
        } else {
            text(out, 404, "text/plain", "not found", null);
        }
    }

    private static String body(InputStream in, Map<String, String> h, int max) throws IOException {
        long len = length(h);
        if (len < 0 || len > max) return null;
        byte[] body = new byte[(int) len];
        new DataInputStream(in).readFully(body);
        return new String(body, StandardCharsets.UTF_8);
    }

    /** One line per file: size, last-modified, URL-encoded name, tab separated. Replies with the new ids. */
    private void offer(OutputStream out, String body) throws IOException {
        List<Offer> added = new ArrayList<>();
        for (String line : body.split("\n")) {
            try {
                String[] part = line.split("\t", 3);
                if (part.length != 3) throw new IllegalArgumentException();
                long size = Long.parseLong(part[0]);
                long modified = Math.max(0, Long.parseLong(part[1]));
                if (size < 0) throw new IllegalArgumentException();
                String name = safeName(URLDecoder.decode(part[2], "UTF-8"));
                byte[] raw = new byte[8];
                random.nextBytes(raw);
                added.add(new Offer(String.format(Locale.US, "%016x", new java.math.BigInteger(1, raw)), name, size, modified));
            } catch (IllegalArgumentException | UnsupportedEncodingException e) {
                text(out, 400, "text/plain", "bad request", null);
                return;
            }
        }
        synchronized (offers) {
            offers.values().removeIf(TransferServer::finished);
            if (offers.size() + added.size() > MAX_WAITING) {
                text(out, 429, "text/plain", "too many files waiting", null);
                return;
            }
            for (Offer o : added) offers.put(o.id, o);
        }
        StringBuilder ids = new StringBuilder("[");
        for (Offer o : added) ids.append(ids.length() > 1 ? "," : "").append(json(o.id));
        store.offered(added);
        store.offersChanged();
        text(out, 200, "application/json", ids.append(']').toString(), null);
    }

    private String states(String ids) {
        StringBuilder s = new StringBuilder("{");
        synchronized (offers) {
            for (String id : (ids == null ? "" : ids).split(",")) {
                if (id.isEmpty()) continue;
                Offer o = offers.get(id);
                if (o != null) o.seen = System.currentTimeMillis();
                s.append(s.length() > 1 ? "," : "").append(json(id)).append(':')
                 .append(json(o == null ? "unknown" : o.state.name().toLowerCase(Locale.US)));
            }
        }
        return s.append('}').toString();
    }

    /** The sender closed the page. */
    private void cancel(String ids) {
        synchronized (offers) {
            for (String id : ids.split(",")) {
                Offer o = offers.get(id);
                if (o != null && o.state != Offer.State.UPLOADING) offers.remove(id);
            }
        }
        store.offersChanged();
    }

    private static long length(Map<String, String> h) {
        try { return Long.parseLong(h.get("content-length")); } catch (Exception e) { return -1; }
    }

    private boolean authed(String cookie) {
        if (cookie == null) return false;
        for (String part : cookie.split(";")) {
            if (part.trim().equals("fs=" + session)) return true;
        }
        return false;
    }

    private void login(OutputStream out, String ip, String given) throws IOException {
        boolean ok = false, blocked;
        synchronized (failures) {
            Long until = blockedUntil.get(ip);
            blocked = totalFailures >= 50 || (until != null && until > System.currentTimeMillis());
            if (!blocked) {
                ok = pin.equals(given);
                if (ok) {
                    failures.remove(ip);
                } else {
                    totalFailures++;
                    int[] n = failures.get(ip);
                    if (n == null) failures.put(ip, n = new int[1]);
                    if (++n[0] >= 5) {
                        blockedUntil.put(ip, System.currentTimeMillis() + 5 * 60000);
                        n[0] = 0;
                    }
                }
            }
        }
        if (ok) {
            text(out, 303, "text/plain", "", "Location: /\r\nSet-Cookie: fs=" + session + "; Path=/; HttpOnly; SameSite=Strict\r\n");
        } else if (blocked) {
            text(out, 429, "text/html", Pages.login("Too many attempts. Wait 5 minutes, or restart sharing in the app."), null);
        } else {
            text(out, 403, "text/html", Pages.login("Wrong PIN. Please try again."), null);
        }
    }

    private String listJson() {
        StringBuilder s = new StringBuilder("[");
        for (Item i : store.shared()) {
            if (s.length() > 1) s.append(',');
            s.append("{\"id\":").append(json(i.id)).append(",\"name\":").append(json(i.name))
             .append(",\"size\":").append(i.size).append('}');
        }
        return s.append(']').toString();
    }

    private static String json(String v) {
        StringBuilder s = new StringBuilder("\"");
        for (int k = 0; k < v.length(); k++) {
            char c = v.charAt(k);
            if (c == '"' || c == '\\') s.append('\\').append(c);
            else if (c < 32) s.append(String.format(Locale.US, "\\u%04x", (int) c));
            else s.append(c);
        }
        return s.append('"').toString();
    }

    private void download(OutputStream out, String id, String range, boolean headOnly) throws IOException {
        Item item = null;
        for (Item i : store.shared()) if (i.id.equals(id)) item = i;
        if (item == null) { text(out, 404, "text/plain", "not found", null); return; }
        long size = item.size, start = 0, end = size - 1;
        boolean partial = false;
        if (range != null && size > 0 && range.matches("bytes=\\d{0,18}-\\d{0,18}") && !range.equals("bytes=-")) {
            String[] p = range.substring(6).split("-", -1);
            if (p[0].isEmpty()) {
                start = Math.max(0, size - Long.parseLong(p[1]));
            } else {
                start = Long.parseLong(p[0]);
                if (!p[1].isEmpty()) end = Math.min(end, Long.parseLong(p[1]));
            }
            if (start > end) {
                head(out, 416, "Content-Range: bytes */" + size + "\r\nContent-Length: 0\r\n");
                return;
            }
            partial = true;
        }
        InputStream src;
        try {
            src = store.open(item);
        } catch (IOException | RuntimeException e) {
            text(out, 410, "text/plain", "file unavailable", null);
            return;
        }
        try (InputStream in = src) {
            String encoded = URLEncoder.encode(item.name, "UTF-8").replace("+", "%20");
            StringBuilder extra = new StringBuilder("Content-Type: application/octet-stream\r\n")
                    .append("Content-Disposition: attachment; filename*=UTF-8''").append(encoded).append("\r\n");
            if (item.modified > 0) extra.append("Last-Modified: ").append(httpDate(item.modified)).append("\r\n");
            if (size >= 0) {
                extra.append("Accept-Ranges: bytes\r\nContent-Length: ").append(end - start + 1).append("\r\n");
                if (partial) extra.append("Content-Range: bytes ").append(start).append('-').append(end).append('/').append(size).append("\r\n");
            }
            head(out, partial ? 206 : 200, extra.toString());
            if (headOnly) return;
            byte[] buf = new byte[BUF];
            for (long skip = start; skip > 0; ) {
                long s = in.skip(skip);
                if (s <= 0) {
                    int n = in.read(buf, 0, (int) Math.min(buf.length, skip));
                    if (n < 0) return;
                    s = n;
                }
                skip -= s;
            }
            long left = size >= 0 ? end - start + 1 : Long.MAX_VALUE;
            while (left > 0) {
                int n = in.read(buf, 0, (int) Math.min(buf.length, left));
                if (n < 0) break;
                out.write(buf, 0, n);
                left -= n;
            }
        }
    }

    private static String httpDate(long time) {
        SimpleDateFormat f = new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("GMT"));
        return f.format(new Date(time));
    }

    /** Cleans the name so nothing is written outside the folder. */
    static String safeName(String name) {
        if (name == null) name = "";
        name = name.replaceAll("[\\\\/:*?\"<>|\\x00-\\x1f]", "_").trim();
        while (name.startsWith(".")) name = name.substring(1);
        if (name.isEmpty()) return "file";
        int dot = name.lastIndexOf('.');
        String ext = dot > 0 && name.length() - dot <= 12 ? name.substring(dot) : "";
        String base = name.substring(0, name.length() - ext.length());
        while ((base + ext).getBytes(StandardCharsets.UTF_8).length > 200) {
            base = base.substring(0, base.offsetByCodePoints(base.length(), -1));
        }
        return base + ext;
    }

    private void upload(InputStream in, OutputStream out, String id, long len) throws IOException {
        Offer offer;
        synchronized (offers) {
            offer = offers.get(id);
            if (offer == null || offer.state != Offer.State.ACCEPTED) offer = null;
            else if (len == offer.size) {
                offer.state = Offer.State.UPLOADING;
                offer.received = 0;
                offer.seen = System.currentTimeMillis();
            }
        }
        if (offer == null) { text(out, 403, "text/plain", "not accepted on the phone", null); return; }
        if (len != offer.size) { text(out, 400, "text/plain", "size does not match", null); return; }
        store.offersChanged();
        boolean saved = false;
        try {
            saved = save(in, offer);
        } finally {
            offer.state = saved ? Offer.State.DONE : Offer.State.FAILED;
            store.offersChanged();
        }
        text(out, saved ? 200 : 500, "text/plain", saved ? "ok" : "upload failed", null);
    }

    private boolean save(InputStream in, Offer offer) {
        Upload up;
        try {
            up = store.create(offer.name, offer.modified);
        } catch (IOException | RuntimeException e) {
            return false;
        }
        boolean done = false;
        try {
            byte[] buf = new byte[BUF];
            long left = offer.size;
            try (OutputStream file = up.stream()) {
                while (left > 0) {
                    int n = in.read(buf, 0, (int) Math.min(buf.length, left));
                    if (n < 0) throw new EOFException("upload cut off");
                    file.write(buf, 0, n);
                    left -= n;
                    offer.received = offer.size - left;
                }
            }
            up.commit();
            done = true;
        } catch (IOException | RuntimeException ignored) {
        } finally {
            if (!done) up.abort();
        }
        return done;
    }

    private static Map<String, String> params(String s) {
        Map<String, String> m = new HashMap<>();
        for (String kv : s.split("&")) {
            int i = kv.indexOf('=');
            if (i < 0) continue;
            try {
                m.put(kv.substring(0, i), URLDecoder.decode(kv.substring(i + 1), "UTF-8"));
            } catch (UnsupportedEncodingException | IllegalArgumentException ignored) { }
        }
        return m;
    }

    private static void head(OutputStream out, int code, String extra) throws IOException {
        out.write(("HTTP/1.1 " + code + " X\r\n" + extra
                + "Connection: close\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\n"
                + "Referrer-Policy: no-referrer\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
    }

    private static void text(OutputStream out, int code, String type, String body, String extra) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        head(out, code, "Content-Type: " + type + "; charset=utf-8\r\nContent-Length: " + b.length + "\r\n"
                + (extra == null ? "" : extra));
        out.write(b);
    }
}
