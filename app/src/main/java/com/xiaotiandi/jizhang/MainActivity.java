package com.xiaotiandi.jizhang;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URLEncoder;

/**
 * 主界面：顶部状态条 + 内嵌账本。
 * 定时把"已记录的账单"通过网址 hash 传给页面（页面里按行号去重）。
 *
 * 说明：本文件用系统自带的 android.app.Activity + 纯代码布局，
 * 不依赖 AppCompat，减少云端编译的失败点。
 */
public class MainActivity extends Activity {

    private static final String HOME = "https://rgd528.github.io/money/money.html";
    private static final long SYNC_GAP = 15000;

    private TextView status;
    private WebView web;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private String lastPayload = "";
    private long lastSyncAt = 0;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        // ---------- 界面 ----------
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#FAF8F4"));

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(8), dp(6), dp(8), dp(6));

        status = new TextView(this);
        status.setTextSize(11);
        status.setTextColor(Color.parseColor("#7A6A55"));
        status.setSingleLine(true);
        status.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        bar.addView(status, lp);

        Button perm = new Button(this);
        perm.setText("开通权限");
        perm.setTextSize(11);
        perm.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openListenerSettings();
            }
        });
        bar.addView(perm);

        root.addView(bar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        web.loadUrl(HOME);
        root.addView(web, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);

        refreshStatus();
        ui.postDelayed(syncTick, 4000);
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    // ---------- 定时同步 ----------
    private final Runnable syncTick = new Runnable() {
        @Override
        public void run() {
            try {
                sync();
            } catch (Throwable ignore) {
            }
            ui.postDelayed(this, SYNC_GAP);
        }
    };

    private void sync() {
        SharedPreferences sp = getSharedPreferences(NotifyService.PREFS, MODE_PRIVATE);
        String raw = sp.getString(NotifyService.KEY_ROWS, "[]");

        JSONArray arr;
        try {
            arr = new JSONArray(raw);
        } catch (Throwable e) {
            return;
        }
        int n = arr.length();
        if (n == 0) {
            refreshStatus();
            return;
        }

        // 只取最近 60 条，避免网址过长
        int from = Math.max(0, n - 60);
        JSONArray recent = new JSONArray();
        for (int i = from; i < n; i++) {
            try {
                JSONObject o = arr.getJSONObject(i);
                JSONObject r = new JSONObject();
                r.put("idx", i);                     // 行号：页面按它去重
                r.put("date", o.optString("date"));
                r.put("amount", o.optDouble("amount", 0));
                r.put("note", o.optString("peer", "支出"));
                recent.put(r);
            } catch (Throwable ignore) {
            }
        }

        String payload = recent.toString();
        if (payload.equals(lastPayload)) {
            refreshStatus();
            return;
        }

        long now = System.currentTimeMillis();
        if (now - lastSyncAt < SYNC_GAP - 1000) {
            return;
        }
        lastSyncAt = now;
        lastPayload = payload;

        String url;
        try {
            url = HOME + "#auto=" + URLEncoder.encode(payload, "UTF-8");
        } catch (Throwable e) {
            return;
        }
        final String u = url;
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                try {
                    web.loadUrl(u);
                } catch (Throwable ignore) {
                }
            }
        });
        refreshStatus();
    }

    private void refreshStatus() {
        SharedPreferences sp = getSharedPreferences(NotifyService.PREFS, MODE_PRIVATE);
        int n = 0;
        try {
            n = new JSONArray(sp.getString(NotifyService.KEY_ROWS, "[]")).length();
        } catch (Throwable ignore) {
        }
        final String txt = "已记 " + n + " 笔 · " + (listenerOn() ? "同步中" : "待授权");
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                status.setText(txt);
            }
        });
    }

    private boolean listenerOn() {
        try {
            String flat = Settings.Secure.getString(getContentResolver(),
                    "enabled_notification_listeners");
            return flat != null && flat.contains(getPackageName());
        } catch (Throwable e) {
            return false;
        }
    }

    private void openListenerSettings() {
        try {
            startActivity(new Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"));
        } catch (Throwable e) {
            try {
                startActivity(new Intent(Settings.ACTION_SETTINGS));
            } catch (Throwable ignore) {
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshStatus();
        ui.postDelayed(new Runnable() {
            @Override
            public void run() {
                sync();
            }
        }, 800);
    }

    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) {
            web.goBack();
        } else {
            super.onBackPressed();
        }
    }
}
