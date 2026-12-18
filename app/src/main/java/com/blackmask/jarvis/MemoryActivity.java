package com.blackmask.jarvis;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Memory page (v4.9.43, advanced v4.9.84): everything the app
 * remembers, grouped - permanent facts (নাম/ফোন/নম্বর, never
 * auto-deleted), dated things (আজ/কাল, auto-delete after their
 * time passes), and notes. All text follows the selected app
 * language (attachBaseContext LocaleHelper - missing before, so
 * the page showed English). Search, per-entry edit/delete with
 * confirm, sensitive entries masked tap-to-reveal.
 */
public class MemoryActivity extends Activity {

    private LinearLayout rows;
    private TextView countLine;
    private String filter = "";

    @Override
    protected void attachBaseContext(Context newBase) {
        super.attachBaseContext(LocaleHelper.wrap(newBase));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_memory);
        EdgeToEdge.applyWithSkyPages(this);
        rows = findViewById(R.id.memoryRows);
        countLine = findViewById(R.id.memoryCount);
        EditText search = findViewById(R.id.memorySearch);
        if (search != null) {
            search.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s,
                        int a, int b, int c) {}
                @Override public void onTextChanged(CharSequence s,
                        int a, int b, int c) {
                    filter = s.toString().trim()
                            .toLowerCase(Locale.ENGLISH);
                    refresh();
                }
                @Override public void afterTextChanged(Editable s) {}
            });
        }
        Button addBtn = findViewById(R.id.memoryAddBtn);
        addBtn.setOnClickListener(v -> showAddDialog());
        Button clearBtn = findViewById(R.id.memoryClearBtn);
        clearBtn.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setTitle(R.string.memory_confirm_title)
                .setMessage(R.string.memory_confirm_msg)
                .setPositiveButton(R.string.memory_delete_all, (d, w) -> {
                    CommandEngine.clearMemories(this);
                    refresh();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show());
        refresh();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // Notes saved by voice/chat while this page was away show up;
        // expired dated entries are pruned inside listMemories.
        refresh();
    }

    private int appStyle() {
        String l = getSharedPreferences("jarvis", MODE_PRIVATE)
                .getString("app_lang", "en");
        return "bn".equals(l) ? 1 : "hi".equals(l) ? 2 : 0;
    }

    /** Dated memory key "yyyy-MM-dd h:mm a" shown clear (v4.9.85):
     *  "কাল সকাল ১০টা", never AM/PM. Key itself unchanged. */
    private String clearDatedKey(String key) {
        try {
            java.util.Date d = new SimpleDateFormat("yyyy-MM-dd h:mm a",
                    Locale.ENGLISH).parse(key);
            if (d != null) {
                return CommandEngine.fmtWhenClear(appStyle(),
                        d.getTime());
            }
        } catch (Exception ignored) {}
        return key;
    }

    private static boolean isDated(String key) {
        return key.trim().matches("\\d{4}-\\d{2}-\\d{2}.*");
    }

    private static boolean isNote(String key) {
        String k = key.trim().toLowerCase(Locale.ENGLISH);
        return k.matches("(নোট|नोट|note) \\d+");
    }

    private void refresh() {
        if (rows == null) return;
        rows.removeAllViews();
        List<String[]> all = CommandEngine.listMemories(this);
        if (countLine != null) {
            countLine.setText(all.size() + " "
                    + getString(R.string.memory_count));
        }
        List<String[]> facts = new ArrayList<>();
        List<String[]> dated = new ArrayList<>();
        List<String[]> notes = new ArrayList<>();
        for (String[] kv : all) {
            if (!filter.isEmpty()
                    && !(kv[0] + " " + kv[1])
                            .toLowerCase(Locale.ENGLISH).contains(filter)) {
                continue;
            }
            if (isDated(kv[0])) dated.add(kv);
            else if (isNote(kv[0])) notes.add(kv);
            else facts.add(kv);
        }
        if (facts.isEmpty() && dated.isEmpty() && notes.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText(R.string.memory_empty);
            empty.setTextColor(0xffc3cedd);
            empty.setTextSize(14);
            empty.setPadding(4, 8, 4, 8);
            rows.addView(empty);
            return;
        }
        addSection(R.string.memory_sec_facts, facts);
        addSection(R.string.memory_sec_dated, dated);
        addSection(R.string.memory_sec_notes, notes);
    }

    private void addSection(int titleRes, List<String[]> entries) {
        if (entries.isEmpty()) return;
        TextView header = new TextView(this);
        header.setText(titleRes);
        header.setTextColor(0xffff2a3c);
        header.setTextSize(15);
        header.setTypeface(null, android.graphics.Typeface.BOLD);
        header.setPadding(4, 14, 4, 6);
        rows.addView(header);
        for (String[] kv : entries) rows.addView(card(kv));
    }

    private LinearLayout card(final String[] kv) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setBackgroundResource(R.drawable.rounded_card_glass);
        card.setPadding(16, 12, 12, 12);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        clp.setMargins(0, 0, 0, 10);
        card.setLayoutParams(clp);

        final boolean sensitive =
                CommandEngine.isSensitiveMemory(kv[0], kv[1]);
        final boolean dated = isDated(kv[0]);
        StringBuilder sub = new StringBuilder();
        if (dated) {
            sub.append(getString(R.string.memory_auto_delete));
        }
        long added = CommandEngine.memoryAddedAt(this, kv[0]);
        if (added > 0) {
            if (sub.length() > 0) sub.append("  •  ");
            sub.append(getString(R.string.memory_added_on)).append(": ")
                    .append(CommandEngine.fmtWhenClear(appStyle(), added));
        }
        final String label = dated ? kv[1] : kv[0];
        final String value = dated ? clearDatedKey(kv[0])
                : (sensitive ? "•••  (" + getString(R.string.memory_tap_see)
                        + ")" : kv[1]);
        final String shownValue = dated ? clearDatedKey(kv[0]) : kv[1];

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView title = new TextView(this);
        title.setText(label);
        title.setTextColor(0xffffffff);
        title.setTextSize(15);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        final TextView val = new TextView(this);
        val.setText(value);
        val.setTextColor(0xffe8ecf1);
        val.setTextSize(14);
        texts.addView(title);
        texts.addView(val);
        if (sub.length() > 0) {
            TextView s = new TextView(this);
            s.setText(sub.toString());
            s.setTextColor(0xff9aa5b1);
            s.setTextSize(11);
            texts.addView(s);
        }
        card.addView(texts);

        Button del = new Button(this);
        del.setText("✕");
        del.setTextColor(0xffff2a3c);
        del.setBackgroundResource(R.drawable.btn_dark);
        del.setOnClickListener(v -> confirmDelete(kv[0]));
        card.addView(del);

        final boolean[] revealed = {false};
        card.setOnClickListener(v -> {
            if (sensitive && !revealed[0]) {
                revealed[0] = true;
                val.setText(shownValue);
            } else {
                showEditDialog(kv[0], kv[1]);
            }
        });
        card.setOnLongClickListener(v -> {
            confirmDelete(kv[0]);
            return true;
        });
        return card;
    }

    private void confirmDelete(final String key) {
        new AlertDialog.Builder(this)
                .setTitle(R.string.memory_delete_one)
                .setMessage(key)
                .setPositiveButton(R.string.memory_delete, (d, w) -> {
                    CommandEngine.deleteMemory(this, key);
                    refresh();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void showEditDialog(final String key, String value) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(32, 16, 32, 16);
        TextView keyTv = new TextView(this);
        keyTv.setText(key);
        keyTv.setTextSize(15);
        final EditText valEt = new EditText(this);
        valEt.setText(value);
        valEt.setHint(R.string.memory_value);
        box.addView(keyTv);
        box.addView(valEt);
        new AlertDialog.Builder(this)
                .setTitle(R.string.memory_edit)
                .setView(box)
                .setPositiveButton(R.string.memory_save, (d, w) -> {
                    String v = valEt.getText().toString().trim();
                    if (!v.isEmpty()) {
                        CommandEngine.addMemory(this, key, v);
                        refresh();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void showAddDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(32, 16, 32, 16);
        final EditText keyEt = new EditText(this);
        keyEt.setHint(R.string.memory_key);
        final EditText valEt = new EditText(this);
        valEt.setHint(R.string.memory_value);
        box.addView(keyEt);
        box.addView(valEt);
        new AlertDialog.Builder(this)
                .setTitle(R.string.memory_add)
                .setView(box)
                .setPositiveButton(R.string.memory_add, (d, w) -> {
                    String k = keyEt.getText().toString().trim();
                    String v = valEt.getText().toString().trim();
                    if (!k.isEmpty() && !v.isEmpty()) {
                        CommandEngine.addMemory(this, k, v);
                        refresh();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }
}
