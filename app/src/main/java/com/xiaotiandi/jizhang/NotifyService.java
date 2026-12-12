package com.xiaotiandi.jizhang;

import android.app.Notification;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 通知监听服务：抓支付宝/微信等支付类通知，解析金额，存到 SharedPreferences。
 * 只读贷、"存"，展示由 MainActivity 负责。
 *
 * v2 新增：把最近 30 条收到的通知原文也存下来（KEY_RECENT），
 * 方便在 App 的「诊断」里看"为什么没记上"。
 */
public class NotifyService extends NotificationListenerService {

    public static final String PREFS = "bills";
    public static final String KEY_ROWS = "rows";
    public static final String KEY_RECENT = "recent";   // 最近收到的通知原文

    private static final String TAG = "NotifyService";
    private static final int RECENT_MAX = 30;

    /** 支付类 App 白名单 */
    private static final String[] PAY_PKGS = {
            "com.eg.android.AlipayGphone",   // 支付宝
            "com.tencent.mm",                // 微信
            "com.tencent.mobileqq",          // QQ 钱包
            "com.unionpay",                  // 云闪付
            "com.unionpay.tsmservice",
            "com.jd.jrapp",                  // 京东金融
            "com.sankuai.meituan",           // 美团
            "me.ele",                        // 饿了么
            "com.taobao.taobao",
            "com.jingdong.app.mall",
            "com.xiaomi.wallet",
            "com.huawei.wallet",
            "com.icbc",
            "com.ccb.longjiLife",
            "com.chinamworld.main",
            "com.cmbchina.ccd.pluto.cmbActivity"
    };

    private static final Pattern AMT =
            Pattern.compile("(?:¥|￥)\\s*(\\d+(?:\\.\\d{1,2})?)|(\\d+(?:\\.\\d{1,2})?)\\s*元");

    /** 支出类关键词（放宽：支付宝用「支出」，微信可能用「凭证」「已支付」） */
    private static final Pattern OUT =
            Pattern.compile("(支付成功|付款成功|已支付|支付凭证|微信支付|付款|消费|扣款|支出|交易成功|已付款)");

    /** 收入类关键词 */
    private static final Pattern IN =
            Pattern.compile("(收款|收钱|入账|到账|转入|退款|退回|收入|还款)");

    private static final Pattern MERCHANT =
            Pattern.compile("你在(.{2,20}?)(?:有一笔|消费|支付|付款)");

    private long lastAt = 0;
    private String lastKey = "";

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        try {
            if (sbn == null) return;
            String pkg = sbn.getPackageName();
            if (!isPayApp(pkg)) return;

            Notification n = sbn.getNotification();
            if (n == null) return;

            String title = "";
            String text = "";
            if (n.extras != null) {
                CharSequence t = n.extras.getCharSequence(Notification.EXTRA_TITLE);
                CharSequence x = n.extras.getCharSequence(Notification.EXTRA_TEXT);
                if (t != null) title = t.toString();
                if (x != null) text = x.toString();
                if (text.isEmpty()) {
                    CharSequence big = n.extras.getCharSequence(Notification.EXTRA_BIG_TEXT);
                    if (big != null) text = big.toString();
                }
                if (text.isEmpty()) {
                    CharSequence sub = n.extras.getCharSequence(Notification.EXTRA_SUB_TEXT);
                    if (sub != null) text = sub.toString();
                }
            }
            if (text.isEmpty()) {
                CharSequence tk = n.tickerText;
                if (tk != null) text = tk.toString();
            }

            String all = title + " " + text;
            if (all.trim().isEmpty()) return;

            // 先把原文记到「最近」，无论是否解析成功
            String pkgShort = pkg.contains("alipay") ? "支付宝"
                    : pkg.equals("com.tencent.mm") ? "微信"
                    : pkg;
            boolean matched = OUT.matcher(all).find() && !IN.matcher(all).find();
            Matcher m0 = AMT.matcher(all);
            String amtTxt = m0.find() ? (m0.group(1) != null ? m0.group(1) : m0.group(2)) : "";
            addRecent(pkgShort, title, text, matched, amtTxt);

            // 方向判断：有收入词没支出词 → 跳过
            if (IN.matcher(all).find() && !OUT.matcher(all).find()) return;
            if (!OUT.matcher(all).find()) return;

            Matcher m = AMT.matcher(all);
            if (!m.find()) return;
            String num = m.group(1) != null ? m.group(1) : m.group(2);
            if (num == null) return;
            double amount = Double.parseDouble(num);
            if (amount <= 0) return;

            // 同一条通知 10 秒内只记一次
            String key = pkg + "|" + title + "|" + text;
            long now = System.currentTimeMillis();
            if (key.equals(lastKey) && now - lastAt < 10000) return;
            lastKey = key;
            lastAt = now;

            String merchant = title.isEmpty() ? "支出" : title;
            Matcher mm = MERCHANT.matcher(text);
            if (mm.find()) merchant = mm.group(1);

            String date = new SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(new Date());
            saveRow(date, merchant, text, amount);
            Log.i(TAG, "记下一笔 " + amount + " @ " + merchant);

        } catch (Throwable e) {
            Log.e(TAG, "parse error", e);
        }
    }

    private boolean isPayApp(String pkg) {
        if (pkg == null) return false;
        for (String p : PAY_PKGS) {
            if (p.equals(pkg) || pkg.startsWith(p + ".")) return true;
        }
        return false;
    }

    /** 记录最近收到的通知原文，供「诊断」查看 */
    private void addRecent(String pkgShort, String title, String text, boolean matched, String amt) {
        try {
            SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
            JSONArray arr = new JSONArray(sp.getString(KEY_RECENT, "[]"));

            JSONObject o = new JSONObject();
            o.put("t", new SimpleDateFormat("HH:mm:ss", Locale.CHINA).format(new Date()));
            o.put("pkg", pkgShort);
            o.put("title", title.length() > 40 ? title.substring(0, 40) : title);
            o.put("text", text.length() > 80 ? text.substring(0, 80) : text);
            o.put("ok", matched);
            o.put("amt", amt);

            JSONArray out = new JSONArray();
            out.put(o);
            for (int i = 0; i < arr.length() && i < RECENT_MAX - 1; i++) {
                out.put(arr.get(i));
            }
            sp.edit().putString(KEY_RECENT, out.toString()).apply();
        } catch (Throwable e) {
            Log.e(TAG, "recent error", e);
        }
    }

    private void saveRow(String date, String peer, String text, double amount) {
        try {
            SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
            String raw = sp.getString(KEY_ROWS, "[]");
            JSONArray arr = new JSONArray(raw);

            JSONObject o = new JSONObject();
            o.put("date", date);
            o.put("peer", peer);
            o.put("text", text.length() > 40 ? text.substring(0, 40) : text);
            o.put("amount", amount);
            o.put("ts", System.currentTimeMillis());
            arr.put(o);

            sp.edit().putString(KEY_ROWS, arr.toString()).apply();
        } catch (Throwable e) {
            Log.e(TAG, "save error", e);
        }
    }
}
