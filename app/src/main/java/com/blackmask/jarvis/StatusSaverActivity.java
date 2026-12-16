package com.blackmask.jarvis;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.UriPermission;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaMetadataRetriever;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * WhatsApp Status Saver (v4.9.61), on its own page.
 *
 * WhatsApp keeps already-viewed statuses in a hidden ".Statuses" cache
 * folder. Android does not let an app read another app's media folder
 * directly, so the user grants that one folder once through the system
 * folder picker (SAF). The grant is persisted, so it is a one-time step.
 * Only statuses already viewed in WhatsApp exist in that folder, so
 * only those can appear here. No broad storage permission is used.
 */
public class StatusSaverActivity extends Activity {

    private static final int REQ_TREE = 6101;
    private static final String PREF_TREE = "status_tree_uri";

    private TextView statusText;
    private Button grantBtn;
    private GridLayout grid;
    private final ExecutorService io = Executors.newFixedThreadPool(3);
    private final Map<String, Bitmap> thumbCache =
            Collections.synchronizedMap(new HashMap<String, Bitmap>());
    private volatile boolean loading = false;

    private static class Item {
        Uri uri;
        String name;
        String mime;
        long modified;
        boolean video;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        FrameLayout root = new FrameLayout(this);
        root.addView(new HomeBackgroundView(this),
                new FrameLayout.LayoutParams(-1, -1));

        ScrollView scroll = new ScrollView(this);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        col.setPadding(pad, pad, pad, pad);
        scroll.addView(col, new ScrollView.LayoutParams(-1, -2));
        root.addView(scroll, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
        EdgeToEdge.applyWithSkyPages(this);

        TextView title = text(getString(R.string.status_saver_title), 22, 0xFFFFFFFF, true);
        col.addView(title);
        TextView sub = text(getString(R.string.status_saver_sub), 13, 0xFFC3CEDD, false);
        sub.setPadding(0, dp(4), 0, dp(12));
        col.addView(sub);

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundResource(R.drawable.rounded_card_glass);
        card.setPadding(dp(12), dp(12), dp(12), dp(12));
        TextView steps = text(getString(R.string.status_saver_steps), 13, 0xFFFFFFFF, false);
        card.addView(steps);
        TextView hint = text(getString(R.string.status_saver_folder_hint), 12, 0xFFFF5C6C, true);
        hint.setPadding(0, dp(10), 0, dp(10));
        card.addView(hint);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        grantBtn = new Button(this);
        grantBtn.setText(R.string.status_saver_grant);
        grantBtn.setTextColor(0xFFFFFFFF);
        grantBtn.setBackgroundResource(R.drawable.btn_primary);
        grantBtn.setOnClickListener(v -> pickFolder());
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(0, -2, 1f);
        glp.setMarginEnd(dp(8));
        btnRow.addView(grantBtn, glp);

        Button refreshBtn = new Button(this);
        refreshBtn.setText(R.string.status_saver_refresh);
        refreshBtn.setTextColor(0xFFFF2A3C);
        refreshBtn.setBackgroundResource(R.drawable.btn_dark);
        refreshBtn.setOnClickListener(v -> loadStatuses(true));
        btnRow.addView(refreshBtn, new LinearLayout.LayoutParams(0, -2, 1f));
        card.addView(btnRow);
        col.addView(card);

        statusText = text("", 13, 0xFFC3CEDD, false);
        statusText.setPadding(0, dp(14), 0, dp(8));
        col.addView(statusText);

        grid = new GridLayout(this);
        grid.setColumnCount(3);
        col.addView(grid, new LinearLayout.LayoutParams(-1, -2));
    }

    @Override
    protected void onResume() {
        super.onResume();
        loadStatuses(false);
    }

