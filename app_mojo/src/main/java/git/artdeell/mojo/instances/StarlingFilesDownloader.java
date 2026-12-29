package git.artdeell.mojo.instances;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Downloads Starling's pinned Minecraft files from Mojang before the native game starts.
 * The manifest and every downloaded artifact are SHA-1 verified and committed through .part
 * files. A completion marker is written last, in the format Starling's preparer already reads.
 */
public final class StarlingFilesDownloader {
    private static final String LOCK_ASSET = "starling-files-lock.json";
    private static final String MARKER = "starling-files.json";
    private static final String META_BASE = "https://piston-meta.mojang.com";
    private static final String ASSET_BASE = "https://resources.download.minecraft.net";
    private static final int WORKERS = 8;
    private static final int RETRIES = 5;
    private static final int CONNECT_TIMEOUT_MS = 20_000;
    private static final int READ_TIMEOUT_MS = 60_000;
    private static final int BUFFER_SIZE = 64 * 1024;

    public interface ProgressListener {
        void onProgress(int percent, int completedFiles, int totalFiles, long doneBytes, long totalBytes);
    }

    private static final class HttpStatusException extends IOException {
        final boolean retryable;

        HttpStatusException(int code) {
            super("The game server returned HTTP " + code + ".");
            retryable = code >= 500 || code == 403 || code == 408 || code == 429;
        }
    }

    private static final class Item {
        final String url;
        final File destination;
        final String sha1;
        final long size;

        Item(String url, File destination, String sha1, long size) throws IOException {
            if (url == null || url.trim().isEmpty() || !isSha1(sha1)) {
                throw new IOException("Mojang listed an invalid game download.");
            }
            this.url = url;
            this.destination = destination.getCanonicalFile();
            this.sha1 = sha1.toLowerCase(Locale.ROOT);
            this.size = Math.max(0L, size);
        }
    }

    private static final class Pins {
        final String version;
        final String manifestSha1;
        final String clientSha1;
        final String serverSha1;

        Pins(JSONObject root) throws IOException {
            JSONObject mc = root.optJSONObject("minecraft");
            if (mc == null) throw new IOException("The bundled game file lock is invalid.");
            version = mc.optString("version", "");
            manifestSha1 = mc.optString("manifest_sha1", "");
            clientSha1 = mc.optString("client_sha1", "");
            serverSha1 = mc.optString("server_sha1", "");
            if (version.isEmpty() || !isSha1(manifestSha1)
                    || !isSha1(clientSha1) || !isSha1(serverSha1)) {
                throw new IOException("The bundled game file lock is incomplete.");
            }
        }
    }

    private static final class Reporter {
        final ProgressListener listener;
        final int totalFiles;
        final long totalBytes;
        final AtomicInteger completedFiles;
        final AtomicLong doneBytes;
        final AtomicLong transferredBytes = new AtomicLong();
        volatile long lastUpdateNanos;
        volatile int lastPercent = -1;

        Reporter(ProgressListener listener, int cachedFiles, int totalFiles,
                 long cachedBytes, long totalBytes) {
            this.listener = listener;
            this.totalFiles = totalFiles;
            this.totalBytes = totalBytes;
            this.completedFiles = new AtomicInteger(cachedFiles);
            this.doneBytes = new AtomicLong(cachedBytes);
        }

        void transferred(int count) {
            transferredBytes.addAndGet(count);
            publish(false);
        }

        void fileComplete() {
            completedFiles.incrementAndGet();
            publish(true);
        }

        void rollbackTransfer(long count) {
            if (count > 0L) transferredBytes.addAndGet(-count);
            publish(true);
        }

        void publish(boolean force) {
            if (listener == null) return;
            long now = System.nanoTime();
            if (!force && now - lastUpdateNanos < TimeUnit.MILLISECONDS.toNanos(250)) return;
            lastUpdateNanos = now;
            long done = Math.min(totalBytes, doneBytes.get() + transferredBytes.get());
            int percent = totalBytes > 0
                    ? (int) Math.min(100L, done * 100L / totalBytes)
                    : (totalFiles == 0 ? 100 : completedFiles.get() * 100 / totalFiles);
            if (!force && percent == lastPercent) return;
            lastPercent = percent;
            listener.onProgress(percent, completedFiles.get(), totalFiles, done, totalBytes);
        }
    }

