package com.blackmask.jarvis;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Thief photo page (v4.9.88): photos taken on suspicious tries,
 * newest first, with time + reason. Tap to see big, Share sends it
 * wherever Arif chooses himself (never auto-sent), delete per photo
 * or all. If App Lock is set, its PIN is asked before anything
 * shows - a thief holding the phone must not browse/delete these.
 */
public class ThiefPhotoActivity extends Activity {

    private LinearLayout rows;
    private TextView countLine;
    private boolean unlocked = false;

    @Override
    protected void attachBaseContext(Context newBase) {
        super.attachBaseContext(LocaleHelper.wrap(newBase));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_thief_photo);
        EdgeToEdge.applyWithSkyPages(this);
        rows = findViewById(R.id.thiefRows);
        countLine = findViewById(R.id.thiefCount);
        Button deleteAll = findViewById(R.id.thiefDeleteAllBtn);
        deleteAll.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setTitle(R.string.thief_delete_all)
                .setMessage(R.string.thief_delete_confirm)
                .setPositiveButton(R.string.thief_delete_all, (d, w) -> {
                    for (File f : ThiefPhoto.listPhotos(this)) {
                        deletePhoto(f);
                    }
                    refresh();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show());
        SharedPreferences p = getSharedPreferences("jarvis", MODE_PRIVATE);
        String lockPin = p.getString("applock_pin", "");
        if (p.getBoolean("applock_on", false) && !lockPin.isEmpty()) {
            askPin(lockPin);
        } else {
            unlocked = true;
            refresh();
        }
    }

    private void askPin(final String lockPin) {
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_NUMBER
                | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        input.setHint(R.string.thief_pin_hint);
        new AlertDialog.Builder(this)
                .setTitle(R.string.thief_title)
                .setMessage(R.string.thief_pin_msg)
                .setView(input)
                .setCancelable(false)
                .setPositiveButton(android.R.string.ok, (d, w) -> {
                    if (input.getText().toString().trim().equals(lockPin)) {
                        unlocked = true;
                        refresh();
                    } else {
                        Toast.makeText(this, R.string.applock_wrong_pin,
                                Toast.LENGTH_LONG).show();
                        finish();
                    }
                })
                .setNegativeButton(android.R.string.cancel, (d, w) -> finish())
                .show();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (unlocked) refresh();
    }

    private void refresh() {
        if (rows == null) return;
        rows.removeAllViews();
        List<File> photos = ThiefPhoto.listPhotos(this);
        getSharedPreferences("jarvis", MODE_PRIVATE).edit()
                .putInt("thief_unseen", 0)
                .putBoolean("thief_pending_notify", false).apply();
        countLine.setText(photos.isEmpty()
                ? getString(R.string.thief_none)
                : getString(R.string.thief_count, photos.size()));
        for (File f : photos) {
            rows.addView(photoCard(f));
        }
    }

    private LinearLayout photoCard(final File f) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundResource(R.drawable.rounded_card_glass);
        int pad = dp(12);
        card.setPadding(pad, pad, pad, pad);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(12);
        card.setLayoutParams(lp);

        ImageView iv = new ImageView(this);
        iv.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(220)));
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        Bitmap bmp = decodeSampled(f, 720);
        if (bmp != null) iv.setImageBitmap(bmp);
        iv.setOnClickListener(v -> showBig(f));
        card.addView(iv);

        TextView info = new TextView(this);
        info.setTextColor(0xFFFFFFFF);
        info.setTextSize(13);
        info.setPadding(0, dp(8), 0, dp(8));
        info.setText(metaText(f));
        card.addView(info);

        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        Button share = new Button(this);
        share.setText(R.string.thief_share);
        share.setBackgroundResource(R.drawable.btn_primary);
        share.setTextColor(0xFFFFFFFF);
        share.setLayoutParams(new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        share.setOnClickListener(v -> sharePhoto(f));
        btns.addView(share);
        Button del = new Button(this);
        del.setText(R.string.thief_delete);
        del.setBackgroundResource(R.drawable.btn_dark);
        del.setTextColor(0xFFFF2A3C);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        dlp.leftMargin = dp(8);
        del.setLayoutParams(dlp);
        del.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setMessage(R.string.thief_delete_confirm)
                .setPositiveButton(R.string.thief_delete, (d, w) -> {
                    deletePhoto(f);
                    refresh();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show());
        btns.addView(del);
        card.addView(btns);
        return card;
    }

    private void showBig(File f) {
        ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        Bitmap bmp = decodeSampled(f, 1600);
        if (bmp != null) iv.setImageBitmap(bmp);
        new AlertDialog.Builder(this)
                .setTitle(metaText(f))
                .setView(iv)
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    private void sharePhoto(File f) {
        try {
            Uri uri = ThiefPhotoProvider.uriFor(f);
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("image/jpeg");
            send.putExtra(Intent.EXTRA_STREAM, uri);
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(send, getString(R.string.thief_share)));
        } catch (Exception e) {
            Toast.makeText(this, R.string.thief_share_failed, Toast.LENGTH_LONG).show();
        }
    }

    private void deletePhoto(File f) {
        String base = f.getName().replace(".jpg", "");
        new File(ThiefPhoto.photoDir(this), base + ".txt").delete();
        f.delete();
    }

    private String metaText(File f) {
        long when = f.lastModified();
        String reason = "";
        String loc = "";
        File meta = new File(ThiefPhoto.photoDir(this),
                f.getName().replace(".jpg", ".txt"));
        try (BufferedReader br = new BufferedReader(new FileReader(meta))) {
            String l1 = br.readLine();
            String l2 = br.readLine();
            String l3 = br.readLine();
            if (l1 != null) when = Long.parseLong(l1.trim());
            if (l2 != null) reason = l2.trim();
            if (l3 != null) loc = l3.trim();
        } catch (Exception ignored) {}
        String time = new SimpleDateFormat("dd MMM, HH:mm", Locale.getDefault())
                .format(new Date(when));
        StringBuilder sb = new StringBuilder();
        sb.append(time);
        if (!reason.isEmpty()) {
            sb.append("  •  ").append(ThiefPhoto.reasonLabel(this, reason));
        }
        if (!loc.isEmpty()) sb.append("\n").append(loc);
        return sb.toString();
    }

    private Bitmap decodeSampled(File f, int maxDim) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            int sample = 1;
            while (Math.max(o.outWidth, o.outHeight) / sample > maxDim) sample *= 2;
            BitmapFactory.Options o2 = new BitmapFactory.Options();
            o2.inSampleSize = sample;
            return BitmapFactory.decodeFile(f.getAbsolutePath(), o2);
        } catch (Exception e) {
            return null;
        }
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
