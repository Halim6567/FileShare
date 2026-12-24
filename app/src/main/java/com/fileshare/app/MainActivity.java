package com.fileshare.app;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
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
import java.util.List;

public class MainActivity extends Activity {
    private static final int PICK = 1;

    private Button toggle;
    private ImageView qr;
    private TextView info, files;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int p = (int) (16 * getResources().getDisplayMetrics().density);
        box.setPadding(p, p, p, p);

        TextView title = text(box, 24);
        title.setText("FileShare");
        title.setTypeface(Typeface.DEFAULT_BOLD);
        text(box, 14).setText("দুই ডিভাইস একই Wi-Fi-তে রাখুন, অথবা এক ফোনের হটস্পটে অন্যটি যুক্ত করুন। ইন্টারনেট লাগে না।");

        button(box, "ফাইল বাছুন (ছবি, ভিডিও, অডিও, যেকোনো)", v -> pick());
        toggle = button(box, "", v -> {
            if (ServerService.server == null) startSharing();
            else stopService(new Intent(this, ServerService.class));
        });

        qr = new ImageView(this);
        qr.setAdjustViewBounds(true);
        box.addView(qr);
        info = text(box, 18);
        info.setGravity(Gravity.CENTER_HORIZONTAL);
        info.setTextIsSelectable(true);

        files = text(box, 15);
        button(box, "শেয়ার তালিকা মুছুন", v -> {
            AndroidStore.SHARED.clear();
            refresh();
        });

        ScrollView scroll = new ScrollView(this);
        scroll.setFitsSystemWindows(true);
        scroll.addView(box);
        setContentView(scroll);

        askPermissions();
        if (state == null) take(getIntent());
    }

    private TextView text(LinearLayout box, int sp) {
        TextView t = new TextView(this);
        t.setTextSize(sp);
        t.setPadding(0, 12, 0, 12);
        box.addView(t);
        return t;
    }

    private Button button(LinearLayout box, String label, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setOnClickListener(click);
        box.addView(b);
        return b;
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
            Toast.makeText(this, "ফাইল গ্রহণ করতে Storage অনুমতি লাগবে", Toast.LENGTH_LONG).show();
            askPermissions();
        }
        Intent i = new Intent(this, ServerService.class);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
        else startService(i);
    }

    private void pick() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        startActivityForResult(i, PICK);
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != PICK || result != RESULT_OK || data == null) return;
        ClipData clip = data.getClipData();
        if (clip != null) {
            for (int i = 0; i < clip.getItemCount(); i++) AndroidStore.add(this, clip.getItemAt(i).getUri());
        } else if (data.getData() != null) {
            AndroidStore.add(this, data.getData());
        }
        if (ServerService.server == null) startSharing();
        refresh();
    }

    /** গ্যালারি বা অন্য অ্যাপ থেকে "Share" করলে। */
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
            // অন্য অ্যাপ আমাদের নিজস্ব ফাইল পড়িয়ে নিতে না পারে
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

    // Activity বন্ধ হলে বাছা ফাইল পড়ার অনুমতি চলে যায়, তাই পেছনে সরানো হয়
    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() { moveTaskToBack(true); }

    private void refresh() {
        TransferServer s = ServerService.server;
        toggle.setText(s == null ? "শেয়ার চালু করুন" : "শেয়ার বন্ধ করুন");
        qr.setImageBitmap(null);
        if (s == null) {
            info.setText("");
        } else {
            List<String> ips = addresses();
            if (ips.isEmpty()) {
                info.setText("Wi-Fi বা হটস্পট চালু করুন, তারপর অ্যাপে ফিরে আসুন");
            } else {
                String base = "http://" + ips.get(0) + ":" + s.port();
                qr.setImageBitmap(qrCode(base + "/?pin=" + s.pin()));
                StringBuilder t = new StringBuilder("অন্য ডিভাইসে QR স্ক্যান করুন, অথবা ব্রাউজারে লিখুন:\n\n")
                        .append(base).append("\nPIN: ").append(s.pin());
                for (int i = 1; i < ips.size(); i++) {
                    t.append("\n\nকাজ না করলে: http://").append(ips.get(i)).append(':').append(s.port());
                }
                info.setText(t);
            }
        }
        StringBuilder t = new StringBuilder("শেয়ার করা ফাইল (" + AndroidStore.SHARED.size() + ")\n");
        for (TransferServer.Item i : AndroidStore.SHARED) t.append("• ").append(i.name).append('\n');
        t.append("\nএসেছে, Download/FileShare ফোল্ডারে (").append(AndroidStore.RECEIVED.size()).append(")\n");
        for (String n : AndroidStore.RECEIVED) t.append("• ").append(n).append('\n');
        files.setText(t);
    }

    /** হটস্পট/Wi-Fi ঠিকানা আগে, মোবাইল ডেটা বাদ। */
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
                for (int x = 0; x < size; x++) px[y * size + x] = m.get(x, y) ? Color.BLACK : Color.WHITE;
            }
            return Bitmap.createBitmap(px, size, size, Bitmap.Config.RGB_565);
        } catch (WriterException e) {
            return null;
        }
    }
}