    @Override
    protected void onDestroy() {
        io.shutdownNow();
        super.onDestroy();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private TextView text(String s, int sp, int color, boolean bold) {
        TextView tv = new TextView(this);
        tv.setText(s);
        tv.setTextSize(sp);
        tv.setTextColor(color);
        if (bold) tv.setTypeface(tv.getTypeface(), android.graphics.Typeface.BOLD);
        return tv;
    }

    private SharedPreferences prefs() {
        return getSharedPreferences("jarvis", MODE_PRIVATE);
    }

    private Uri savedTree() {
        String s = prefs().getString(PREF_TREE, "");
        if (s == null || s.isEmpty()) return null;
        Uri uri = Uri.parse(s);
        for (UriPermission p : getContentResolver().getPersistedUriPermissions()) {
            if (p.getUri().equals(uri) && p.isReadPermission()) return uri;
        }
        return null;
    }

    private void pickFolder() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                    | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
            if (Build.VERSION.SDK_INT >= 26) {
                // Point the picker at WhatsApp's .Statuses cache so Arif
                // only has to confirm with "Use this folder" / Allow.
                String docId = "primary:Android/media/com.whatsapp/WhatsApp/Media/.Statuses";
                Uri tree = DocumentsContract.buildTreeDocumentUri(
                        "com.android.externalstorage.documents", docId);
                i.putExtra(DocumentsContract.EXTRA_INITIAL_URI,
                        DocumentsContract.buildDocumentUriUsingTree(tree, docId));
            }
            startActivityForResult(i, REQ_TREE);
        } catch (Exception e) {
            Toast.makeText(this, R.string.status_saver_save_fail, Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_TREE || resultCode != RESULT_OK || data == null) return;
        Uri uri = data.getData();
        if (uri == null) return;
        try {
            getContentResolver().takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Exception ignored) {}
        prefs().edit().putString(PREF_TREE, uri.toString()).commit();
        loadStatuses(true);
    }

    private void loadStatuses(boolean force) {
        Uri tree = savedTree();
        grantBtn.setText(tree == null
                ? R.string.status_saver_grant : R.string.status_saver_change);
        if (tree == null) {
            grid.removeAllViews();
            statusText.setText(R.string.status_saver_steps);
            return;
        }
        if (loading && !force) return;
        loading = true;
        statusText.setText(R.string.status_saver_loading);
        io.execute(() -> {
            List<Item> items = new ArrayList<>();
            boolean failed = false;
            try {
                items = queryStatuses(tree);
            } catch (Exception e) {
                failed = true;
            }
            final List<Item> result = items;
            final boolean error = failed;
            runOnUiThread(() -> {
                loading = false;
                if (isFinishing()) return;
                if (error) {
                    grid.removeAllViews();
                    statusText.setText(R.string.status_saver_steps);
                    grantBtn.setText(R.string.status_saver_grant);
                    return;
                }
                showItems(result);
            });
        });
    }

    private List<Item> queryStatuses(Uri tree) {
        List<Item> out = new ArrayList<>();
        ContentResolver cr = getContentResolver();
        String treeDocId = DocumentsContract.getTreeDocumentId(tree);
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, treeDocId);
        String[] projection = {
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED,
                DocumentsContract.Document.COLUMN_SIZE
        };
        Cursor c = cr.query(children, projection, null, null, null);
        if (c == null) return out;
        try {
            while (c.moveToNext()) {
                String docId = c.getString(0);
                String name = c.getString(1);
                String mime = c.getString(2);
                long modified = c.isNull(3) ? 0 : c.getLong(3);
                long size = c.isNull(4) ? -1 : c.getLong(4);
                if (name == null) continue;
                String lower = name.toLowerCase(Locale.ENGLISH);
                // Skip only truly incomplete downloads; a present .mp4
                // must always show (v4.9.62 video fix).
                if (lower.endsWith(".tmp") || lower.endsWith(".part")
                        || lower.endsWith(".crdownload")
                        || lower.endsWith(".download")) continue;
                if (size == 0) continue;
                // The .Statuses folder is hidden and not media-indexed,
                // so some providers report application/octet-stream (or
                // nothing) for status videos. The file extension is
                // authoritative whenever it names a known media type.
                String extMime = mimeFromName(name);
                boolean image;
                boolean video;
                if (extMime.startsWith("video/")) {
                    video = true;
                    image = false;
                    mime = extMime;
                } else if (extMime.startsWith("image/")) {
                    image = true;
                    video = false;
                    mime = extMime;
                } else {
                    if (mime == null) mime = "";
                    video = mime.startsWith("video/");
                    image = mime.startsWith("image/");
                }
                if (!image && !video) continue;
                Item it = new Item();
                it.uri = DocumentsContract.buildDocumentUriUsingTree(tree, docId);
                it.name = name;
                it.mime = mime;
                it.modified = modified;
                it.video = video;
                out.add(it);
            }
        } finally {
            c.close();
        }
        Collections.sort(out, (a, b) -> Long.compare(b.modified, a.modified));
        return out;
    }

