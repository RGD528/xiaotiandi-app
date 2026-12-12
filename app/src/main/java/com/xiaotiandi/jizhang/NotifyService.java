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
 * 通知监听服务 v3
 *
 * v3 关键改动：把通知里「所有可能装文字的地方」都读一遍。
 *   微信的支付通知常用 InboxStyle（多行样式），正文在 EXTRA_TEXT_LINES 数组里；
 *   只读 EXTRA_TEXT 会拿到空值 —— 这是之前「收到但未识别」的原因。
 */
public class NotifyService extends NotificationListenerService {
    public static final String PREFS = "bills";
    public static final String KEY_ROWS = "rows";
    public static final String KEY_RECENT = "recent";
    private static final String TAG = "NotifyService";
    private static final int RECENT_MAX = 30;
    private static final String[] PAY_PKGS = {
            "com.eg.android.AlipayGphone",
            "com.tencent.mm",
            "com.tencent.mobileqq",
            "com.unionpay",
            "com.unionpay.tsmservice",
            "com.jd.jrapp",
            "com.sankuai.meituan",
            "me.ele",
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
    private static final Pattern OUT =
            Pattern.compile("(支付成功|付款成功|已支付|支付凭证|微信支付|付款|消费|扣款|支出|交易成功|已付款|支付)");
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
            StringBuilder sb = new StringBuilder();
            String title = "";
            Bundle ex = n.extras;
            if (ex != null) {
                CharSequence t = ex.getCharSequence(Notification.EXTRA_TITLE);
                if (t != null) {
                    title = t.toString();
                    sb.append(title).append(' ');
                }
                append(sb, ex.getCharSequence(Notification.EXTRA_TEXT));
                append(sb, ex.getCharSequence(Notification.EXTRA_BIG_TEXT));
                append(sb, ex.getCharSequence(Notification.EXTRA_SUB_TEXT));
                append(sb, ex.getCharSequence(Notification.EXTRA_INFO_TEXT));
                append(sb, ex.getCharSequence(Notification.EXTRA_SUMMARY_TEXT));
                // 关键：InboxStyle 的多行正文都在这里
                try {
                    CharSequence[] lines =
                            ex.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);
                    if (lines != null) {
                        for (CharSequence line : lines) append(sb, line);
                    }
                } catch (Throwable ignore) {
                }
            }
            if (n.tickerText != null) append(sb, n.tickerText);
            String all = sb.toString().trim();
            if (all.isEmpty()) return;
            String pkgShort = pkg.contains("alipay") ? "支付宝"
                    : pkg.equals("com.tencent.mm") ? "微信"
                    : pkg;
            boolean matched = OUT.matcher(all).find() && !IN.matcher(all).find();
            Matcher m0 = AMT.matcher(all);
            String amtTxt = m0.find() ? (m0.group(1) != null ? m0.group(1) : m0.group(2)) : "";
            addRecent(pkgShort, title, all, matched, amtTxt);
            if (!matched) return;
            Matcher m = AMT.matcher(all);
            if (!m.find()) return;
            String num = m.group(1) != null ? m.group(1) : m.group(2);
            if (num == null) return;
            double amount = Double.parseDouble(num);
            if (amount <= 0) return;
            String key = pkg + "|" + all;
            long now = System.currentTimeMillis();
            if (key.equals(lastKey) && now - lastAt < 10000) return;
            lastKey = key;
            lastAt = now;
            String merchant = title.isEmpty() ? "支出" : title;
            Matcher mm = MERCHANT.matcher(all);
            if (mm.find()) merchant = mm.group(1);
            String date = new SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(new Date());
            saveRow(date, merchant, all, amount);
            Log.i(TAG, "记下一笔 " + amount + " @ " + merchant);
        } catch (Throwable e) {
            Log.e(TAG, "parse error", e);
        }
    }
    private void append(StringBuilder sb, CharSequence cs) {
        if (cs == null) return;
        String s = cs.toString().trim();
        if (s.isEmpty()) return;
        if (sb.indexOf(s) >= 0) return;
        sb.append(s).append(' ');
    }
    private boolean isPayApp(String pkg) {
        if (pkg == null) return false;
        for (String p : PAY_PKGS) {
            if (p.equals(pkg) || pkg.startsWith(p + ".")) return true;
        }
        return false;
    }
    private void addRecent(String pkgShort, String title, String all, boolean matched, String amt) {
        try {
            SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
            JSONArray arr = new JSONArray(sp.getString(KEY_RECENT, "[]"));
            JSONObject o = new JSONObject();
            o.put("t", new SimpleDateFormat("HH:mm:ss", Locale.CHINA).format(new Date()));
            o.put("pkg", pkgShort);
            o.put("title", title.length() > 40 ? title.substring(0, 40) : title);
            o.put("text", all.length() > 120 ? all.substring(0, 120) : all);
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
            SharedPreferences sp = getSharedPreferences(NotifyService.PREFS, MODE_PRIVATE);
            JSONArray arr = new JSONArray(sp.getString(KEY_ROWS, "[]"));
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