    private StarlingFilesDownloader() {
    }

    public static void ensure(Context context, File root, ProgressListener listener) throws Exception {
        JSONObject lock = new JSONObject(readAsset(context, LOCK_ASSET));
        Pins pins = new Pins(lock);
        File gameRoot = root.getCanonicalFile();
        File versionDir = safeChild(gameRoot, "versions/" + pins.version);
        File versionJson = new File(versionDir, pins.version + ".json");
        File clientJar = new File(versionDir, pins.version + ".jar");
        File serverJar = new File(versionDir, pins.version + "-server.jar");
        File marker = new File(gameRoot, MARKER);

        if (isComplete(marker, pins, versionJson, clientJar, serverJar)) {
            if (listener != null) listener.onProgress(100, 1, 1, 1, 1);
            return;
        }
        if (marker.exists() && !marker.delete()) {
            throw new IOException("Cannot invalidate the previous game download marker.");
        }

        String manifestUrl = META_BASE + "/v1/packages/" + pins.manifestSha1
                + "/" + pins.version + ".json";
        downloadSingle(new Item(manifestUrl, versionJson, pins.manifestSha1, 0L));
        JSONObject manifest = new JSONObject(readFile(versionJson));
        if (!pins.version.equals(manifest.optString("id", ""))) {
            throw new IOException("Mojang returned a different Minecraft version.");
        }

        JSONObject downloads = manifest.optJSONObject("downloads");
        if (downloads == null) throw new IOException("The Minecraft version file has no downloads.");
        JSONObject client = downloads.optJSONObject("client");
        JSONObject server = downloads.optJSONObject("server");
        if (client == null || server == null
                || !pins.clientSha1.equalsIgnoreCase(client.optString("sha1", ""))
                || !pins.serverSha1.equalsIgnoreCase(server.optString("sha1", ""))) {
            throw new IOException("Mojang's version file does not match the pinned game jars.");
        }

        LinkedHashMap<String, Item> items = new LinkedHashMap<>();
        addItem(items, new Item(client.optString("url", null), clientJar,
                pins.clientSha1, client.optLong("size", 0L)));
        addItem(items, new Item(server.optString("url", null), serverJar,
                pins.serverSha1, server.optLong("size", 0L)));

        addLibraries(items, gameRoot, manifest.optJSONArray("libraries"));
        addAssets(items, gameRoot, manifest.optJSONObject("assetIndex"));

        List<Item> needed = new ArrayList<>();
        int cachedFiles = 0;
        long cachedBytes = 0L;
        long totalBytes = 0L;
        for (Item item : items.values()) {
            totalBytes = saturatedAdd(totalBytes, item.size);
            if (isValid(item.destination, item.sha1, item.size)) {
                cachedFiles++;
                cachedBytes = saturatedAdd(cachedBytes, item.size);
            } else {
                File parent = item.destination.getParentFile();
                if (parent != null && !parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory()) {
                    throw new IOException("Cannot create game folder: " + parent);
                }
                needed.add(item);
            }
        }

        Reporter reporter = new Reporter(listener, cachedFiles, items.size(),
                cachedBytes, totalBytes);
        reporter.publish(true);
        downloadParallel(needed, reporter);

        if (!clientJar.isFile() || !serverJar.isFile()
                || !isValid(versionJson, pins.manifestSha1, 0L)) {
            throw new IOException("The downloaded Minecraft files are incomplete.");
        }
        writeMarker(marker, pins.version, clientJar, serverJar);
        if (listener != null) {
            listener.onProgress(100, items.size(), items.size(), totalBytes, totalBytes);
        }
    }

