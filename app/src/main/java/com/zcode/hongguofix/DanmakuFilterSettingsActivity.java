package com.zcode.hongguofix;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Settings screen for the danmaku filter. Built from framework widgets in code so the module
 * stays free of UI library dependencies.
 */
public final class DanmakuFilterSettingsActivity extends Activity {

    private static final int PAD = 24;
    private static final int GAP = 12;

    private CheckBox cbEnabled;
    private CheckBox cbKeyword;
    private EditText etKeywords;
    private CheckBox cbFlood;
    private EditText etWindow;
    private EditText etCount;
    private EditText etKeep;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = column(true);
        root.setPadding(PAD, PAD, PAD, PAD);
        scroll.addView(root);

        TextView title = text("弹幕过滤", 22);
        title.setTextColor(Color.BLACK);
        root.addView(title);

        cbEnabled = check("启用弹幕过滤");
        root.addView(cbEnabled);

        // ---- keyword rule ----
        root.addView(section("关键词过滤"));
        cbKeyword = check("过滤包含关键词的弹幕");
        root.addView(cbKeyword);
        TextView hint = text("每行一个关键词，匹配时忽略大小写、空格和全角/半角差异", 13);
        root.addView(hint);
        etKeywords = new EditText(this);
        etKeywords.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        etKeywords.setMinLines(4);
        etKeywords.setGravity(Gravity.TOP | Gravity.START);
        etKeywords.setHint("例如：\n广告\n加微信\nxxxx");
        etKeywords.setHintTextColor(Color.GRAY);
        root.addView(etKeywords);

        // ---- flood rule ----
        root.addView(section("重复刷屏过滤"));
        cbFlood = check("折叠时间窗内重复的弹幕");
        root.addView(cbFlood);
        TextView floodHint = text("同一条内容在时间窗内出现次数达到阈值时，只保留前几条，其余不再显示。", 13);
        root.addView(floodHint);

        LinearLayout row1 = row("时间窗（秒）", etWindow = number("10"));
        root.addView(row1);
        LinearLayout row2 = row("重复次数阈值", etCount = number("4"));
        root.addView(row2);
        LinearLayout row3 = row("保留条数", etKeep = number("1"));
        root.addView(row3);

        // ---- actions ----
        Button save = new Button(this);
        save.setText("保存");
        save.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onSave();
            }
        });
        LinearLayout.LayoutParams saveLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        saveLp.topMargin = PAD;
        root.addView(save, saveLp);

        Button reset = new Button(this);
        reset.setText("恢复默认");
        reset.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onReset();
            }
        });
        root.addView(reset);

        load();
        setContentView(scroll);
    }

    private void load() {
        SharedPreferences p = DanmakuFilterSettings.prefs(this);
        cbEnabled.setChecked(p.getInt(DanmakuFilterConfig.KEY_ENABLED, 1) != 0);
        cbKeyword.setChecked(p.getInt(DanmakuFilterConfig.KEY_KEYWORD_ENABLED, 1) != 0);
        etKeywords.setText(p.getString(DanmakuFilterConfig.KEY_KEYWORDS, ""));
        cbFlood.setChecked(p.getInt(DanmakuFilterConfig.KEY_FLOOD_ENABLED, 1) != 0);
        etWindow.setText(String.valueOf(p.getInt(DanmakuFilterConfig.KEY_FLOOD_WINDOW_MS,
                DanmakuFilterConfig.DEFAULT_FLOOD_WINDOW_MS) / 1000));
        etCount.setText(String.valueOf(p.getInt(DanmakuFilterConfig.KEY_FLOOD_COUNT,
                DanmakuFilterConfig.DEFAULT_FLOOD_COUNT)));
        etKeep.setText(String.valueOf(p.getInt(DanmakuFilterConfig.KEY_FLOOD_KEEP,
                DanmakuFilterConfig.DEFAULT_FLOOD_KEEP)));
    }

    private void onSave() {
        int windowSec = parseInt(etWindow, 10);
        int count = Math.max(2, parseInt(etCount, DanmakuFilterConfig.DEFAULT_FLOOD_COUNT));
        int keep = Math.max(1, parseInt(etKeep, DanmakuFilterConfig.DEFAULT_FLOOD_KEEP));
        if (keep >= count) {
            keep = count - 1;
        }
        if (windowSec < 1) {
            windowSec = 1;
        }
        DanmakuFilterSettings.save(this, cbEnabled.isChecked(), cbKeyword.isChecked(),
                etKeywords.getText().toString(), cbFlood.isChecked(), windowSec * 1000, count, keep);
        Toast.makeText(this, "已保存，无需重启红果", Toast.LENGTH_SHORT).show();
        finish();
    }

    private void onReset() {
        etKeywords.setText("");
        etWindow.setText(String.valueOf(DanmakuFilterConfig.DEFAULT_FLOOD_WINDOW_MS / 1000));
        etCount.setText(String.valueOf(DanmakuFilterConfig.DEFAULT_FLOOD_COUNT));
        etKeep.setText(String.valueOf(DanmakuFilterConfig.DEFAULT_FLOOD_KEEP));
        cbEnabled.setChecked(true);
        cbKeyword.setChecked(true);
        cbFlood.setChecked(true);
        Toast.makeText(this, "已恢复默认值，点保存生效", Toast.LENGTH_SHORT).show();
    }

    private static int parseInt(EditText et, int def) {
        try {
            return Integer.parseInt(et.getText().toString().trim());
        } catch (Throwable tr) {
            return def;
        }
    }

    // ------------------------------------------------------------------ widget helpers

    private LinearLayout column(boolean vertical) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(vertical ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        return l;
    }

    private TextView text(String s, float sp) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setPadding(0, GAP, 0, GAP);
        return t;
    }

    private TextView section(String s) {
        TextView t = text(s, 17);
        t.setTextColor(Color.BLACK);
        t.setPadding(0, PAD, 0, GAP);
        return t;
    }

    private CheckBox check(String s) {
        CheckBox c = new CheckBox(this);
        c.setText(s);
        c.setTextSize(15);
        return c;
    }

    private EditText number(String def) {
        EditText e = new EditText(this);
        e.setInputType(InputType.TYPE_CLASS_NUMBER);
        e.setText(def);
        e.setGravity(Gravity.CENTER);
        return e;
    }

    private LinearLayout row(String label, EditText value) {
        LinearLayout l = column(false);
        l.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextSize(15);
        l.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams etLp = new LinearLayout.LayoutParams(180, ViewGroup.LayoutParams.WRAP_CONTENT);
        l.addView(value, etLp);
        return l;
    }
}