    private String mimeFromName(String name) {
        String n = name.toLowerCase(Locale.ENGLISH);
        if (n.endsWith(".jpg") || n.endsWith(".jpeg")) return "image/jpeg";
        if (n.endsWith(".png")) return "image/png";
        if (n.endsWith(".webp")) return "image/webp";
        if (n.endsWith(".gif")) return "image/gif";
        if (n.endsWith(".mp4")) return "video/mp4";
        if (n.endsWith(".3gp") || n.endsWith(".3gpp")) return "video/3gpp";
        if (n.endsWith(".mkv")) return "video/x-matroska";
        if (n.endsWith(".mov")) return "video/quicktime";
        if (n.endsWith(".webm")) return "video/webm";
        return "";
    }

    private void showItems(List<Item> items) {
        grid.removeAllViews();
        if (items.isEmpty()) {
            statusText.setText(R.string.status_saver_empty);
            return;
        }
        int videos = 0;
        for (Item item : items) if (item.video) videos++;
        statusText.setText(getString(R.string.status_saver_count,
                items.size(), videos));
        int screenW = getResources().getDisplayMetrics().widthPixels;
        int cell = (screenW - dp(32) - dp(16)) / 3;
        for (Item item : items) {
            FrameLayout cellView = new FrameLayout(this);
            cellView.setBackgroundResource(R.drawable.rounded_card);
            if (item.video) {
                // Placeholder under the thumbnail: if frame extraction
                // fails the tile still shows as a playable video.
                TextView ph = text("▶", 34, 0xFFFF5C6C, true);
                ph.setGravity(Gravity.CENTER);
                cellView.addView(ph, new FrameLayout.LayoutParams(-1, -1));
            }
            ImageView img = new ImageView(this);
            img.setScaleType(ImageView.ScaleType.CENTER_CROP);
            img.setTag(item.uri.toString());
            cellView.addView(img, new FrameLayout.LayoutParams(-1, -1));
            if (item.video) {
                TextView badge = text("▶ VIDEO", 11, 0xFFFFFFFF, true);
                badge.setPadding(dp(6), dp(3), dp(6), dp(3));
                badge.setBackgroundColor(0xAA000000);
                FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(-2, -2);
                blp.gravity = Gravity.BOTTOM | Gravity.START;
                cellView.addView(badge, blp);
            }
            cellView.setOnClickListener(v -> showPreview(item));
            GridLayout.LayoutParams lp = new GridLayout.LayoutParams();
            lp.width = cell;
            lp.height = Math.round(cell * 1.25f);
            lp.setMargins(dp(3), dp(3), dp(3), dp(3));
            grid.addView(cellView, lp);
            loadThumb(item, img, 360);
        }
    }

    private void loadThumb(Item item, ImageView img, int maxSize) {
        String key = item.uri + "|" + item.modified + "|" + maxSize;
        Bitmap cached = thumbCache.get(key);
        if (cached != null) {
            img.setImageBitmap(cached);
            return;
        }
        io.execute(() -> {
            Bitmap bmp = item.video ? videoFrame(item.uri, maxSize)
                    : decodeSampled(item.uri, maxSize);
            if (bmp != null) thumbCache.put(key, bmp);
            runOnUiThread(() -> {
                if (!isFinishing() && item.uri.toString().equals(img.getTag())) {
                    if (bmp != null) img.setImageBitmap(bmp);
                }
            });
        });
    }

    private Bitmap decodeSampled(Uri uri, int maxSize) {
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            InputStream in = getContentResolver().openInputStream(uri);
            if (in == null) return null;
            BitmapFactory.decodeStream(in, null, bounds);
            in.close();
            int sample = 1;
            while (bounds.outWidth / (sample * 2) >= maxSize
                    || bounds.outHeight / (sample * 2) >= maxSize) {
                sample *= 2;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            in = getContentResolver().openInputStream(uri);
            if (in == null) return null;
            Bitmap bmp = BitmapFactory.decodeStream(in, null, opts);
            in.close();
            return bmp;
        } catch (Exception e) {
            return null;
        }
    }

