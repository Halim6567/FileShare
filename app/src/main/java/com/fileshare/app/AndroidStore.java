package com.fileshare.app;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.webkit.MimeTypeMap;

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

/** Reads shared files and saves incoming ones to Download/FileShare. */
final class AndroidStore implements TransferServer.Store {
    static final List<TransferServer.Item> SHARED = new CopyOnWriteArrayList<>();
    static final List<String> RECEIVED = new CopyOnWriteArrayList<>();
    static volatile Runnable onChange;

    private final Context context;

    AndroidStore(Context context) { this.context = context.getApplicationContext(); }

    static void add(Context context, Uri uri) {
        String name = null;
        long size = -1;
        try (Cursor c = context.getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int n = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                int s = c.getColumnIndex(OpenableColumns.SIZE);
                if (n >= 0) name = c.getString(n);
                if (s >= 0 && !c.isNull(s)) size = c.getLong(s);
            }
        } catch (RuntimeException ignored) { }
        if (name == null) name = uri.getLastPathSegment();
        if (name == null) name = "file";
        SHARED.add(new TransferServer.Item(UUID.randomUUID().toString(), name, size, uri.toString()));
    }

    private static void changed() {
        Runnable r = onChange;
        if (r != null) r.run();
    }

    @Override
    public List<TransferServer.Item> shared() { return SHARED; }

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
    public TransferServer.Upload create(String name) throws IOException {
        return Build.VERSION.SDK_INT >= 29 ? createModern(name) : createLegacy(name);
    }

    private static String mime(String name) {
        int dot = name.lastIndexOf('.');
        String type = dot < 0 ? null
                : MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substring(dot + 1).toLowerCase(Locale.US));
        return type == null ? "application/octet-stream" : type;
    }

    private TransferServer.Upload createModern(final String name) throws IOException {
        final ContentResolver resolver = context.getContentResolver();
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        v.put(MediaStore.MediaColumns.MIME_TYPE, mime(name));
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/FileShare");
        v.put(MediaStore.MediaColumns.IS_PENDING, 1);
        final Uri uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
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
                RECEIVED.add(name);
                changed();
            }
            public void abort() { resolver.delete(uri, null, null); }
        };
    }

    @SuppressWarnings("deprecation")
    private synchronized TransferServer.Upload createLegacy(String name) throws IOException {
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
                MediaScannerConnection.scanFile(context, new String[]{finalTarget.getPath()}, null, null);
                RECEIVED.add(finalTarget.getName());
                changed();
            }
            public void abort() { finalPart.delete(); }
        };
    }
}
