package cn.hongguo.phone.ui;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

import cn.hongguo.tv.account.Account;
import cn.hongguo.tv.account.AccountApi;

/**
 * 手机登录：验证码登录（系统键盘），登录态与 TV 版同一份（Account 存在本机）
 * 和同一个 passport 会话，所以两边登的是同一个红果账号。
 */
public class LoginActivity extends Activity {

    private static final String TAG = "HgPhoneLogin";

    private final Handler ui = new Handler(Looper.getMainLooper());
    private AccountApi accountApi;
    private EditText mobileInput, codeInput;
    private TextView status, sendBtn, loginBtn;
    private String ticket = "";
    private long sendAt;
    private boolean busy;

    private final Runnable countdown = new Runnable() {
        @Override public void run() {
            long left = 60 - (System.currentTimeMillis() - sendAt) / 1000;
            if (left <= 0) {
                sendBtn.setEnabled(true);
                sendBtn.setText("发送验证码");
                return;
            }
            sendBtn.setText("重新发送 " + left + "s");
            ui.postDelayed(this, 500);
        }
    };

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        accountApi = new AccountApi(this);
        buildUi();
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        ui.removeCallbacksAndMessages(null);
    }

    private void buildUi() {
        LinearLayout root = PhoneUi.column(this);
        root.setBackgroundColor(PhoneUi.BG);
        root.setPadding(PhoneUi.dp(this, 20), PhoneUi.dp(this, 16), PhoneUi.dp(this, 20), PhoneUi.dp(this, 20));

        LinearLayout bar = PhoneUi.row(this);
        TextView back = PhoneUi.button(this, "返回", false);
        back.setOnClickListener(v -> finish());
        bar.addView(back);
        root.addView(bar);

        TextView brand = PhoneUi.title(this, "红果短剧", 24);
        brand.setTextColor(PhoneUi.ACCENT);
        brand.setPadding(0, PhoneUi.dp(this, 24), 0, PhoneUi.dp(this, 6));
        root.addView(brand);

        Account account = Account.load(this);
        if (account.loggedIn()) {
            TextView who = PhoneUi.text(this, "已登录：" + account.displayName(), 15, PhoneUi.TEXT);
            who.setPadding(0, PhoneUi.dp(this, 10), 0, PhoneUi.dp(this, 12));
            root.addView(who);
            TextView logout = PhoneUi.button(this, "退出登录", false);
            logout.setOnClickListener(v -> {
                Account.clear(this);
                recreate();
            });
            root.addView(logout, new LinearLayout.LayoutParams(-2, -2));
            setContentView(root);
            return;
        }

        TextView hint = PhoneUi.text(this, "登录后同步收藏与观看进度，和电视端同一个账号", 12, PhoneUi.DIM);
        hint.setPadding(0, 0, 0, PhoneUi.dp(this, 18));
        root.addView(hint);

        TextView mobileLabel = PhoneUi.text(this, "手机号", 12, PhoneUi.DIM);
        root.addView(mobileLabel);
        mobileInput = field("11 位手机号", InputType.TYPE_CLASS_PHONE);
        root.addView(mobileInput, inputLp());

        LinearLayout codeRow = PhoneUi.row(this);
        codeRow.setPadding(0, PhoneUi.dp(this, 14), 0, 0);
        TextView codeLabel = PhoneUi.text(this, "验证码", 12, PhoneUi.DIM);
        codeRow.addView(codeLabel, new LinearLayout.LayoutParams(0, -2, 1));
        sendBtn = PhoneUi.button(this, "发送验证码", false);
        sendBtn.setOnClickListener(v -> sendCode());
        codeRow.addView(sendBtn);
        root.addView(codeRow);

        codeInput = field("短信里的验证码", InputType.TYPE_CLASS_NUMBER);
        root.addView(codeInput, inputLp());

        loginBtn = PhoneUi.button(this, "登录", true);
        loginBtn.setOnClickListener(v -> submit());
        LinearLayout.LayoutParams loginLp = new LinearLayout.LayoutParams(-1, -2);
        loginLp.topMargin = PhoneUi.dp(this, 18);
        root.addView(loginBtn, loginLp);

        status = PhoneUi.text(this, "", 12, PhoneUi.DIM);
        status.setPadding(0, PhoneUi.dp(this, 12), 0, 0);
        root.addView(status);

        setContentView(root);
    }

    private EditText field(String hint, int type) {
        EditText input = new EditText(this);
        input.setHint(hint);
        input.setHintTextColor(0xFF6E7480);
        input.setTextColor(PhoneUi.TEXT);
        input.setTextSize(15);
        input.setSingleLine(true);
        input.setInputType(type);
        input.setBackground(PhoneUi.rounded(PhoneUi.CARD, 10, 0x22FFFFFF, this));
        input.setPadding(PhoneUi.dp(this, 12), PhoneUi.dp(this, 10),
                PhoneUi.dp(this, 12), PhoneUi.dp(this, 10));
        return input;
    }

    private LinearLayout.LayoutParams inputLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = PhoneUi.dp(this, 6);
        return lp;
    }

    private String mobile() {
        String value = mobileInput.getText().toString().replaceAll("[^0-9]", "");
        return value.length() == 11 ? value : "";
    }

    private void sendCode() {
        if (busy) return;
        final String number = mobile();
        if (number.isEmpty()) {
            status.setText("请先填 11 位手机号");
            return;
        }
        busy = true;
        sendBtn.setEnabled(false);
        status.setText("正在发送…");
        new Thread(() -> {
            try {
                JSONObject body = accountApi.sendCode(number);
                String failure = failure(body);
                ui.post(() -> {
                    busy = false;
                    if (failure != null) {
                        status.setText(failure);
                        sendBtn.setEnabled(true);
                        return;
                    }
                    JSONObject data = body.optJSONObject("data");
                    ticket = data == null ? "" : data.optString("mobile_ticket", "");
                    sendAt = System.currentTimeMillis();
                    sendBtn.setEnabled(false);
                    ui.post(countdown);
                    status.setText("验证码已发送，请查看短信");
                });
            } catch (Exception error) {
                Log.w(TAG, "发送验证码失败", error);
                ui.post(() -> {
                    busy = false;
                    sendBtn.setEnabled(true);
                    status.setText(error.getMessage() == null ? "发送失败，请重试" : error.getMessage());
                });
            }
        }, "phone-send-code").start();
    }

    private void submit() {
        if (busy) return;
        final String number = mobile();
        final String code = codeInput.getText().toString().replaceAll("[^0-9]", "");
        if (number.isEmpty()) {
            status.setText("请先填 11 位手机号");
            return;
        }
        if (code.isEmpty()) {
            status.setText("请填短信里的验证码");
            return;
        }
        busy = true;
        loginBtn.setEnabled(false);
        status.setText("正在登录…");
        final String origin = Account.load(this).sessionIdentity();
        new Thread(() -> {
            try {
                AccountApi.SmsReply reply = accountApi.smsLogin(number, code, ticket);
                boolean ok = reply.commit(origin);
                String failure = ok ? null : failure(reply.body);
                ui.post(() -> {
                    busy = false;
                    loginBtn.setEnabled(true);
                    if (ok) {
                        status.setText("登录成功");
                        // 登录后立刻同步收藏和观看历史（预约接口还没接）。
                        cn.hongguo.tv.cache.LibraryRepository.get(this).sync(true);
                        finish();
                    } else {
                        status.setText(failure == null ? "登录失败，请重试" : failure);
                    }
                });
            } catch (Exception error) {
                Log.w(TAG, "登录失败", error);
                ui.post(() -> {
                    busy = false;
                    loginBtn.setEnabled(true);
                    status.setText(error.getMessage() == null ? "登录失败，请重试" : error.getMessage());
                });
            }
        }, "phone-login").start();
    }

    /** 上游错误都在 data.error_code/description 里；没有错误时返回 null。 */
    private static String failure(JSONObject body) {
        if (body == null) return "服务没有响应，请重试";
        if (body.optInt("code", 0) != 0) {
            return body.optString("message", body.optString("description", "请求失败，请重试"));
        }
        JSONObject data = body.optJSONObject("data");
        if (data == null) return null;
        int errorCode = data.optInt("error_code", 0);
        if (errorCode == 0) return null;
        String message = data.optString("description", data.optString("message", ""));
        return message.isEmpty() ? "请求未通过（错误码 " + errorCode + "），请重试" : message;
    }
}