    private Bitmap videoFrame(Uri uri, int maxSize) {
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(this, uri);
            Bitmap frame = r.getFrameAtTime(0);
            if (frame == null) return null;
            int w = frame.getWidth();
            int h = frame.getHeight();
            if (w > maxSize || h > maxSize) {
                float scale = Math.min((float) maxSize / w, (float) maxSize / h);
                Bitmap scaled = Bitmap.createScaledBitmap(frame,
                        Math.max(1, Math.round(w * scale)),
                        Math.max(1, Math.round(h * scale)), true);
                if (scaled != frame) frame.recycle();
                return scaled;
            }
            return frame;
        } catch (Exception e) {
            return null;
        } finally {
            try { r.release(); } catch (Exception ignored) {}
        }
    }

    private void showPreview(Item item) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(12), dp(12), dp(12), dp(12));
        ImageView img = new ImageView(this);
        img.setAdjustViewBounds(true);
        img.setScaleType(ImageView.ScaleType.FIT_CENTER);
        img.setTag(item.uri.toString());
        box.addView(img, new LinearLayout.LayoutParams(-1, dp(420)));
        loadThumb(item, img, 1024);

        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle(item.video ? "▶ " + item.name : item.name)
                .setView(box)
                .setPositiveButton(R.string.status_saver_save, (d, w) -> saveItem(item))
                .setNeutralButton(R.string.status_saver_share, (d, w) -> shareItem(item))
                .setNegativeButton(android.R.string.cancel, null);
        if (item.video) {
            // Play replaces Share position is confusing; keep all three by
            // using the title tap area instead: add a Play button in box.
            Button play = new Button(this);
            play.setText(R.string.status_saver_play);
            play.setTextColor(0xFFFFFFFF);
            play.setBackgroundResource(R.drawable.btn_primary);
            play.setOnClickListener(v -> playItem(item));
            box.addView(play);
        }
        b.show();
    }

    private void playItem(Item item) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(item.uri, item.mime);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(i);
        } catch (Exception e) {
            Toast.makeText(this, R.string.status_saver_share_fail, Toast.LENGTH_LONG).show();
        }
    }

    private void shareItem(Item item) {
        try {
            Intent i = new Intent(Intent.ACTION_SEND);
            i.setType(item.mime);
            i.putExtra(Intent.EXTRA_STREAM, item.uri);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(i, getString(R.string.status_saver_share)));
        } catch (Exception e) {
            Toast.makeText(this, R.string.status_saver_share_fail, Toast.LENGTH_LONG).show();
        }
    }

    private void saveItem(Item item) {
        io.execute(() -> {
            boolean ok = false;
            try {
                ok = copyToGallery(item);
            } catch (Exception ignored) {}
            final boolean done = ok;
            runOnUiThread(() -> Toast.makeText(this,
                    done ? R.string.status_saver_saved : R.string.status_saver_save_fail,
                    Toast.LENGTH_LONG).show());
        });
    }

    private boolean copyToGallery(Item item) throws Exception {
        String displayName = "BlackMask_" + System.currentTimeMillis() + "_" + item.name;
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, displayName);
            values.put(MediaStore.MediaColumns.MIME_TYPE, item.mime);
            values.put(MediaStore.MediaColumns.RELATIVE_PATH,
                    (item.video ? Environment.DIRECTORY_MOVIES
                            : Environment.DIRECTORY_PICTURES) + "/BlackMaskStatus");
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri collection = item.video
                    ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                    : MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
            Uri dest = getContentResolver().insert(collection, values);
            if (dest == null) return false;
            try {
                copyStream(item.uri, dest);
            } catch (Exception e) {
                getContentResolver().delete(dest, null, null);
                throw e;
            }
            values.clear();
            values.put(MediaStore.MediaColumns.IS_PENDING, 0);
            getContentResolver().update(dest, values, null, null);
            return true;
        }
        // Android 9 and older: app folder + media scan (no broad
        // storage permission is requested for this feature).
        File dir = new File(getExternalFilesDir(Environment.DIRECTORY_PICTURES),
                "BlackMaskStatus");
        if (!dir.exists() && !dir.mkdirs()) return false;
        File outFile = new File(dir, displayName);
        InputStream in = getContentResolver().openInputStream(item.uri);
        if (in == null) return false;
        OutputStream out = new FileOutputStream(outFile);
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        out.close();
        in.close();
        MediaScannerConnection.scanFile(this,
                new String[]{outFile.getAbsolutePath()},
                new String[]{item.mime}, null);
        return true;
    }

    private void copyStream(Uri src, Uri dest) throws Exception {
        InputStream in = getContentResolver().openInputStream(src);
        if (in == null) throw new Exception("no input");
        OutputStream out = getContentResolver().openOutputStream(dest);
        if (out == null) {
            in.close();
            throw new Exception("no output");
        }
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        out.close();
        in.close();
    }
}
