package dev.outliner.rust;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Android widgets only. The Rust engine owns the tree, changes, and file format. */
public final class MainActivity extends Activity {
    private static final int PAPER = 0xfff5f1e7;
    private static final int INK = 0xff242820;
    private static final int QUIET = 0xff515f51;
    private static final int MOSS = 0xff244e3e;
    private static final int HAIRLINE = 0xffdcdcd0;
    private static final int SELECTED = 0xffdfe9db;
    private static final int EXPORT_OUTLINE = 100;
    private static final ExecutorService ENGINE = Executors.newSingleThreadExecutor();
    static { System.loadLibrary("outliner"); }
    private static native byte[] outline(String absolutePath, byte[] command);

    private final List<Row> rows = new ArrayList<>();
    private String path;
    private long selection;
    private int count;
    private boolean ready;
    private boolean busy;
    private ListView list;
    private RowsAdapter adapter;
    private TextView summary;
    private TextView empty;
    private Button add;
    private Button child;
    private Button actions;
    private Button export;

    private static final class Row {
        final long id;
        final int depth;
        final String text;
        final boolean folded;
        final boolean children;
        final boolean canIndent;
        Row(JSONObject row) throws JSONException {
            id = row.getLong("id");
            depth = row.getInt("depth");
            text = row.getString("text");
            folded = row.getBoolean("folded");
            children = row.getBoolean("children");
            canIndent = row.getBoolean("can_indent");
        }
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        path = new File(getFilesDir(), "outline.json").getAbsolutePath();
        if (state != null) selection = state.getLong("selection", 0);
        getWindow().setStatusBarColor(PAPER);
        getWindow().setNavigationBarColor(PAPER);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                | (Build.VERSION.SDK_INT >= 26 ? View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR : 0));
        LinearLayout screen = new LinearLayout(this);
        screen.setOrientation(LinearLayout.VERTICAL);
        screen.setBackgroundColor(PAPER);
        if (Build.VERSION.SDK_INT >= 35) {
            screen.setOnApplyWindowInsetsListener((view, insets) -> {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
                return insets;
            });
        }

        LinearLayout banner = new LinearLayout(this);
        banner.setOrientation(LinearLayout.VERTICAL);
        banner.setPadding(dp(22), dp(14), dp(22), dp(18));
        TextView brand = text("FIELD NOTES   /   01", 11, MOSS);
        brand.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        brand.setLetterSpacing(0.10f);
        banner.addView(brand);
        TextView title = text("Outliner", 37, INK);
        title.setTypeface(Typeface.create("serif", Typeface.BOLD));
        if (Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true);
        LinearLayout.LayoutParams titleSpace = new LinearLayout.LayoutParams(-1, -2);
        titleSpace.setMargins(0, dp(4), 0, dp(3));
        banner.addView(title, titleSpace);
        summary = text("Opening your outline…", 14, QUIET);
        banner.addView(summary);
        export = button("Export outline", false);
        LinearLayout.LayoutParams exportSpace = new LinearLayout.LayoutParams(-2, -2);
        exportSpace.setMargins(0, dp(8), 0, 0);
        export.setPadding(dp(12), dp(6), dp(12), dp(6));
        export.setOnClickListener(v -> {
            Intent picker = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("text/plain").putExtra(Intent.EXTRA_TITLE, "outline.txt");
            try { startActivityForResult(picker, EXPORT_OUTLINE); }
            catch (android.content.ActivityNotFoundException e) {
                Toast.makeText(this, "No file picker is available on this device.", Toast.LENGTH_LONG).show();
            }
        });
        banner.addView(export, exportSpace);
        screen.addView(banner);
        line(screen);