    private static void addLibraries(LinkedHashMap<String, Item> items, File root,
                                     JSONArray libraries) throws Exception {
        if (libraries == null) return;
        for (int i = 0; i < libraries.length(); i++) {
            JSONObject library = libraries.optJSONObject(i);
            if (library == null || !libraryApplies(library)) continue;
            JSONObject downloads = library.optJSONObject("downloads");
            JSONObject artifact = downloads == null ? null : downloads.optJSONObject("artifact");
            if (artifact == null) continue;
            String path = artifact.optString("path", "");
            String url = artifact.optString("url", "");
            String sha1 = artifact.optString("sha1", "");
            if (path.isEmpty() || url.isEmpty() || !isSha1(sha1)) continue;
            File destination = safeChild(root, "libraries/" + path);
            addItem(items, new Item(url, destination, sha1, artifact.optLong("size", 0L)));
        }
    }

    private static boolean libraryApplies(JSONObject library) {
        JSONArray rules = library.optJSONArray("rules");
        if (rules == null || rules.length() == 0) return true;
        boolean allowed = false;
        for (int i = 0; i < rules.length(); i++) {
            JSONObject rule = rules.optJSONObject(i);
            if (rule == null) continue;
            JSONObject os = rule.optJSONObject("os");
            String name = os == null ? null : os.optString("name", null);
            if (name == null || "linux".equals(name)) {
                allowed = "allow".equals(rule.optString("action", ""));
            }
        }
        return allowed;
    }

