package com.fileshare.app;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.text.format.Formatter;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.MimeTypeMap;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity {
    private static final int PICK = 1;
    private static final int PICK_FOLDER = 2;
    private static final int MAX_ROWS = 50;

    private Typeface titleFont, mediumFont, bodyFont;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.activity_main);
        titleFont = Typeface.createFromAsset(getAssets(), "title.ttf");
        mediumFont = Typeface.createFromAsset(getAssets(), "medium.ttf");
        bodyFont = Typeface.createFromAsset(getAssets(), "body.ttf");
        applyFonts(findViewById(R.id.root));
        fitSystemBars();

        findViewById(R.id.pickPhotos).setOnClickListener(v -> pick("image/*"));
        findViewById(R.id.pickVideos).setOnClickListener(v -> pick("video/*"));
        findViewById(R.id.pickMusic).setOnClickListener(v -> pick("audio/*"));
        findViewById(R.id.pickFiles).setOnClickListener(v -> pick("*/*"));
        findViewById(R.id.toggle).setOnClickListener(v -> {
            if (ServerService.server == null) startSharing();
            else stopService(new Intent(this, ServerService.class));
        });
        findViewById(R.id.clear).setOnClickListener(v -> {
            AndroidStore.SHARED.clear();
            refresh();
        });

        findViewById(R.id.changeFolder).setOnClickListener(v -> pickFolder());
        findViewById(R.id.defaultFolder).setOnClickListener(v -> {
            AndroidStore.setFolder(this, null);
            refresh();
        });

        askPermissions();
        if (state == null) take(getIntent());
    }

    /** Android 15 draws apps behind the system bars, so make room for them. */
    @SuppressWarnings("deprecation")
    private void fitSystemBars() {
        findViewById(R.id.root).setOnApplyWindowInsetsListener((root, insets) -> {
            View spacer = findViewById(R.id.statusSpacer);
            ViewGroup.LayoutParams size = spacer.getLayoutParams();
            size.height = insets.getSystemWindowInsetTop();
            spacer.setLayoutParams(size);
            root.setPadding(insets.getSystemWindowInsetLeft(), 0,
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets.consumeSystemWindowInsets();
        });
    }

    private void applyFonts(View v) {
        if (v instanceof TextView) {
            Object tag = v.getTag();
            ((TextView) v).setTypeface("title".equals(tag) ? titleFont : "medium".equals(tag) ? mediumFont : bodyFont);
        } else if (v instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) v;
            for (int i = 0; i < group.getChildCount(); i++) applyFonts(group.getChildAt(i));
        }
    }

    private void askPermissions() {
        List<String> wanted = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 33) wanted.add(Manifest.permission.POST_NOTIFICATIONS);
        if (Build.VERSION.SDK_INT < 29) wanted.add(Manifest.permission.WRITE_EXTERNAL_STORAGE);
        List<String> missing = new ArrayList<>();
        for (String s : wanted) {
            if (checkSelfPermission(s) != PackageManager.PERMISSION_GRANTED) missing.add(s);
        }
        if (!missing.isEmpty()) requestPermissions(missing.toArray(new String[0]), 2);
    }

    private void startSharing() {
        if (Build.VERSION.SDK_INT < 29
                && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, "Storage permission is needed to receive files", Toast.LENGTH_LONG).show();
            askPermissions();
        }
        Intent i = new Intent(this, ServerService.class);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
        else startService(i);
    }

    private void pick(String type) {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType(type);
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        startActivityForResult(i, PICK);
    }

    /** Lets the user choose where incoming files are saved. */
    private void pickFolder() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        if (Build.VERSION.SDK_INT >= 26) {
            i.putExtra(DocumentsContract.EXTRA_INITIAL_URI, DocumentsContract.buildDocumentUri(
                    "com.android.externalstorage.documents", "primary:Documents"));
        }
        startActivityForResult(i, PICK_FOLDER);
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (result != RESULT_OK || data == null) return;
        if (request == PICK_FOLDER && data.getData() != null) {
            try {
                AndroidStore.setFolder(this, data.getData());
            } catch (SecurityException e) {
                Toast.makeText(this, "That folder can't be used. Pick another one.", Toast.LENGTH_LONG).show();
            }
            refresh();
        }
        if (request != PICK) return;
        ClipData clip = data.getClipData();
        if (clip != null) {
            for (int i = 0; i < clip.getItemCount(); i++) AndroidStore.add(this, clip.getItemAt(i).getUri());
        } else if (data.getData() != null) {
            AndroidStore.add(this, data.getData());
        }
        if (ServerService.server == null) startSharing();
        refresh();
    }

    /** Files sent here with "Share" from the gallery or another app. */
    @SuppressWarnings("deprecation")
    private void take(Intent intent) {
        if (intent == null) return;
        List<Uri> uris = new ArrayList<>();
        if (Intent.ACTION_SEND.equals(intent.getAction())) {
            Uri u = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (u != null) uris.add(u);
        } else if (Intent.ACTION_SEND_MULTIPLE.equals(intent.getAction())) {
            ArrayList<Uri> list = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (list != null) uris.addAll(list);
        }
        for (Uri u : uris) {
            // other apps must not make us read our own private files
            if ("content".equals(u.getScheme())) AndroidStore.add(this, u);
        }
        if (!uris.isEmpty() && ServerService.server == null) startSharing();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        take(intent);
        refresh();
    }

    @Override
    protected void onResume() {
        super.onResume();
        AndroidStore.onChange = () -> runOnUiThread(this::refresh);
        refresh();
    }

    @Override
    protected void onPause() {
        AndroidStore.onChange = null;
        super.onPause();
    }

    // Finishing the activity would drop read access to the picked files
    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() { moveTaskToBack(true); }

    private void set(int id, CharSequence value) {
        ((TextView) findViewById(id)).setText(value);
    }

    private void refresh() {
        TransferServer s = ServerService.server;
        List<String> ips = s == null ? new ArrayList<String>() : addresses();

        set(R.id.status, s == null ? "\u25CB  Not sharing" : "\u25CF  Sharing now");
        TextView toggle = (TextView) findViewById(R.id.toggle);
        toggle.setText(s == null ? "Start Sharing" : "Stop Sharing");
        toggle.setBackgroundResource(s == null ? R.drawable.bg_button_primary : R.drawable.bg_button_stop);
        toggle.setTextColor(color(s == null ? R.color.card : R.color.coral));

        findViewById(R.id.connect).setVisibility(ips.isEmpty() ? View.GONE : View.VISIBLE);
        findViewById(R.id.idle).setVisibility(ips.isEmpty() ? View.VISIBLE : View.GONE);
        if (s == null) {
            set(R.id.headline, "Ready when you are");
            set(R.id.hint, "Start sharing to get your QR code.");
        } else if (ips.isEmpty()) {
            set(R.id.headline, "No network yet");
            set(R.id.hint, "Turn on Wi-Fi or your hotspot, then return to the app.");
        } else {
            String base = "http://" + ips.get(0) + ":" + s.port();
            ((ImageView) findViewById(R.id.qr)).setImageBitmap(qrCode(base + "/?pin=" + s.pin()));
            set(R.id.url, base);
            set(R.id.pin, s.pin());
            StringBuilder other = new StringBuilder();
            for (int i = 1; i < ips.size(); i++) {
                other.append("If that fails, try http://").append(ips.get(i)).append(':').append(s.port()).append('\n');
            }
            set(R.id.alternates, other.toString().trim());
            findViewById(R.id.alternates).setVisibility(ips.size() > 1 ? View.VISIBLE : View.GONE);
        }

        set(R.id.sharedTitle, "Sharing  \u00B7  " + AndroidStore.SHARED.size());
        findViewById(R.id.clear).setVisibility(AndroidStore.SHARED.isEmpty() ? View.INVISIBLE : View.VISIBLE);
        LinearLayout shared = (LinearLayout) findViewById(R.id.sharedList);
        shared.removeAllViews();
        for (TransferServer.Item i : AndroidStore.SHARED) {
            if (shared.getChildCount() >= MAX_ROWS) break;
            addRow(shared, i.name, i.size < 0 ? "Ready to download" : Formatter.formatFileSize(this, i.size));
        }
        if (shared.getChildCount() == 0) addEmpty(shared, "Pick something above to share it.");
        else addMore(shared, AndroidStore.SHARED.size() - MAX_ROWS);

        set(R.id.folderName, AndroidStore.folderLabel(this));
        findViewById(R.id.defaultFolder).setVisibility(AndroidStore.folder(this) == null ? View.GONE : View.VISIBLE);

        set(R.id.receivedTitle, "Received  \u00B7  " + AndroidStore.RECEIVED.size());
        LinearLayout received = (LinearLayout) findViewById(R.id.receivedList);
        received.removeAllViews();
        for (int i = AndroidStore.RECEIVED.size() - 1; i >= 0 && received.getChildCount() < MAX_ROWS; i--) {
            AndroidStore.Received file = AndroidStore.RECEIVED.get(i);
            addRow(received, file.name, file.note);
        }
        if (received.getChildCount() == 0) addEmpty(received, "Incoming files will appear here.");
        else addMore(received, AndroidStore.RECEIVED.size() - MAX_ROWS);
    }

    private int color(int id) {
        return getResources().getColor(id, getTheme());
    }

    private void addRow(LinearLayout list, String name, String meta) {
        View row = getLayoutInflater().inflate(R.layout.row_file, list, false);
        applyFonts(row);
        int dot = name.lastIndexOf('.');
        String ext = dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.US);
        String type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
        if (type == null) type = "";

        int icon = R.drawable.ic_file, tint = R.color.file, back = R.color.file_bg;
        if (type.startsWith("image/")) {
            icon = R.drawable.ic_photo; tint = R.color.photo; back = R.color.photo_bg;
        } else if (type.startsWith("video/")) {
            icon = R.drawable.ic_video; tint = R.color.video; back = R.color.video_bg;
        } else if (type.startsWith("audio/")) {
            icon = R.drawable.ic_music; tint = R.color.music; back = R.color.music_bg;
        } else if (ext.equals("apk")) {
            icon = R.drawable.ic_apk; tint = R.color.apk; back = R.color.apk_bg;
        }
        ImageView badge = (ImageView) row.findViewById(R.id.badge);
        badge.setImageResource(icon);
        badge.setColorFilter(color(tint));
        badge.setBackgroundTintList(ColorStateList.valueOf(color(back)));

        ((TextView) row.findViewById(R.id.name)).setText(name);
        ((TextView) row.findViewById(R.id.meta)).setText(meta);
        list.addView(row);
    }

    private void addEmpty(LinearLayout list, String message) {
        TextView t = new TextView(this);
        t.setText(message);
        t.setTypeface(bodyFont);
        t.setTextSize(13);
        t.setTextColor(color(R.color.muted));
        t.setPadding(0, 18, 0, 0);
        list.addView(t);
    }

    private void addMore(LinearLayout list, int hidden) {
        if (hidden > 0) addEmpty(list, "and " + hidden + " more");
    }

    /** Hotspot and Wi-Fi addresses first; mobile data is skipped. */
    private static List<String> addresses() {
        List<String> wifi = new ArrayList<>(), other = new ArrayList<>();
        try {
            for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!n.isUp() || n.isLoopback()) continue;
                String name = n.getName();
                if (name.startsWith("rmnet") || name.startsWith("ccmni") || name.startsWith("tun")) continue;
                for (InetAddress a : Collections.list(n.getInetAddresses())) {
                    if (!(a instanceof Inet4Address) || !a.isSiteLocalAddress()) continue;
                    boolean isWifi = name.startsWith("wlan") || name.startsWith("ap") || name.startsWith("swlan");
                    (isWifi ? wifi : other).add(a.getHostAddress());
                }
            }
        } catch (SocketException ignored) { }
        wifi.addAll(other);
        return wifi;
    }

    private static Bitmap qrCode(String value) {
        try {
            int size = 600;
            BitMatrix m = new QRCodeWriter().encode(value, BarcodeFormat.QR_CODE, size, size);
            int[] px = new int[size * size];
            for (int y = 0; y < size; y++) {
                for (int x = 0; x < size; x++) px[y * size + x] = m.get(x, y) ? 0xFF12313A : 0xFFFFFFFF;
            }
            return Bitmap.createBitmap(px, size, size, Bitmap.Config.RGB_565);
        } catch (WriterException e) {
            return null;
        }
    }
}
