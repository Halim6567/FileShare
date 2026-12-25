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
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.text.format.Formatter;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.MimeTypeMap;
import android.widget.CheckBox;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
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
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public class MainActivity extends Activity {
    private static final int PICK = 1;
    private static final int PICK_FOLDER = 2;
    private static final int MAX_ROWS = 50;

    private Typeface titleFont, mediumFont, bodyFont;

    /** Rows of the files waiting to be downloaded, by offer id. */
    private final Map<String, View> offerRows = new LinkedHashMap<>();
    private final Set<String> unchecked = new HashSet<>();
    private final Handler ticker = new Handler(Looper.getMainLooper());
    private final Runnable tick = this::refreshIncoming;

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

        findViewById(R.id.acceptOffers).setOnClickListener(v -> {
            TransferServer s = ServerService.server;
            if (s != null) s.accept(choices(true));
        });
        findViewById(R.id.declineOffers).setOnClickListener(v -> {
            TransferServer s = ServerService.server;
            if (s != null) s.decline(choices(false));
        });
        findViewById(R.id.selectAll).setOnClickListener(v -> {
            List<String> all = choices(false);
            if (choices(true).size() < all.size()) unchecked.removeAll(all);
            else unchecked.addAll(all);
            refreshIncoming();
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
        AndroidStore.cancelIncoming(this);
        refresh();
    }

    @Override
    protected void onPause() {
        AndroidStore.onChange = null;
        ticker.removeCallbacks(tick);
        super.onPause();
    }

    // Finishing the activity would drop read access to the picked files
    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() { moveTaskToBack(true); }

    private void set(int id, CharSequence value) {
        ((TextView) findViewById(id)).setText(value);
    }

    /**
     * The listed files the user can still decide on: only the ticked ones, or all of them
     * including accepted files whose sender has gone quiet. Only what is on screen counts.
     */
    private List<String> choices(boolean tickedOnly) {
        List<String> ids = new ArrayList<>();
        TransferServer s = ServerService.server;
        if (s == null) return ids;
        for (TransferServer.Offer o : s.offers()) {
            if (!offerRows.containsKey(o.id)) continue;
            boolean stalled = o.state == TransferServer.Offer.State.ACCEPTED && !o.senderActive();
            if (choosable(o) ? !tickedOnly || !unchecked.contains(o.id) : stalled && !tickedOnly) ids.add(o.id);
        }
        return ids;
    }

    private static boolean choosable(TransferServer.Offer o) {
        return o.state == TransferServer.Offer.State.PENDING || o.state == TransferServer.Offer.State.FAILED;
    }

    private void refreshIncoming() {
        ticker.removeCallbacks(tick);
        TransferServer s = ServerService.server;
        List<TransferServer.Offer> open = new ArrayList<>();
        List<String> ids = new ArrayList<>();
        boolean unfinished = false, receiving = false;
        if (s != null) {
            for (TransferServer.Offer o : s.offers()) {
                if (o.state == TransferServer.Offer.State.DECLINED) continue;
                if (o.state == TransferServer.Offer.State.DONE) {
                    // a saved file keeps its row, so the next button does not jump under a finger
                    if (!offerRows.containsKey(o.id)) continue;
                } else {
                    unfinished = true;
                }
                if (o.state == TransferServer.Offer.State.UPLOADING) receiving = true;
                open.add(o);
                ids.add(o.id);
            }
        }
        if (!unfinished) {
            open.clear();
            ids.clear();
        }
        findViewById(R.id.incoming).setVisibility(open.isEmpty() ? View.GONE : View.VISIBLE);

        // rebuild only when the set of files changes, so a redraw never swallows a tap
        if (!ids.equals(new ArrayList<>(offerRows.keySet()))) {
            boolean arrived = !offerRows.keySet().containsAll(ids);
            LinearLayout list = (LinearLayout) findViewById(R.id.incomingList);
            list.removeAllViews();
            offerRows.clear();
            for (TransferServer.Offer o : open) {
                View row = getLayoutInflater().inflate(R.layout.row_offer, list, false);
                applyFonts(row);
                badge((ImageView) row.findViewById(R.id.badge), o.name);
                ((TextView) row.findViewById(R.id.name)).setText(o.name);
                row.setOnClickListener(v -> {
                    if (!choosable(o)) return;
                    if (!unchecked.remove(o.id)) unchecked.add(o.id);
                    refreshIncoming();
                });
                View get = row.findViewById(R.id.get);
                get.setContentDescription("Download " + o.name);
                get.setOnClickListener(v -> {
                    TransferServer server = ServerService.server;
                    if (server != null) server.accept(Collections.singletonList(o.id));
                });
                offerRows.put(o.id, row);
                list.addView(row);
            }
            if (arrived) ((ScrollView) findViewById(R.id.scroll)).smoothScrollTo(0, 0);
        }
        if (open.isEmpty()) return;

        int waiting = 0, ticked = 0, stalled = 0;
        for (TransferServer.Offer o : open) {
            View row = offerRows.get(o.id);
            boolean canChoose = choosable(o);
            CheckBox check = (CheckBox) row.findViewById(R.id.check);
            check.setVisibility(canChoose ? View.VISIBLE : View.INVISIBLE);
            check.setChecked(canChoose && !unchecked.contains(o.id));
            row.findViewById(R.id.get).setVisibility(canChoose ? View.VISIBLE : View.GONE);
            set(row, R.id.get, o.state == TransferServer.Offer.State.FAILED ? "Retry" : "Download");
            if (canChoose) {
                waiting++;
                if (check.isChecked()) ticked++;
            }

            String size = Formatter.formatFileSize(this, o.size);
            String meta;
            if (o.state == TransferServer.Offer.State.UPLOADING) {
                meta = "Receiving\u2026 " + (o.size > 0 ? o.received * 100 / o.size : 0) + "% of " + size;
            } else if (o.state == TransferServer.Offer.State.ACCEPTED) {
                meta = !o.senderActive() ? "Waiting for the sender's page"
                        : receiving ? "Queued" : "Starting\u2026";
                if (!o.senderActive()) stalled++;
            } else if (o.state == TransferServer.Offer.State.FAILED) {
                meta = "Failed  \u00B7  " + size;
            } else if (o.state == TransferServer.Offer.State.DONE) {
                meta = "\u2713 Saved  \u00B7  " + size;
            } else {
                meta = o.senderActive() ? size : size + "  \u00B7  sender's page looks closed";
            }
            set(row, R.id.meta, meta);
            ((TextView) row.findViewById(R.id.meta)).setTextColor(color(
                    o.state == TransferServer.Offer.State.DONE ? R.color.teal_text : R.color.muted));
        }

        View card = findViewById(R.id.incoming);
        set(card, R.id.incomingTitle, waiting > 0 ? "Waiting for you  \u00B7  " + waiting : "Receiving");
        findViewById(R.id.incomingNote).setVisibility(waiting > 0 ? View.VISIBLE : View.GONE);
        findViewById(R.id.selectAll).setVisibility(waiting > 0 ? View.VISIBLE : View.GONE);
        set(card, R.id.selectAll, ticked == waiting ? "Select none" : "Select all");
        findViewById(R.id.incomingButtons).setVisibility(waiting + stalled > 0 ? View.VISIBLE : View.GONE);
        set(card, R.id.acceptOffers, ticked > 0 ? "Download selected (" + ticked + ")" : "Download selected");
        View accept = findViewById(R.id.acceptOffers);
        accept.setEnabled(ticked > 0);
        accept.setAlpha(ticked > 0 ? 1f : 0.45f);

        ticker.postDelayed(tick, 700);
    }

    private static void set(View parent, int id, CharSequence value) {
        TextView t = (TextView) parent.findViewById(id);
        // setting the same text again would make screen readers repeat it
        if (!value.toString().contentEquals(t.getText())) t.setText(value);
    }

    private void refresh() {
        refreshIncoming();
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
        badge((ImageView) row.findViewById(R.id.badge), name);

        ((TextView) row.findViewById(R.id.name)).setText(name);
        ((TextView) row.findViewById(R.id.meta)).setText(meta);
        list.addView(row);
    }

    private void badge(ImageView badge, String name) {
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
        badge.setImageResource(icon);
        badge.setColorFilter(color(tint));
        badge.setBackgroundTintList(ColorStateList.valueOf(color(back)));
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
