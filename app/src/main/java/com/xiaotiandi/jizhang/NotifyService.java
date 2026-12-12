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
 * 通知监听服务 v6（定稿版）
 *
 * 判定逻辑（不再依赖动词表）：
 *   1. 来自支付类 App
 *   2. 通知里有金额（¥0.01 / 0.01元 / CNY 0.01 ...）
 *   3. 不是收入（收款/入账/退款/refund/received...）
 *   4. 标题是支付类的（Weixin Pay / 支付宝 / Transaction...），避免把聊天当消费
 *   → 同时满足就记一笔
 *
 * 诊断会写明"为什么没记"，避免再靠猜。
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
    /** 金额：¥0.01 / ￥0.01 / CNY 0.01 / RMB 0.01 / $0.01 / 0.01元 / 0.01 yuan */
    private static final Pattern AMT = Pattern.compile(
            "(?:¥|￥|CNY|RMB|USD|\\$|￡)\\s*(\\d+(?:[.,]\\d{1,2})?)" +
            "|(\\d+(?:[.,]\\d{1,2})?)\\s*(?:元|块钱|yuan|rmb)",
            Pattern.CASE_INSENSITIVE);
    /** 兜底：没有货币符号、但形如 0.01 的金额（仅在标题是支付类时启用） */
    private static final Pattern BARE_AMT = Pattern.compile(
            "(?<![\\d.])(\\d{1,6}[.,]\\d{2})(?![\\d])");
    /** 收入/退款类（中英）—— 命中就不记 */
    private static final Pattern INCOME = Pattern.compile(
            "(收款|收钱|入账|到账|转入|退款|退回|收入|还款|红包收到|" +
            "received|refund|refunded|credited|income|deposit|cashback|" +
            "reversal|transferred to you|you received)",
            Pattern.CASE_INSENSITIVE);
    /** 标题像支付通知（中英）—— 防聊天误记 */
    private static final Pattern TITLE_PAY = Pattern.compile(
            "(微信支付|支付宝|支付|交易|账单|消费|转账|收款|花呗|余额宝|钱包|银行卡|信用卡|扣款|" +
            "weixin\\s*pay|wechat\\s*pay|alipay|pay|payment|payments|" +
            "transaction|transactions|purchase|wallet|billing|bill|charge|debit)",
            Pattern.CASE_INSENSITIVE);
    /** 商户：你在XX有一笔 / paid to XX / 向XX付款 */
    private static final Pattern MERCHANT = Pattern.compile(
            "(?:你在(.{2,20}?)(?:有一笔|消费|支付|付款))|" +
            "(?:paid to\\s+(.{2,24}))|" +
            "(?:向(.{2,20}?)(?:付款|支付))",
            Pattern.CASE_INSENSITIVE);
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
            StringBuilder sb = new StringBuilder();
            Bundle ex = n.extras;
            if (ex != null) {
                CharSequence t = ex.getCharSequence(Notification.EXTRA_TITLE);
                if (t != null) {
                    title = t.toString().trim();
                    sb.append(title).append(' ');
                }
                append(sb, ex.getCharSequence(Notification.EXTRA_TEXT));
                append(sb, ex.getCharSequence(Notification.EXTRA_BIG_TEXT));
                append(sb, ex.getCharSequence(Notification.EXTRA_SUB_TEXT));
                append(sb, ex.getCharSequence(Notification.EXTRA_INFO_TEXT));
                append(sb, ex.getCharSequence(Notification.EXTRA_SUMMARY_TEXT));
                try {
                    CharSequence[] lines =
                            ex.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);
                    if (lines != null) for (CharSequence line : lines) append(sb, line);
                } catch (Throwable ignore) {
                }
            }
            if (n.tickerText != null) append(sb, n.tickerText);
            String all = sb.toString().trim();
            if (all.isEmpty()) return;
            String pkgShort = pkg.contains("alipay") ? "支付宝"
                    : pkg.equals("com.tencent.mm") ? "微信"
                    : pkg;
            // ---- 判定 ----
            boolean titlePay = TITLE_PAY.matcher(title).find();
            boolean hasCurrency = all.contains("¥") || all.contains("￥")
                    || all.toLowerCase(Locale.ROOT).contains("cny")
                    || all.toLowerCase(Locale.ROOT).contains("rmb");
            // 先按带货币符号的规则取金额
            Matcher mAmt = AMT.matcher(all);
            boolean hasAmt = mAmt.find();
            String amtTxt = "";
            if (hasAmt) {
                amtTxt = mAmt.group(1) != null ? mAmt.group(1) : mAmt.group(2);
            }
            // 兜底：标题是支付类时，允许没有货币符号的形如 0.01 的数字
            if ((amtTxt == null || amtTxt.isEmpty()) && titlePay) {
                Matcher mBare = BARE_AMT.matcher(all);
                if (mBare.find()) {
                    amtTxt = mBare.group(1);
                    hasAmt = true;
                }
            }
            if (amtTxt != null) amtTxt = amtTxt.replace(",", ".");
            // 原始转储：未识别时用它看通知里到底有什么（含自定义布局字段）
            String rawDump = "";
            try {
                if (ex != null) rawDump = ex.toString();
            } catch (Throwable ignore) {
            }
            boolean isIncome = INCOME.matcher(all).find();
            String why;
            boolean ok;
            boolean titleEmpty = title.isEmpty();
            if (!hasAmt) {
                ok = false;
                why = "通知里没有金额";
            } else if (isIncome) {
                ok = false;
                why = "判定为收入/退款";
            } else if (!titlePay && !(titleEmpty && hasCurrency)) {
                // 标题不是支付类的（比如聊天里出现「转你 ¥50」），挡掉
                ok = false;
                why = "标题不像支付通知（可能是聊天）";
            } else {
                ok = true;
                why = "ok";
            }
            addRecent(pkgShort, title, all, ok, amtTxt, why, rawDump);
            if (!ok) return;
            double amount = Double.parseDouble(amtTxt);
            if (amount <= 0) return;
            String key = pkg + "|" + all;
            long now = System.currentTimeMillis();
            if (key.equals(lastKey) && now - lastAt < 10000) return;
            lastKey = key;
            lastAt = now;
            String merchant = title.isEmpty() ? "支出" : title;
            Matcher mm = MERCHANT.matcher(all);
            if (mm.find()) {
                for (int g = 1; g <= mm.groupCount(); g++) {
                    String v = mm.group(g);
                    if (v != null && !v.trim().isEmpty()) {
                        merchant = v.trim();
                        break;
                    }
                }
            }
            String date = new SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(new Date());
            saveRow(date, merchant, all, amount);
            Log.i(TAG, "记录 " + amount + " @ " + merchant);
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
    private void addRecent(String pkgShort, String title, String all,
                           boolean ok, String amt, String why, String raw) {
        try {
            SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
            JSONArray arr = new JSONArray(sp.getString(KEY_RECENT, "[]"));
            JSONObject o = new JSONObject();
            o.put("t", new SimpleDateFormat("HH:mm:ss", Locale.CHINA).format(new Date()));
            o.put("pkg", pkgShort);
            o.put("title", title.length() > 40 ? title.substring(0, 40) : title);
            o.put("text", all.length() > 120 ? all.substring(0, 120) : all);
            o.put("ok", ok);
            o.put("amt", amt == null ? "" : amt);
            o.put("why", why == null ? "" : why);
            String rawTrim = (raw == null) ? "" : raw;
            if (rawTrim.length() > 240) rawTrim = rawTrim.substring(0, 240);
            o.put("raw", rawTrim);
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