        android.widget.FrameLayout body = new android.widget.FrameLayout(this);
        list = new ListView(this);
        list.setDivider(null);
        list.setPadding(dp(10), dp(10), dp(10), dp(10));
        list.setClipToPadding(false);
        adapter = new RowsAdapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, v, pos, id) -> select(rows.get(pos)));
        list.setOnItemLongClickListener((p, v, pos, id) -> {
            if (!busy && ready) { selection = rows.get(pos).id; refresh(); showActions(); }
            return true;
        });
        body.addView(list, new ViewGroup.LayoutParams(-1, -1));
        empty = text("", 16, QUIET);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(dp(28), dp(18), dp(28), dp(18));
        body.addView(empty, new ViewGroup.LayoutParams(-1, -1));
        list.setEmptyView(empty);
        screen.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));
        line(screen);

        LinearLayout controls = new LinearLayout(this);
        controls.setOrientation(LinearLayout.HORIZONTAL);
        controls.setPadding(dp(12), dp(10), dp(12), dp(10));
        add = button("+ Item", true);
        add.setContentDescription("Add top-level item");
        add.setOnClickListener(v -> editor(null, null));
        child = button("+ Child", false);
        child.setContentDescription("Add child to selected item");
        child.setOnClickListener(v -> { Row row = selected(); if (row != null) editor(row, null); });
        actions = button("Actions", false);
        actions.setContentDescription("Actions for selected item");
        actions.setOnClickListener(v -> showActions());
        addControl(controls, add); addControl(controls, child); addControl(controls, actions);
        screen.addView(controls);
        setContentView(screen);
        refresh();
        submit(command("show"), null, false);
    }

    @Override public void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putLong("selection", selection);
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != EXPORT_OUTLINE || resultCode != RESULT_OK || data == null || data.getData() == null) return;
        final Uri destination = data.getData();
        busy = true;
        refresh();
        ENGINE.execute(() -> {
            String status;
            try {
                byte[] bytes = outline(path, command("export_text").toString().getBytes(StandardCharsets.UTF_8));
                if (bytes == null) throw new IOException("The outline could not be read.");
                JSONObject result = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
                if (result.has("error")) throw new IOException(result.getString("error"));
                String text = result.getString("text");
                try (OutputStream stream = getContentResolver().openOutputStream(destination, "wt")) {
                    if (stream == null) throw new IOException("File is unavailable.");
                    stream.write(text.getBytes(StandardCharsets.UTF_8));
                }
                status = "Outline exported as text.";
            } catch (IOException | JSONException | SecurityException e) {
                status = "Couldn't export the outline. Your saved outline was not changed.";
            }
            final String message = status;
            runOnUiThread(() -> {
                if (isDestroyed() || isFinishing()) return;
                busy = false;
                refresh();
                Toast.makeText(this, message, Toast.LENGTH_LONG).show();
            });
        });
    }

    private void select(Row row) {
        if (busy || !ready) return;
        if (selection == row.id && row.children) submit(forRow("toggle", row), null, false);
        else { selection = row.id; refresh(); }
    }

    private Row selected() {
        for (Row row : rows) if (row.id == selection) return row;
        return null;
    }

    private void refresh() {
        adapter.notifyDataSetChanged();
        if (ready) {
            summary.setText(count + (count == 1 ? " item" : " items") + "  ·  On this device");
            empty.setText("A little room to think.\nTap + Item to start your outline.");
        }
        Row row = selected();
        state(add, ready && !busy);
        state(child, ready && !busy && row != null && row.depth < 24);
        state(actions, ready && !busy && row != null);
        state(export, ready && !busy && count > 0);
    }

    private void submit(JSONObject change, AlertDialog editor, boolean reveal) {
        if (busy) return;
        busy = true;
        refresh();
        if (editor != null) editor.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
        final int position = list.getFirstVisiblePosition();
        final View first = list.getChildAt(0);
        final int offset = first == null ? 0 : first.getTop() - list.getPaddingTop();
        final boolean initial = "show".equals(change.optString("action"));
        final byte[] encoded = change.toString().getBytes(StandardCharsets.UTF_8);
        ENGINE.execute(() -> {
            JSONObject reply;
            try {
                byte[] bytes = outline(path, encoded);
                if (bytes == null) throw new JSONException("No result");
                reply = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
            } catch (JSONException e) {
                reply = command("error"); put(reply, "error", "Couldn't read the outline engine's response.");
            }
            final JSONObject result = reply;
            runOnUiThread(() -> {
                if (isDestroyed() || isFinishing()) return;
                busy = false;
                if (editor != null && editor.isShowing()) editor.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
                try {
                    if (result.has("error")) throw new JSONException(result.getString("error"));
                    JSONArray data = result.getJSONArray("rows");
                    List<Row> next = new ArrayList<>(data.length());
                    for (int i = 0; i < data.length(); i++) next.add(new Row(data.getJSONObject(i)));
                    count = result.getInt("count");
                    if (!initial) selection = result.optLong("selected", 0);
                    rows.clear(); rows.addAll(next);
                    ready = true;
                    if (selected() == null) selection = 0;
                    refresh();
                    int revealAt = -1;
                    if (reveal) for (int i = 0; i < rows.size(); i++) if (rows.get(i).id == selection) revealAt = i;
                    if (revealAt >= 0) list.setSelection(revealAt);
                    else if (!rows.isEmpty()) list.setSelectionFromTop(Math.min(position, rows.size() - 1), offset);
                    if (editor != null && editor.isShowing()) editor.dismiss();
                } catch (JSONException e) {
                    refresh();
                    if (!ready) { summary.setText("Couldn't open your outline"); empty.setText(e.getMessage()); }
                    else Toast.makeText(this, e.getMessage(), Toast.LENGTH_LONG).show();
                }
            });
        });
    }

    private void editor(Row parent, Row existing) {
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setMinLines(2);
        input.setMaxLines(6);
        input.setHint("Write an item");
        if (existing != null) { input.setText(existing.text); input.setSelection(input.length()); }
        LinearLayout frame = new LinearLayout(this);
        frame.setPadding(dp(22), dp(4), dp(22), 0);
        frame.addView(input, new LinearLayout.LayoutParams(-1, -2));
        String caption = existing != null ? "Edit item" : parent != null ? "Add child" : "Add item";
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(caption).setView(frame)
            .setNegativeButton("Cancel", null).setPositiveButton("Save", null).create();
        dialog.setOnShowListener(v -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(b -> {
            String value = input.getText().toString();
            if (value.trim().isEmpty()) { input.setError("Write something first"); return; }
            if (value.codePointCount(0, value.length()) > 1000) { input.setError("Use 1,000 characters or fewer"); return; }
            JSONObject change = existing == null ? command("add") : forRow("edit", existing);
            if (parent != null) put(change, "parent", parent.id);
            put(change, "text", value);
            submit(change, dialog, existing == null);
        }));
        input.requestFocus();
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        dialog.show();
    }

    private void showActions() {
        Row row = selected();
        if (row == null || busy || !ready) return;
        List<String> labels = new ArrayList<>();
        List<Runnable> run = new ArrayList<>();
        labels.add("Edit item"); run.add(() -> editor(null, row));
        if (row.children) { labels.add(row.folded ? "Expand children" : "Collapse children"); run.add(() -> submit(forRow("toggle", row), null, false)); }
        if (row.canIndent) { labels.add("Indent"); run.add(() -> submit(forRow("indent", row), null, false)); }
        if (row.depth > 0) { labels.add("Outdent"); run.add(() -> submit(forRow("outdent", row), null, false)); }
        labels.add("Delete item"); run.add(() -> new AlertDialog.Builder(this)
            .setTitle("Delete item?")
            .setMessage(row.children ? "This also deletes all of its nested items." : "This removes the selected item.")
            .setNegativeButton("Cancel", null).setPositiveButton("Delete", (d, i) -> submit(forRow("delete", row), null, false)).show());
        new AlertDialog.Builder(this).setTitle("Item actions")
            .setItems(labels.toArray(new String[0]), (d, i) -> run.get(i).run()).show();
    }

    private final class RowsAdapter extends BaseAdapter {
        @Override public int getCount() { return rows.size(); }
        @Override public Row getItem(int i) { return rows.get(i); }
        @Override public long getItemId(int i) { return getItem(i).id; }
        @Override public boolean hasStableIds() { return true; }
        @Override public View getView(int i, View convert, ViewGroup parent) {
            Row row = getItem(i);
            LinearLayout shell;
            if (convert == null) {
                shell = new LinearLayout(MainActivity.this);
                shell.setGravity(Gravity.CENTER_VERTICAL);
                shell.setMinimumHeight(dp(53));
                TextView mark = text("", 17, MOSS);
                mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                shell.addView(mark, new LinearLayout.LayoutParams(dp(30), -2));
                TextView label = text("", 17, INK);
                shell.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
            } else shell = (LinearLayout) convert;
            // Cap visual nesting so a deep tree is still legible on a narrow phone.
            shell.setPaddingRelative(dp(12 + 13 * Math.min(row.depth, 8)), dp(11), dp(12), dp(11));
            ((TextView) shell.getChildAt(0)).setText(row.children ? row.folded ? "▸" : "▾" : "•");
            ((TextView) shell.getChildAt(1)).setText(row.text);
            shell.setBackground(shape(row.id == selection ? SELECTED : PAPER, 10, 0));
            shell.setContentDescription(row.text + ", level " + (row.depth + 1) +
                (row.children ? row.folded ? ", collapsed" : ", expanded" : "") +
                (row.id == selection ? ", selected" : ""));
            return shell;
        }
    }

    private static JSONObject forRow(String action, Row row) { JSONObject o = command(action); put(o, "id", row.id); return o; }
    private static JSONObject command(String action) { JSONObject o = new JSONObject(); put(o, "action", action); return o; }
    private static void put(JSONObject o, String key, Object value) {
        try { o.put(key, value); } catch (JSONException e) { throw new IllegalArgumentException(e); }
    }
    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private void line(LinearLayout host) {
        View divider = new View(this); divider.setBackgroundColor(HAIRLINE); host.addView(divider, new LinearLayout.LayoutParams(-1, dp(1)));
    }
    private TextView text(String value, int size, int color) {
        TextView v = new TextView(this); v.setText(value); v.setTextSize(size); v.setTextColor(color); return v;
    }
    private GradientDrawable shape(int color, int radius, int stroke) {
        GradientDrawable g = new GradientDrawable(); g.setColor(color); g.setCornerRadius(dp(radius));
        if (stroke != 0) g.setStroke(dp(1), stroke);
        return g;
    }
    private Button button(String label, boolean primary) {
        Button b = new Button(this); b.setText(label); b.setAllCaps(false); b.setTextSize(15);
        b.setTextColor(primary ? Color.WHITE : MOSS);
        b.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        b.setBackground(shape(primary ? MOSS : PAPER, 13, primary ? 0 : 0xffaab7a7));
        b.setPadding(dp(3), dp(6), dp(3), dp(6)); return b;
    }
    private void addControl(LinearLayout host, Button b) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -2, 1);
        p.setMargins(dp(3), 0, dp(3), 0);
        b.setMinHeight(dp(49)); host.addView(b, p);
    }
    private void state(Button b, boolean enabled) { b.setEnabled(enabled); b.setAlpha(enabled ? 1f : 0.55f); }
}
