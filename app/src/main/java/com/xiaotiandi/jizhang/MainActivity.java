package com.xiaotiandi.jizhang;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;
import java.net.URLEncoder;
/**
 * 主界面：顶部状态条 + 内嵌账本。
 * 定时把"已记录的账单"通过网址 hash 传给页面（页面里按行号去重）。
 *
 * v2 新增：
 *   1. WebChromeClient + onShowFileChooser —— 让「导入账单」能弹出选文件
 *   2. 「诊断」按钮 —— 看最近收到的通知原文，排查"为什么没记上"
 *   3. 首次启动引导 —— 解释为什么需要通知使用权
 */
public class MainActivity extends Activity {
    private static final String HOME = "https://rgd528.github.io/money/money.html";
    private static final long SYNC_GAP = 15000;
    private static final int REQ_FILE = 1001;
    private static final String PREFS_UI = "ui";
    private static final String KEY_GUIDED = "guided";
    private TextView status;
    private WebView web;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private String lastPayload = "";
    private long lastSyncAt = 0;
    private ValueCallback<Uri[]> filePathCallback;
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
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
        Button diag = new Button(this);
        diag.setText("诊断");
        diag.setTextSize(11);
        diag.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showDiagnostics();
            }
        });
        bar.addView(diag);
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
        s.setAllowFileAccess(true);
        s.setAllowContentAccess(true);
        // 关键：让网页里的 <input type="file"> 能弹出选择器（导入账单要用）
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                                             FileChooserParams params) {
                filePathCallback = callback;
                try {
                    Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                    i.addCategory(Intent.CATEGORY_OPENABLE);
                    i.setType("*/*");
                    startActivityForResult(Intent.createChooser(i, "选择账单文件"), REQ_FILE);
                    return true;
                } catch (Throwable e) {
                    filePathCallback = null;
                    return false;
                }
            }
        });
        web.loadUrl(HOME);
        root.addView(web, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
        refreshStatus();
        ui.postDelayed(syncTick, 4000);
        maybeShowGuide();
    }
    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
    // ---------- 文件选择回调 ----------
    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == REQ_FILE) {
            Uri[] results = null;
            try {
                if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                    results = new Uri[]{data.getData()};
                }
            } catch (Throwable ignore) {
            }
            if (filePathCallback != null) {
                filePathCallback.onReceiveValue(results);
                filePathCallback = null;
            }
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }
    // ---------- 首次引导 ----------
    private void maybeShowGuide() {
        try {
            SharedPreferences sp = getSharedPreferences(PREFS_UI, MODE_PRIVATE);
            if (sp.getBoolean(KEY_GUIDED, false)) return;
            sp.edit().putBoolean(KEY_GUIDED, true).apply();
            new AlertDialog.Builder(this)
                    .setTitle("欢迎使用 rgd记账")
                    .setMessage("要自动记账，需要允许「通知使用权」。\n\n"
                            + "· 只读取支付宝 / 微信等支付类通知\n"
                            + "· 只取金额、商户、时间\n"
                            + "· 不读聊天内容，不上传任何数据\n"
                            + "· 随时可以在系统设置里关掉\n\n"
                            + "现在去开启吗？")
                    .setPositiveButton("去开启", (d, w) -> openListenerSettings())
                    .setNegativeButton("先不用", null)
                    .show();
        } catch (Throwable ignore) {
        }
    }
    // ---------- 诊断：最近收到的通知 ----------
    private void showDiagnostics() {
        String msg;
        try {
            SharedPreferences sp = getSharedPreferences(NotifyService.PREFS, MODE_PRIVATE);
            JSONArray arr = new JSONArray(sp.getString(NotifyService.KEY_RECENT, "[]"));
            if (arr.length() == 0) {
                msg = "还没有收到任何支付类通知。\n\n"
                        + "可能原因：\n"
                        + "1. 还没开启「通知使用权」\n"
                        + "2. 付款时手机没有弹通知\n"
                        + "3. 通知被系统静音/折叠了";
            } else {
                StringBuilder sb = new StringBuilder();
                sb.append("权限：").append(listenerOn() ? "已开启" : "未开启").append("\n\n");
                int show = Math.min(arr.length(), 12);
                for (int i = 0; i < show; i++) {
                    JSONObject o = arr.getJSONObject(i);
                    sb.append(o.optString("t")).append("  ").append(o.optString("pkg"));
                    if (o.optBoolean("ok")) {
                        sb.append("  [识别]  金额=").append(o.optString("amt"));
                    } else {
                        String why = o.optString("why");
                        sb.append("  [未识别").append(why.isEmpty() ? "" : "：" + why).append("]");
                        if (!o.optString("amt").isEmpty()) {
                            sb.append("  金额=").append(o.optString("amt"));
                        }
                    }
                    sb.append("\n  ").append(o.optString("title"))
                      .append(" / ").append(o.optString("text"));
                    String raw = o.optString("raw");
                    if (!o.optBoolean("ok") && !raw.isEmpty()) {
                        sb.append("\n  原始: ").append(raw);
                    }
                    sb.append("\n\n");
                }
                msg = sb.toString();
            }
        } catch (Throwable e) {
            msg = "读取诊断信息失败：" + e;
        }
        TextView tv = new TextView(this);
        tv.setText(msg);
        tv.setTextSize(12);
        tv.setPadding(dp(14), dp(10), dp(14), dp(10));
        tv.setTextIsSelectable(true);
        ScrollView sv = new ScrollView(this);
        sv.addView(tv);
        new AlertDialog.Builder(this)
                .setTitle("诊断：最近收到的通知")
                .setView(sv)
                .setPositiveButton("知道了", null)
                .setNeutralButton("清空记录", (d, w) -> {
                    getSharedPreferences(NotifyService.PREFS, MODE_PRIVATE)
                            .edit().putString(NotifyService.KEY_RECENT, "[]").apply();
                })
                .show();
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
        int from = Math.max(0, n - 60);
        JSONArray recent = new JSONArray();
        for (int i = from; i < n; i++) {
            try {
                JSONObject o = arr.getJSONObject(i);
                JSONObject r = new JSONObject();
                r.put("idx", i);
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
        if (now - lastSyncAt < SYNC_GAP - 1000) return;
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
