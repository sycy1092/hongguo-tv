package cn.hongguo.phone.ui;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

import cn.hongguo.tv.account.Account;
import cn.hongguo.tv.account.AccountApi;
import cn.hongguo.tv.account.QrLoginManager;

/**
 * 手机登录：红果 App 扫码（和电视端同一套二维码登录），外加从电脑版导入登录态。
 *
 * 短信验证码登录已按需求去掉：这条路上游对我们这个客户端一律回
 * 「为保证账号安全，暂不支持此操作」，补了 biz_params 重放也过不去。
 */
public class LoginActivity extends Activity {

    /** 调试/验收：adb 直接带登录码进来（仅 debug 构建使用）。 */
    static final String EXTRA_IMPORT_CODE = "importCode";

    private final Handler ui = new Handler(Looper.getMainLooper());
    private AccountApi accountApi;

    private QrLoginManager qr;
    private ImageView qrImage;
    private TextView qrStatus, status, refreshBtn;
    private EditText importInput;
    private TextView importBtn;
    private boolean busy;
    private boolean foreground;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        accountApi = new AccountApi(this);
        buildUi();
        if (cn.hongguo.tv.BuildConfig.DEBUG) {
            String code = getIntent() == null ? null : getIntent().getStringExtra(EXTRA_IMPORT_CODE);
            if (code != null && !code.isEmpty() && importInput != null) {
                importInput.setText(code);
                importSession();
            }
        }
    }

    @Override protected void onResume() {
        super.onResume();
        foreground = true;
        // 扫码通常是在同一台手机上用红果 App 扫的，扫完我们会从后台回来：
        // 已经登录就直接收尾；还没登录就沿用原来那张二维码，不能重新生成
        // （重新生成等于把刚扫的那张作废，表现就是"扫了没反应"）。
        if (Account.load(this).loggedIn()) {
            stopQr();
            if (status != null) status.setText("扫码登录成功");
            cn.hongguo.tv.cache.LibraryRepository.get(this).sync(true);
            finish();
            return;
        }
        if (qr == null) startQr();
    }

    @Override protected void onPause() {
        super.onPause();
        // 只停界面刷新，轮询继续：切到红果 App 扫码期间也要能收到确认。
        foreground = false;
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        ui.removeCallbacksAndMessages(null);
        stopQr();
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

        TextView brand = PhoneUi.title(this, "果果短剧", 24);
        brand.setTextColor(PhoneUi.ACCENT);
        brand.setPadding(0, PhoneUi.dp(this, 16), 0, PhoneUi.dp(this, 6));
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

        TextView hint = PhoneUi.text(this, "用红果短剧 App 扫码登录，和电视端同一个账号", 12, PhoneUi.DIM);
        hint.setPadding(0, 0, 0, PhoneUi.dp(this, 14));
        root.addView(hint);

        qrImage = new ImageView(this);
        qrImage.setScaleType(ImageView.ScaleType.FIT_CENTER);
        qrImage.setBackground(PhoneUi.rounded(0xFFFFFFFF, 12, this));
        int qrSide = Math.min(PhoneUi.screenWidth(this) - PhoneUi.dp(this, 96), PhoneUi.dp(this, 260));
        LinearLayout.LayoutParams qrLp = new LinearLayout.LayoutParams(qrSide, qrSide);
        qrLp.gravity = Gravity.CENTER_HORIZONTAL;
        root.addView(qrImage, qrLp);

        qrStatus = PhoneUi.text(this, "正在生成二维码…", 12, PhoneUi.DIM);
        qrStatus.setGravity(Gravity.CENTER);
        qrStatus.setPadding(0, PhoneUi.dp(this, 12), 0, 0);
        root.addView(qrStatus);

        refreshBtn = PhoneUi.button(this, "刷新二维码", false);
        refreshBtn.setOnClickListener(v -> startQr());
        LinearLayout.LayoutParams refreshLp = new LinearLayout.LayoutParams(-2, -2);
        refreshLp.gravity = Gravity.CENTER_HORIZONTAL;
        refreshLp.topMargin = PhoneUi.dp(this, 10);
        root.addView(refreshBtn, refreshLp);

        status = PhoneUi.text(this, "", 12, PhoneUi.DIM);
        status.setPadding(0, PhoneUi.dp(this, 10), 0, 0);
        root.addView(status);

        // 备用登录：从电脑版导入会话（扫码不方便时用）。
        TextView or = PhoneUi.text(this, "—— 或者 ——", 11, PhoneUi.DIM);
        or.setGravity(Gravity.CENTER);
        or.setPadding(0, PhoneUi.dp(this, 20), 0, PhoneUi.dp(this, 10));
        root.addView(or);
        TextView importHint = PhoneUi.text(this,
                "从电脑导入登录：电脑版已登录时，在电脑上运行 tools\\export-login.ps1 -Clipboard，"
                        + "把复制的码粘贴到下面。", 12, PhoneUi.DIM);
        importHint.setLineSpacing(PhoneUi.dp(this, 3), 1f);
        root.addView(importHint);
        importInput = field("粘贴电脑版导出的登录码", InputType.TYPE_CLASS_TEXT);
        importInput.setSingleLine(false);
        importInput.setMaxLines(4);
        root.addView(importInput, inputLp());
        importBtn = PhoneUi.button(this, "导入登录", false);
        importBtn.setOnClickListener(v -> importSession());
        LinearLayout.LayoutParams importLp = new LinearLayout.LayoutParams(-1, -2);
        importLp.topMargin = PhoneUi.dp(this, 10);
        root.addView(importBtn, importLp);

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

    // ------------------------------------------------------------------ 扫码登录

    private void startQr() {
        stopQr();
        if (qrStatus != null) qrStatus.setText("正在生成二维码…");
        if (qrImage != null) qrImage.setImageDrawable(null);
        qr = new QrLoginManager(accountApi, state -> ui.post(() -> {
            if (!foreground || isFinishing() || isDestroyed()) return;
            renderQr(state);
        }));
        qr.start();
    }

    private void renderQr(QrLoginManager.State state) {
        if (cn.hongguo.tv.BuildConfig.DEBUG) {
            try {
                java.io.FileWriter w = new java.io.FileWriter(new java.io.File(getFilesDir(), "qr.log"), true);
                w.write("state=" + state.status + " msg=" + state.message + " image=" + (state.imageBytes == null ? 0 : state.imageBytes.length) + "\n");
                w.close();
            } catch (Exception ignored) { }
        }
        if (qrStatus != null) qrStatus.setText(state.message);
        if ("confirmed".equals(state.status)) {
            stopQr();
            if (status != null) status.setText("扫码登录成功");
            cn.hongguo.tv.cache.LibraryRepository.get(this).sync(true);
            finish();
            return;
        }
        if (state.terminal()) {
            if (qrImage != null && "expired".equals(state.status)) qrImage.setImageDrawable(null);
            return;
        }
        if (state.imageBytes != null && state.imageBytes.length > 0) {
            Bitmap bitmap = BitmapFactory.decodeByteArray(state.imageBytes, 0, state.imageBytes.length);
            if (bitmap != null && qrImage != null) qrImage.setImageBitmap(bitmap);
        }
    }

    private void stopQr() {
        QrLoginManager previous = qr;
        qr = null;
        if (previous != null) previous.close();
    }

    // ------------------------------------------------------------------ 电脑导入

    /**
     * 从电脑版导入登录态：解析电脑导出的码 → 先写本机 → 用 userInfo 核对 →
     * 核对不过就恢复原来的登录态，不留下半截会话。
     */
    private void importSession() {
        if (busy) return;
        final String typed = importInput.getText().toString().replaceAll("\\s+", "");
        if (typed.isEmpty()) {
            status.setText("先把电脑上导出的登录码粘贴进来");
            return;
        }
        final cn.hongguo.tv.account.LoginCode.Session session;
        try {
            session = cn.hongguo.tv.account.LoginCode.parse(typed);
        } catch (Exception error) {
            status.setText("登录码格式不对，重新从电脑复制一次");
            return;
        }
        if (!session.usable()) {
            status.setText("这段码里没有登录态，请在电脑版重新导出");
            return;
        }
        final String cookie = session.cookie;
        final String token = session.token;
        final String uid = session.uid;
        final String name = session.name;

        busy = true;
        stopQr();
        importBtn.setEnabled(false);
        status.setText("正在核对登录态…");
        final Account before = Account.load(this);
        Account.save(this, cookie, token, uid, name, "");
        new Thread(() -> {
            boolean ok = false;
            String message = "";
            try {
                JSONObject info = accountApi.userInfo();
                ok = info != null && info.optInt("code", -1) == 0;
                if (!ok) message = info == null ? "电脑版登录态已失效" : failure(info);
            } catch (Exception error) {
                message = error.getMessage() == null ? "电脑版登录态已失效，请在电脑版重新登录后再导出" : error.getMessage();
            }
            final boolean good = ok;
            final String detail = message;
            ui.post(() -> {
                busy = false;
                importBtn.setEnabled(true);
                if (good) {
                    status.setText("导入成功");
                    cn.hongguo.tv.cache.LibraryRepository.get(this).sync(true);
                    finish();
                } else {
                    // 核对失败就还原，别把用户原来的登录态弄丢。
                    Account.save(this, before.cookie, before.token, before.uid, before.userName, before.mobile);
                    status.setText(detail.isEmpty() ? "导入失败，电脑版登录态可能已失效" : detail);
                }
            });
        }, "phone-import").start();
    }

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