    private static void addAssets(LinkedHashMap<String, Item> items, File root,
                                  JSONObject assetIndex) throws Exception {
        if (assetIndex == null) throw new IOException("The Minecraft version file has no asset index.");
        String id = assetIndex.optString("id", "");
        String url = assetIndex.optString("url", "");
        String sha1 = assetIndex.optString("sha1", "");
        if (id.isEmpty() || url.isEmpty() || !isSha1(sha1)) {
            throw new IOException("The Minecraft asset index is invalid.");
        }
        File indexFile = safeChild(root, "assets/indexes/" + id + ".json");
        downloadSingle(new Item(url, indexFile, sha1, assetIndex.optLong("size", 0L)));
        JSONObject index = new JSONObject(readFile(indexFile));
        JSONObject objects = index.optJSONObject("objects");
        if (objects == null) throw new IOException("The Minecraft asset index has no objects.");

        java.util.Iterator<String> keys = objects.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            JSONObject object = objects.optJSONObject(key);
            if (object == null) continue;
            String hash = object.optString("hash", "");
            if (!isSha1(hash)) continue;
            String prefix = hash.substring(0, 2).toLowerCase(Locale.ROOT);
            File destination = safeChild(root, "assets/objects/" + prefix + "/" + hash);
            String objectUrl = ASSET_BASE + "/" + prefix + "/" + hash;
            addItem(items, new Item(objectUrl, destination, hash, object.optLong("size", 0L)));
        }
    }

    private static void addItem(LinkedHashMap<String, Item> items, Item item) throws IOException {
        String key = item.destination.getCanonicalPath();
        Item old = items.get(key);
        if (old != null && !old.sha1.equals(item.sha1)) {
            throw new IOException("Mojang listed conflicting hashes for one game file.");
        }
        if (old == null) items.put(key, item);
    }

    private static void downloadParallel(List<Item> items, Reporter reporter) throws Exception {
        if (items.isEmpty()) return;
        ExecutorService executor = Executors.newFixedThreadPool(Math.min(WORKERS, items.size()));
        CompletionService<Void> completion = new ExecutorCompletionService<>(executor);
        List<Future<Void>> futures = new ArrayList<>();
        try {
            for (Item item : items) {
                futures.add(completion.submit(() -> {
                    downloadWithRetry(item, reporter);
                    return null;
                }));
            }
            for (int i = 0; i < items.size(); i++) {
                try {
                    completion.take().get();
                } catch (ExecutionException e) {
                    Throwable cause = e.getCause();
                    if (cause instanceof Exception) throw (Exception) cause;
                    throw new IOException("A game download worker failed.", cause);
                }
            }
        } catch (Exception e) {
            for (Future<Void> future : futures) future.cancel(true);
            throw e;
        } finally {
            executor.shutdownNow();
            try {
                executor.awaitTermination(3, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static void downloadSingle(Item item) throws IOException {
        if (isValid(item.destination, item.sha1, item.size)) return;
        downloadWithRetry(item, null);
    }

    private static void downloadWithRetry(Item item, Reporter reporter) throws IOException {
        IOException last = null;
        long delay = 1000L;
        for (int attempt = 0; attempt < RETRIES; attempt++) {
            if (Thread.currentThread().isInterrupted()) {
                throw new IOException("The game download was interrupted.");
            }
            AtomicLong attemptBytes = new AtomicLong();
            try {
                downloadOnce(item, reporter, attemptBytes);
                if (reporter != null) reporter.fileComplete();
                return;
            } catch (IOException e) {
                if (reporter != null) reporter.rollbackTransfer(attemptBytes.get());
                last = e;
                File part = partFile(item.destination);
                if (part.exists()) part.delete();
                if (e instanceof HttpStatusException && !((HttpStatusException) e).retryable) {
                    throw e;
                }
                if (attempt + 1 >= RETRIES) break;
                try {
                    Thread.sleep(delay);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IOException("The game download was interrupted.", interrupted);
                }
                delay = Math.min(delay * 2L, 16_000L);
            }
        }
        throw last == null ? new IOException("The game download failed.") : last;
    }

    private static void downloadOnce(Item item, Reporter reporter, AtomicLong attemptBytes) throws IOException {
        File destination = item.destination;
        File parent = destination.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory()) {
            throw new IOException("Cannot create game folder: " + parent);
        }
        File part = partFile(destination);
        if (part.exists() && !part.delete()) {
            throw new IOException("Cannot replace temporary download: " + part);
        }

        HttpURLConnection connection = null;
        MessageDigest digest = sha1Digest();
        long written = 0L;
        boolean completed = false;
        try {
            connection = (HttpURLConnection) new URL(item.url).openConnection();
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(READ_TIMEOUT_MS);
            connection.setUseCaches(false);
            connection.setRequestProperty("User-Agent", "GlyvorLauncher");
            connection.connect();
            int code = connection.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new HttpStatusException(code);
            }
            try (InputStream input = new BufferedInputStream(connection.getInputStream());
                 FileOutputStream output = new FileOutputStream(part)) {
                byte[] buffer = new byte[BUFFER_SIZE];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (Thread.currentThread().isInterrupted()) {
                        throw new IOException("The game download was interrupted.");
                    }
                    output.write(buffer, 0, count);
                    digest.update(buffer, 0, count);
                    written += count;
                    attemptBytes.addAndGet(count);
                    if (reporter != null) reporter.transferred(count);
                }
                output.flush();
                output.getFD().sync();
            }
            if (item.size > 0L && written != item.size) {
                throw new IOException("A downloaded game file has an unexpected size.");
            }
            if (!hex(digest.digest()).equals(item.sha1)) {
                throw new IOException("A downloaded game file failed SHA-1 verification.");
            }
            if (destination.exists() && !destination.delete()) {
                throw new IOException("Cannot replace game file: " + destination);
            }
            if (!part.renameTo(destination)) {
                throw new IOException("Cannot activate downloaded game file: " + destination);
            }
            completed = true;
        } finally {
            // A fully consumed response returns its keep-alive connection to Android's HTTP
            // pool. Disconnect only failed transfers so thousands of small assets can reuse TLS.
            if (connection != null && !completed) connection.disconnect();
        }
    }

    private static boolean isComplete(File marker, Pins pins, File versionJson,
                                      File clientJar, File serverJar) {
        try {
            if (!marker.isFile() || !versionJson.isFile()) return false;
            JSONObject saved = new JSONObject(readFile(marker));
            if (!pins.version.equals(saved.optString("version", ""))) return false;
            if (!clientJar.getCanonicalPath().equals(saved.optString("client", ""))) return false;
            if (!serverJar.getCanonicalPath().equals(saved.optString("server", ""))) return false;
            return isValid(versionJson, pins.manifestSha1, 0L)
                    && isValid(clientJar, pins.clientSha1, 0L)
                    && isValid(serverJar, pins.serverSha1, 0L);
        } catch (Exception ignored) {
            return false;
        }
    }

    private static void writeMarker(File marker, String version,
                                    File clientJar, File serverJar) throws IOException {
        JSONObject json = new JSONObject();
        try {
            json.put("version", version);
            json.put("client", clientJar.getCanonicalPath());
            json.put("server", serverJar.getCanonicalPath());
        } catch (JSONException e) {
            throw new IOException("Cannot create the game download marker.", e);
        }
        File temporary = new File(marker.getParentFile(), marker.getName() + ".tmp");
        try (FileOutputStream output = new FileOutputStream(temporary)) {
            output.write(json.toString().getBytes(StandardCharsets.UTF_8));
            output.flush();
            output.getFD().sync();
        }
        if (marker.exists() && !marker.delete()) {
            throw new IOException("Cannot replace the game download marker.");
        }
        if (!temporary.renameTo(marker)) {
            throw new IOException("Cannot commit the game download marker.");
        }
    }

    private static File safeChild(File root, String relative) throws IOException {
        if (relative == null || relative.isEmpty() || relative.startsWith("/")
                || relative.indexOf('\\') >= 0) {
            throw new IOException("Mojang listed an unsafe game file path.");
        }
        String[] pieces = relative.split("/");
        for (String piece : pieces) {
            if (piece.isEmpty() || ".".equals(piece) || "..".equals(piece)) {
                throw new IOException("Mojang listed an unsafe game file path.");
            }
        }
        File base = root.getCanonicalFile();
        File child = new File(base, relative).getCanonicalFile();
        String prefix = base.getPath() + File.separator;
        if (!child.getPath().startsWith(prefix)) {
            throw new IOException("A game file path escaped the instance folder.");
        }
        return child;
    }

    private static boolean isValid(File file, String sha1, long expectedSize) {
        if (!file.isFile()) return false;
        try {
            if (expectedSize > 0L && file.length() != expectedSize) return false;
            return sha1File(file).equals(sha1.toLowerCase(Locale.ROOT));
        } catch (Exception ignored) {
            return false;
        }
    }

    private static String sha1File(File file) throws IOException {
        MessageDigest digest = sha1Digest();
        try (InputStream input = new BufferedInputStream(new FileInputStream(file))) {
            byte[] buffer = new byte[BUFFER_SIZE];
            int count;
            while ((count = input.read(buffer)) != -1) digest.update(buffer, 0, count);
        }
        return hex(digest.digest());
    }

    private static MessageDigest sha1Digest() throws IOException {
        try {
            return MessageDigest.getInstance("SHA-1");
        } catch (NoSuchAlgorithmException e) {
            throw new IOException("SHA-1 is unavailable on this device.", e);
        }
    }

    private static boolean isSha1(String hash) {
        return hash != null && hash.length() == 40 && hash.matches("(?i)[0-9a-f]{40}");
    }

    private static String hex(byte[] bytes) {
        StringBuilder builder = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            int b = value & 0xff;
            builder.append("0123456789abcdef".charAt(b >>> 4));
            builder.append("0123456789abcdef".charAt(b & 0x0f));
        }
        return builder.toString();
    }

    private static File partFile(File destination) {
        return new File(destination.getParentFile(), destination.getName() + ".part");
    }

    private static long saturatedAdd(long left, long right) {
        if (right > 0L && left > Long.MAX_VALUE - right) return Long.MAX_VALUE;
        return left + right;
    }

    private static String readAsset(Context context, String name) throws IOException {
        try (InputStream input = context.getAssets().open(name)) {
            java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            return new String(output.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static String readFile(File file) throws IOException {
        try (InputStream input = new BufferedInputStream(new FileInputStream(file));
             java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            return new String(output.toByteArray(), StandardCharsets.UTF_8);
        }
    }
}
