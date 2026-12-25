package com.fileshare.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.webkit.MimeTypeMap;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

/** Reads shared files and saves incoming ones to the chosen folder, or Download/FileShare. */
final class AndroidStore implements TransferServer.Store {
    static final List<TransferServer.Item> SHARED = new CopyOnWriteArrayList<>();
    static final List<Received> RECEIVED = new CopyOnWriteArrayList<>();
    static final String DEFAULT_FOLDER = "Download/FileShare";

    static final class Received {
        final String name, note;
        Received(String name, String note) { this.name = name; this.note = note; }
    }
    static volatile Runnable onChange;
    private static final int INCOMING = 2;

    private final Context context;

    AndroidStore(Context context) { this.context = context.getApplicationContext(); }

    static void add(Context context, Uri uri) {
        String name = null;
        long size = -1, modified = 0;
        try (Cursor c = context.getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int n = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                int s = c.getColumnIndex(OpenableColumns.SIZE);
                if (n >= 0) name = c.getString(n);
                if (s >= 0 && !c.isNull(s)) size = c.getLong(s);
                // documents report milliseconds, the media library reports seconds
                int d = c.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED);
                int m = c.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED);
                if (d >= 0 && !c.isNull(d)) modified = c.getLong(d);
                else if (m >= 0 && !c.isNull(m)) modified = c.getLong(m) * 1000;
            }
        } catch (RuntimeException ignored) { }
        if (name == null) name = uri.getLastPathSegment();
        if (name == null) name = "file";
        SHARED.add(new TransferServer.Item(UUID.randomUUID().toString(), name, size, uri.toString(), modified));
    }

    /** The folder the user picked, or null for the default. */
    static Uri folder(Context context) {
        String saved = context.getSharedPreferences("settings", Context.MODE_PRIVATE).getString("folder", null);
        return saved == null ? null : Uri.parse(saved);
    }

    static void setFolder(Context context, Uri tree) {
        ContentResolver resolver = context.getContentResolver();
        int access = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
        Uri old = folder(context);
        if (tree != null) resolver.takePersistableUriPermission(tree, access);
        if (old != null && !old.equals(tree)) {
            try {
                resolver.releasePersistableUriPermission(old, access);
            } catch (SecurityException ignored) { }
        }
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit()
                .putString("folder", tree == null ? null : tree.toString()).apply();
    }

    static String folderLabel(Context context) {
        Uri tree = folder(context);
        if (tree == null) return DEFAULT_FOLDER;
        String id = DocumentsContract.getTreeDocumentId(tree);
        int colon = id.indexOf(':');
        if ("com.android.externalstorage.documents".equals(tree.getAuthority()) && colon >= 0) {
            String volume = id.substring(0, colon), path = id.substring(colon + 1);
            String root = volume.equals("primary") ? "Phone storage" : volume.equals("home") ? "Documents" : "SD card";
            return path.isEmpty() ? root : root + "/" + path;
        }
        Uri folder = DocumentsContract.buildDocumentUriUsingTree(tree, id);
        return displayName(context, folder, "Chosen folder");
    }

    private static String displayName(Context context, Uri uri, String otherwise) {
        try (Cursor c = context.getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int n = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (n >= 0 && c.getString(n) != null) return c.getString(n);
            }
        } catch (RuntimeException ignored) { }
        return otherwise;
    }

    private void received(final String name, String note) {
        RECEIVED.add(new Received(name, note));
        changed();
        new Handler(Looper.getMainLooper()).post(
                () -> Toast.makeText(context, "Received: " + name, Toast.LENGTH_SHORT).show());
    }

    private static void changed() {
        Runnable r = onChange;
        if (r != null) r.run();
    }

    @Override
    public List<TransferServer.Item> shared() { return SHARED; }

    /** Files are only listed at this point; the user decides what gets downloaded. */
    @Override
    public void offered(List<TransferServer.Offer> added) {
        if (added.isEmpty()) return;
        final String what = added.size() == 1 ? added.get(0).name : added.size() + " files";
        new Handler(Looper.getMainLooper()).post(
                () -> Toast.makeText(context, "Waiting for your OK: " + what, Toast.LENGTH_SHORT).show());
        // the app sets onChange only while it is on screen
        if (onChange == null) notifyIncoming(what);
    }

    @Override
    public void offersChanged() {
        changed();
        TransferServer s = ServerService.server;
        if (s == null) return;
        for (TransferServer.Offer o : s.offers()) {
            if (o.state == TransferServer.Offer.State.PENDING) return;
        }
        cancelIncoming(context);
    }

    @SuppressWarnings("deprecation")
    private void notifyIncoming(String what) {
        NotificationManager manager = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(new NotificationChannel(
                    "incoming", "Incoming files", NotificationManager.IMPORTANCE_HIGH));
            b = new Notification.Builder(context, "incoming");
        } else {
            b = new Notification.Builder(context)
                    .setPriority(Notification.PRIORITY_HIGH)
                    .setDefaults(Notification.DEFAULT_SOUND);
        }
        PendingIntent open = PendingIntent.getActivity(context, 0, new Intent(context, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE);
        manager.notify(INCOMING, b.setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("Files waiting for you")
                .setContentText(what + "  \u00B7  Tap to choose")
                .setContentIntent(open)
                .setAutoCancel(true)
                .build());
    }

    static void cancelIncoming(Context context) {
        ((NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE)).cancel(INCOMING);
    }

    @Override
    public byte[] font(String name) {
        try (InputStream in = context.getAssets().open(name + ".ttf")) {
            ByteArrayOutputStream all = new ByteArrayOutputStream();
            byte[] buf = new byte[16 * 1024];
            for (int n; (n = in.read(buf)) != -1; ) all.write(buf, 0, n);
            return all.toByteArray();
        } catch (IOException e) {
            return null;
        }
    }

    @Override
    public InputStream open(TransferServer.Item item) throws IOException {
        InputStream in = context.getContentResolver().openInputStream(Uri.parse(item.source));
        if (in == null) throw new IOException("cannot open");
        return in;
    }

    @Override
    public TransferServer.Upload create(String name, long modified) throws IOException {
        String note = "Saved in " + DEFAULT_FOLDER;
        Uri tree = folder(context);
        if (tree != null) {
            // Android 11+ only lets a file keep its date if it was saved through the media library
            String library = libraryPath(tree);
            if (library != null && modified > 0) {
                try {
                    requireFolder(tree);
                    return createModern(library, name, "Saved in " + folderLabel(context), modified);
                } catch (IOException | RuntimeException ignored) { }
            }
            try {
                return createInFolder(tree, name, modified);
            } catch (IOException | RuntimeException e) {
                // the folder was deleted or access was removed: keep the file anyway
                note = "Chosen folder unavailable, saved in " + DEFAULT_FOLDER;
            }
        }
        return Build.VERSION.SDK_INT >= 29
                ? createModern(Environment.DIRECTORY_DOWNLOADS + "/FileShare", name, note, modified)
                : createLegacy(name, note, modified);
    }

    /** "Documents/MyShare" for a chosen folder the media library can also save into, else null. */
    private static String libraryPath(Uri tree) {
        if (Build.VERSION.SDK_INT < 29
                || !"com.android.externalstorage.documents".equals(tree.getAuthority())) return null;
        String id = DocumentsContract.getTreeDocumentId(tree);
        String path;
        if (id.startsWith("primary:")) path = id.substring(8);
        else if (id.startsWith("home:")) path = Environment.DIRECTORY_DOCUMENTS + "/" + id.substring(5);
        else return null;
        String top = path.split("/", 2)[0];
        return top.equals(Environment.DIRECTORY_DOWNLOADS) || top.equals(Environment.DIRECTORY_DOCUMENTS)
                ? path : null;
    }

    private void requireFolder(Uri tree) throws IOException {
        Uri folder = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
        try (Cursor c = context.getContentResolver().query(
                folder, new String[]{DocumentsContract.Document.COLUMN_DOCUMENT_ID}, null, null, null)) {
            if (c == null || !c.moveToFirst()) throw new IOException("folder is gone");
        }
    }

    private TransferServer.Upload createInFolder(Uri tree, final String name, final long modified)
            throws IOException {
        final ContentResolver resolver = context.getContentResolver();
        Uri parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
        final Uri file = DocumentsContract.createDocument(resolver, parent, mime(name), name);
        if (file == null) throw new IOException("cannot create");
        final OutputStream out = resolver.openOutputStream(file);
        if (out == null) {
            DocumentsContract.deleteDocument(resolver, file);
            throw new IOException("cannot write");
        }
        final String note = "Saved in " + folderLabel(context);
        return new TransferServer.Upload() {
            public OutputStream stream() { return out; }
            public void commit() {
                received(displayName(context, file, name), dated(note, keepDate(file, null, modified)));
            }
            public void abort() {
                try {
                    DocumentsContract.deleteDocument(resolver, file);
                } catch (IOException | RuntimeException ignored) { }
            }
        };
    }

    /**
     * Gives a saved file the date of the original. Android does not allow this in every version
     * and folder, so the caller is told whether it worked.
     */
    private boolean keepDate(Uri file, File path, long modified) {
        if (modified <= 0) return true;
        if (path != null && path.setLastModified(modified)) return true;
        try (ParcelFileDescriptor open = context.getContentResolver().openFileDescriptor(file, "rw")) {
            return open != null && new File("/proc/self/fd/" + open.getFd()).setLastModified(modified);
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    private static String dated(String note, boolean kept) {
        return kept ? note : note + "  \u00B7  original date not kept";
    }

    @SuppressWarnings("deprecation")
    private File pathOf(Uri media) {
        try (Cursor c = context.getContentResolver().query(
                media, new String[]{MediaStore.MediaColumns.DATA}, null, null, null)) {
            if (c != null && c.moveToFirst() && c.getString(0) != null) return new File(c.getString(0));
        } catch (RuntimeException ignored) { }
        return null;
    }

    private void scan(File file) {
        MediaScannerConnection.scanFile(context, new String[]{file.getPath()}, null, null);
    }

    private static String mime(String name) {
        int dot = name.lastIndexOf('.');
        String type = dot < 0 ? null
                : MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substring(dot + 1).toLowerCase(Locale.US));
        return type == null ? "application/octet-stream" : type;
    }

    private TransferServer.Upload createModern(String folder, final String name, final String note,
            final long modified) throws IOException {
        final ContentResolver resolver = context.getContentResolver();
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        v.put(MediaStore.MediaColumns.MIME_TYPE, mime(name));
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, folder);
        v.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri collection = folder.startsWith(Environment.DIRECTORY_DOWNLOADS)
                ? MediaStore.Downloads.EXTERNAL_CONTENT_URI : MediaStore.Files.getContentUri("external_primary");
        final Uri uri = resolver.insert(collection, v);
        if (uri == null) throw new IOException("cannot create");
        final OutputStream out = resolver.openOutputStream(uri);
        if (out == null) {
            resolver.delete(uri, null, null);
            throw new IOException("cannot write");
        }
        return new TransferServer.Upload() {
            public OutputStream stream() { return out; }
            public void commit() {
                ContentValues done = new ContentValues();
                done.put(MediaStore.MediaColumns.IS_PENDING, 0);
                resolver.update(uri, done, null, null);
                File path = modified > 0 ? pathOf(uri) : null;
                boolean kept = keepDate(uri, path, modified);
                // let the gallery and file managers see the new date
                if (kept && path != null) scan(path);
                received(displayName(context, uri, name), dated(note, kept));
            }
            public void abort() { resolver.delete(uri, null, null); }
        };
    }

    @SuppressWarnings("deprecation")
    private synchronized TransferServer.Upload createLegacy(String name, final String note, final long modified)
            throws IOException {
        File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "FileShare");
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("cannot create folder");
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        File target = new File(dir, name);
        File part = new File(dir, name + ".part");
        for (int i = 1; target.exists() || part.exists(); i++) {
            target = new File(dir, base + " (" + i + ")" + ext);
            part = new File(target.getPath() + ".part");
        }
        final File finalTarget = target;
        final File finalPart = part;
        final OutputStream out = new FileOutputStream(finalPart);
        return new TransferServer.Upload() {
            public OutputStream stream() { return out; }
            public void commit() throws IOException {
                if (!finalPart.renameTo(finalTarget)) throw new IOException("cannot save");
                boolean kept = keepDate(Uri.fromFile(finalTarget), finalTarget, modified);
                scan(finalTarget);
                received(finalTarget.getName(), dated(note, kept));
            }
            public void abort() { finalPart.delete(); }
        };
    }
}
