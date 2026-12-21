package cn.hongguo.tv.ui;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.InputType;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

import cn.hongguo.tv.account.Account;
import cn.hongguo.tv.account.AccountApi;
import cn.hongguo.tv.account.QrLoginManager;
import cn.hongguo.tv.api.Api;

/**
 * 账号页：验证码登录 / 收藏 / 观看历史。
 *
 * 三段式布局（未登录时只显示第一段）：
 *   1. 账号卡：头像 + 昵称/手机号 + 登录/退出
 *   2. 收藏：云端书架，点开即可播放
 *   3. 历史：云端观看记录，点开从上次那一集续播
 *
 * 为什么历史和收藏要读云端而不是本地：
 *   手机端看过的剧必须在这里也能看到（用户对「历史」的预期是跨端的）。
 *   本地的 PlayProgress 只记「这台设备看到哪」，云端才是全局真相。
 *   播放时同时写两边：本地保证离线续播，云端保证跨端同步。
 */
public class AccountActivity extends TvActivity {

    private static final String TAG = "HgAccount";

    private AccountApi account;
    private Api api;

    private LinearLayout accountCard;
    private LinearLayout loginForm;
    private LinearLayout loginFields;
    private LinearLayout loginModes;
    private LinearLayout qrPanel;
    private LinearLayout lists;

    private TextView smsModeBtn;
    private TextView qrModeBtn;
    private ImageView qrImage;
    private TextView qrPlaceholder;
    private TextView qrStatusView;
    private TextView qrExpiryView;
    private TextView qrRefreshBtn;
    private TextView qrCancelBtn;
    // 二维码会话挂在进程上，不跟着 Activity 走：扫码时电视常被切走，
    // Activity 可能被回收重建，会话一销毁就等于换了一张新码，手机确认的是旧码。
    private static QrLoginManager qrShared;
    private static QrLoginManager.State qrSharedState;
    private static long qrSharedGeneration;
    private static java.lang.ref.WeakReference<AccountActivity> qrOwner;
    private boolean qrMode;
    private boolean foreground;
    private String qrAttemptId = "";
    private String qrStatus = "cancelled";
    private long qrExpiresAt;
    private final Runnable qrExpiryTick = new Runnable() {
        @Override public void run() {
            if (!foreground || !qrMode || qrExpiresAt <= 0 || isQrTerminal(qrStatus)) return;
            long seconds = Math.max(0, (qrExpiresAt - System.currentTimeMillis() + 999) / 1000);
            qrExpiryView.setText(seconds > 0 ? "二维码有效期 · " + seconds + " 秒" : "正在确认最后一次扫码结果…");
            if (seconds <= 0) {
                clearQrImage();
                qrPlaceholder.setText("二维码已到期");
                return;
            }
            qrExpiryView.postDelayed(this, 1000);
        }
    };

    private EditText mobileInput;
    private EditText codeInput;
    private Button sendCodeBtn;
    private Button loginBtn;
    private TextView statusView;
    private Button cacheButton;
    private View accountBack;
    private boolean loggedInUi;
    private boolean compactLogin;

    private cn.hongguo.tv.cache.LibraryRepository library;
    private final Runnable libraryUpdated=()->{if(!isDestroyed()&&cn.hongguo.tv.account.Account.load(this).loggedIn())loadLists();};
    private final SmsAttempt smsAttempt = new SmsAttempt();
    private boolean smsBusy;
    private long smsCooldownUntil;
    private final Runnable smsCountdown = this::refreshSmsButtons;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        account = new AccountApi(this);
        library = cn.hongguo.tv.cache.LibraryRepository.get(this);
        api = new Api(this);
        // 兜底：签名的 Context 由 Application 绑定，但如果是被别的方式
        // 拉起的进程（极少数老系统），这里再绑一次不花代价。
        cn.hongguo.tv.sign.RequestSigner.bind(this);
        buildUi();
        refresh();
    }

    // --------------------------------------------------------------- 布局

    private void buildUi() {
        android.util.DisplayMetrics display = getResources().getDisplayMetrics();
        compactLogin = Math.min(display.widthPixels, display.heightPixels) / display.density < 500;
        // 存成字段：showKeypad/hideKeypad 需要改它的 padding，
        // 而那两个方法在 buildUi 之外调用。
        pageSv = new ScrollView(this);
        final ScrollView sv = pageSv;
        sv.setBackgroundColor(TvUi.BG);
        sv.setFocusable(false);
        sv.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        // 上下留白从 32dp 压到 14dp：账号页未登录时要一屏放下
        // 标题 + 账号卡 + 手机号/验证码 + 内置数字键盘。
        // 原来的 32dp 让键盘最后一行永远在屏幕外（电视上等于不可用）。
        root.setPadding(dp(48), dp(compactLogin ? 10 : 14), dp(48), dp(compactLogin ? 10 : 14));
        sv.addView(root);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        // 标题栏高度从默认按钮高度（约 96px）压到 40dp：
        // 这一行的存在感很低，省下的高度刚好够键盘最后一行。
        top.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(compactLogin ? 36 : 40)));
        Button back = new Button(this);
        back.setTag("account-back");
        back.setId(View.generateViewId());
        back.setFocusableInTouchMode(true);
        accountBack = back;
        back.setText("返回");
        back.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        back.setTextColor(TvUi.TEXT);
        back.setAllCaps(false);
        back.setPadding(dp(16), 0, dp(16), 0);
        back.setMinWidth(0);
        back.setMinHeight(0);
        // 之前这里是裸 Button，深色主题下没有任何背景/描边，看着像“没有样式”。
        back.setBackground(TvFocus.stateBg(this, 10, TvUi.SURFACE,
                0xFF263750, 0xFF324259, TvUi.ACCENT));
        back.setOnClickListener(v -> finish());
        top.addView(back, new LinearLayout.LayoutParams(dp(96), dp(34)));
        TextView title = new TextView(this);
        title.setText("账号与同步");
        title.setTextColor(Color.WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        title.setPadding(dp(16), 0, 0, 0);
        top.addView(title);

        // 「检查更新」放在顶栏：它对未登录用户同样重要 —— 恰恰是登录
        // 出问题时最需要升级。之前它挂在「已登录」卡片里，未登录时
        // 整个按钮不存在，用户没法自救。
        LinearLayout spacer = new LinearLayout(this);
        top.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));
        // 「清理缓存」放在顶栏：未登录也能看到当前占用、手动清一下。
        cacheButton = new Button(this);
        cacheButton.setText("清理缓存");
        cacheButton.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        cacheButton.setTextColor(TvUi.TEXT);
        cacheButton.setAllCaps(false);
        cacheButton.setMinWidth(0);
        cacheButton.setMinHeight(0);
        cacheButton.setPadding(dp(14), 0, dp(14), 0);
        cacheButton.setBackground(TvFocus.stateBg(this, 10, TvUi.SURFACE,
                0xFF263750, 0xFF324259, TvUi.ACCENT));
        cacheButton.setTag("account-cache");
        cacheButton.setOnClickListener(v -> confirmClearCache());
        LinearLayout.LayoutParams cacheLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(34));
        cacheLp.setMargins(0, 0, dp(10), 0);
        top.addView(cacheButton, cacheLp);
        Button upd = new Button(this);
        upd.setText("检查更新");
        upd.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        upd.setTextColor(TvUi.TEXT);
        upd.setAllCaps(false);
        upd.setMinWidth(0);
        upd.setMinHeight(0);
        upd.setBackground(TvFocus.stateBg(this, 10, TvUi.SURFACE,
                0xFF263750, 0xFF324259, TvUi.ACCENT));
        upd.setPadding(dp(14), 0, dp(14), 0);
        upd.setOnClickListener(v -> checkUpdate());
        top.addView(upd, new LinearLayout.LayoutParams(dp(140), dp(34)));
        root.addView(top);

        statusView = new TextView(this);
        statusView.setTextColor(0xFFB0B0B0);
        statusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        // 状态行只在有话说时占高度；空着时不留白，把纵向空间让给键盘。
        statusView.setPadding(dp(4), dp(compactLogin ? 4 : 6), 0, dp(compactLogin ? 0 : 2));
        root.addView(statusView);

        accountCard = new LinearLayout(this);
        accountCard.setOrientation(LinearLayout.VERTICAL);
        root.addView(accountCard);

        buildLoginOptions(root);

        loginForm = new LinearLayout(this);
        loginForm.setOrientation(LinearLayout.HORIZONTAL);
        loginForm.setGravity(Gravity.TOP);
        // 顶部不再留白：标题栏到手机号之间原来是 10dp + status 的 padding，
        // 叠起来约 40dp，正好是键盘最后一行的位置。
        loginForm.setPadding(0, 0, 0, 0);
        root.addView(loginForm);

        buildQrPanel(root);

        lists = new LinearLayout(this);
        lists.setOrientation(LinearLayout.VERTICAL);
        root.addView(lists);

        // 表单与数字盘并排占据真实布局空间；展开时不会盖住输入框或按钮。
        keypadHost = new LinearLayout(this);
        keypadHost.setOrientation(LinearLayout.VERTICAL);
        keypadHost.setBackground(TvFocus.round(this, 12, TvUi.SURFACE, 0, 0));
        keypadHost.setPadding(dp(14), dp(compactLogin ? 10 : 12), dp(14), dp(compactLogin ? 10 : 12));
        keypadHost.setVisibility(View.GONE);
        sv.setClipToPadding(false);
        setContentView(sv);
        buildLoginForm();
        wireLoginFocus();
    }

    private void buildLoginOptions(LinearLayout root) {
        loginModes = TvUi.row(this);
        loginModes.setTag("account-login-modes");
        // 短信验证码登录已下线（上游对这个客户端一律拒绝），页面只保留扫码。
        qrMode = true;
        // 表单还在（藏着），焦点链要靠它兜住，所以造一个不挂到布局上的占位按钮。
        smsModeBtn = TvUi.tab(this, "验证码登录", false, () -> { });
        smsModeBtn.setTag("account-mode-sms");
        qrModeBtn = TvUi.tab(this, "扫码登录", true, () -> selectLoginMode(true));
        qrModeBtn.setTag("account-mode-qr");
        qrModeBtn.setBackground(loginModeBackground());
        loginModes.addView(qrModeBtn, new LinearLayout.LayoutParams(dp(160), dp(compactLogin ? 38 : 42)));
        LinearLayout.LayoutParams modes = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        modes.setMargins(0, dp(compactLogin ? 2 : 4), 0, dp(compactLogin ? 8 : 10));
        root.addView(loginModes, modes);
    }

    private void buildQrPanel(LinearLayout root) {
        qrPanel = TvUi.column(this);
        qrPanel.setTag("account-qr-panel");
        qrPanel.setVisibility(View.GONE);
        LinearLayout content = TvUi.row(this);
        content.setGravity(Gravity.TOP);

        FrameLayout imageBox = new FrameLayout(this);
        imageBox.setBackground(TvFocus.round(this, 12, Color.WHITE, 0, 0));
        imageBox.setPadding(dp(16), dp(16), dp(16), dp(16));
        qrImage = new ImageView(this);
        qrImage.setTag("account-qr-image");
        qrImage.setScaleType(ImageView.ScaleType.FIT_CENTER);
        qrImage.setContentDescription("红果短剧 App 扫码登录二维码");
        qrImage.setVisibility(View.INVISIBLE);
        imageBox.addView(qrImage, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        qrPlaceholder = TvUi.text(this, "点击刷新二维码\n用红果短剧 App 扫描", 15, 0xFF4A4A4A);
        qrPlaceholder.setGravity(Gravity.CENTER);
        qrPlaceholder.setTag("account-qr-placeholder");
        imageBox.addView(qrPlaceholder, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        content.addView(imageBox, new LinearLayout.LayoutParams(dp(244), dp(244)));

        LinearLayout description = TvUi.column(this);
        description.setPadding(dp(28), dp(6), 0, 0);
        description.addView(TvUi.heading(this, "手机扫码，电视接着看", 22));
        TextView steps = TvUi.text(this, "1. 手机打开红果短剧 App\n2. 进入「我的」，打开右上角菜单\n3. 在工具中点「扫一扫」，扫描左侧二维码\n4. 在手机上确认登录", 15, TvUi.DIM);
        steps.setLineSpacing(dp(5), 1);
        steps.setPadding(0, dp(14), 0, dp(12));
        description.addView(steps);
        qrStatusView = TvUi.text(this, "点击刷新二维码开始登录", 15, TvUi.TEXT);
        qrStatusView.setTag("account-qr-status");
        qrStatusView.setMinLines(2);
        description.addView(qrStatusView);
        qrExpiryView = TvUi.text(this, "", 12, TvUi.DIM);
        qrExpiryView.setTag("account-qr-expiry");
        qrExpiryView.setPadding(0, dp(3), 0, dp(8));
        description.addView(qrExpiryView);

        LinearLayout actions = TvUi.row(this);
        qrRefreshBtn = TvUi.button(this, "刷新二维码", true, this::startQrLogin);
        qrRefreshBtn.setTag("account-qr-refresh");
        qrCancelBtn = TvUi.button(this, "取消扫码", false, this::cancelQrFromUi);
        qrCancelBtn.setTag("account-qr-cancel");
        actions.addView(qrRefreshBtn, new LinearLayout.LayoutParams(dp(142), dp(42)));
        LinearLayout.LayoutParams cancel = new LinearLayout.LayoutParams(dp(132), dp(42));
        cancel.setMargins(dp(12), 0, 0, 0);
        actions.addView(qrCancelBtn, cancel);
        description.addView(actions);
        content.addView(description, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        qrPanel.addView(content);
        TextView hint = TvUi.text(this, "登录后同步手机收藏与观看进度。", 12, TvUi.DIM);
        hint.setPadding(0, dp(16), 0, 0);
        qrPanel.addView(hint);
        root.addView(qrPanel);
    }

    private void selectLoginMode(boolean scan) {
        if (Account.load(this).loggedIn()) return;
        if (!scan) {
            // 短信验证码登录已下线：不再切到表单，给一句说明即可。
            setStatus("短信验证码登录已下线，请用扫码登录。");
            return;
        }
        if (qrMode != scan) invalidateSmsAttempt();
        qrMode = scan;
        clearKeypad();
        if (!scan) stopQrLogin();
        qrModeBtn.setSelected(scan);
        qrModeBtn.setTextColor(scan ? TvUi.ACCENT : TvUi.DIM);
        loginForm.setVisibility(scan ? View.GONE : View.VISIBLE);
        mobileInput.setFocusable(!scan);
        codeInput.setFocusable(!scan);
        qrPanel.setVisibility(scan ? View.VISIBLE : View.GONE);
        wireLoginFocus();
        if (scan) {
            qrRefreshBtn.requestFocus();
            if (foreground && qrShared == null) startQrLogin();
        } else smsModeBtn.requestFocus();
        refreshSmsButtons();
    }

    private void wireLoginFocus() {
        if (smsModeBtn == null || mobileInput == null) return;
        smsModeBtn.setNextFocusRightId(qrModeBtn.getId());
        qrModeBtn.setNextFocusLeftId(smsModeBtn.getId());
        smsModeBtn.setNextFocusUpId(accountBack.getId());
        qrModeBtn.setNextFocusUpId(accountBack.getId());
        accountBack.setNextFocusDownId(qrMode ? qrModeBtn.getId() : smsModeBtn.getId());
        smsModeBtn.setNextFocusDownId(qrMode ? qrRefreshBtn.getId() : mobileInput.getId());
        qrModeBtn.setNextFocusDownId(qrMode ? qrCancelBtn.getId() : mobileInput.getId());
        qrRefreshBtn.setNextFocusUpId(qrModeBtn.getId());
        qrCancelBtn.setNextFocusUpId(qrModeBtn.getId());
        qrRefreshBtn.setNextFocusRightId(qrCancelBtn.getId());
        qrCancelBtn.setNextFocusLeftId(qrRefreshBtn.getId());
        mobileInput.setNextFocusUpId(smsModeBtn.getId());
        mobileInput.setNextFocusDownId(sendCodeBtn.isEnabled() ? sendCodeBtn.getId() : codeInput.getId());
        mobileInput.setNextFocusLeftId(mobileInput.getId());
        codeInput.setNextFocusUpId(sendCodeBtn.isEnabled() ? sendCodeBtn.getId() : mobileInput.getId());
        codeInput.setNextFocusDownId(loginBtn.getId());
        codeInput.setNextFocusLeftId(codeInput.getId());
        sendCodeBtn.setNextFocusUpId(mobileInput.getId());
        sendCodeBtn.setNextFocusDownId(codeInput.getId());
        sendCodeBtn.setNextFocusLeftId(sendCodeBtn.getId());
        loginBtn.setNextFocusUpId(codeInput.getId());
        loginBtn.setNextFocusDownId(openKeypadBtn.getId());
        loginBtn.setNextFocusLeftId(loginBtn.getId());
        openKeypadBtn.setNextFocusUpId(loginBtn.getId());
        openKeypadBtn.setNextFocusDownId(importAccountBtn.getId());
        importAccountBtn.setNextFocusUpId(openKeypadBtn.getId());
        importAccountBtn.setNextFocusDownId(importAccountBtn.getId());
        loginForm.post(this::wireKeypadFocus);
    }

    private android.graphics.drawable.StateListDrawable loginModeBackground() {
        android.graphics.drawable.StateListDrawable bg = new android.graphics.drawable.StateListDrawable();
        bg.addState(new int[]{android.R.attr.state_focused}, TvFocus.round(this, 10, TvFocus.FOCUSED, TvFocus.ACCENT, 2));
        bg.addState(new int[]{android.R.attr.state_selected}, TvFocus.round(this, 10, 0xFF243447, 0, 0));
        bg.addState(new int[]{}, TvFocus.round(this, 10, 0, 0, 0));
        return bg;
    }

    private void startQrLogin() {
        if (!foreground || !qrMode || isDestroyed() || Account.load(this).loggedIn()) return;
        closeQrSession();
        qrStatus = "loading";
        qrStatusView.setText("正在生成二维码…");
        qrPlaceholder.setText("正在生成二维码…");
        qrExpiryView.setText("");
        final long generation = ++qrSharedGeneration;
        qrLog("start generation=" + generation);
        qrShared = new QrLoginManager(account, state -> {
            qrSharedState = state;
            AccountActivity owner = qrOwner == null ? null : qrOwner.get();
            if (owner == null) return;
            owner.runOnUiThread(() -> {
                if (!owner.isDestroyed() && owner.qrMode && generation == qrSharedGeneration)
                    owner.renderQrState(state);
            });
        });
        qrShared.start();
    }

    /** 回到前台/重建后：有旧会话就把同一张码接着画，没有才生成新的。 */
    private void restoreQrSession() {
        if (!qrMode || isDestroyed() || Account.load(this).loggedIn()) return;
        qrLog("restore shared=" + (qrShared != null));
        if (qrShared != null && qrSharedState != null && !isQrTerminal(qrSharedState.status)) {
            renderQrState(qrSharedState);
            return;
        }
        if (qrShared == null) startQrLogin();
    }

    private void renderQrState(QrLoginManager.State state) {
        if (!qrMode || isDestroyed()) return;
        qrAttemptId = state.id;
        boolean wasVerifying = "verifying".equals(qrStatus);
        qrStatus = state.status;
        qrLog("render");
        qrStatusView.setText(state.message);
        qrExpiresAt = state.expiresAt;
        qrExpiryView.removeCallbacks(qrExpiryTick);
        if ("confirmed".equals(state.status)) {
            setStatus("扫码登录成功，已连接手机收藏和历史");
            stopQrLogin();
            refresh();
            library.sync(true);
            return;
        }
        if ("verifying".equals(state.status)) {
            clearQrImage();
            qrPlaceholder.setText("手机已确认");
            qrExpiryView.setText("");
        } else if (state.terminal()) {
            clearQrImage();
            if ("expired".equals(state.status)) qrPlaceholder.setText("二维码已过期");
            else if ("cancelled".equals(state.status)) qrPlaceholder.setText("已取消扫码登录");
            else qrPlaceholder.setText(wasVerifying ? "电视未完成登录" : "二维码暂时不可用");
            qrExpiryView.setText("expired".equals(state.status) ? "请刷新二维码后重试" : "");
        } else if (state.imageBytes != null && !showQrImage(state.imageBytes)) {
            stopQrLogin();
            qrStatus = "failed";
            qrStatusView.setText("二维码图片暂时无法显示，请刷新重试");
            qrPlaceholder.setText("二维码暂时不可用");
        }
        if (!isQrTerminal(qrStatus) && qrExpiresAt > 0) qrExpiryTick.run();
    }

    private boolean showQrImage(byte[] image) {
        if (image.length == 0 || image.length > 512 * 1024) return false;
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(image, 0, image.length, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || bounds.outWidth > 2048 || bounds.outHeight > 2048) return false;
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inPreferredConfig = Bitmap.Config.ARGB_8888;
        Bitmap bitmap = BitmapFactory.decodeByteArray(image, 0, image.length, options);
        if (bitmap == null) return false;
        qrImage.setImageBitmap(bitmap);
        qrImage.setVisibility(View.VISIBLE);
        qrPlaceholder.setVisibility(View.GONE);
        return true;
    }

    private void clearQrImage() {
        if (qrImage != null) {
            qrImage.setImageDrawable(null);
            qrImage.setVisibility(View.INVISIBLE);
        }
        if (qrPlaceholder != null) qrPlaceholder.setVisibility(View.VISIBLE);
    }

    private void stopQrLogin() {
        closeQrSession();
        if (qrExpiryView != null) qrExpiryView.removeCallbacks(qrExpiryTick);
        qrAttemptId = "";
        qrExpiresAt = 0;
        clearQrImage();
    }

    /** DEBUG：把二维码会话的关键事件写到文件，方便定位「扫码后被换码」。 */
    private void qrLog(String event) {
        if (!cn.hongguo.tv.BuildConfig.DEBUG) return;
        try (java.io.FileWriter writer = new java.io.FileWriter(
                new java.io.File(getExternalFilesDir(null), "tv-qr.log"), true)) {
            writer.write(System.currentTimeMillis() + " " + event
                    + " status=" + qrStatus
                    + " id=" + (qrAttemptId.isEmpty() ? "-" : qrAttemptId.substring(0, Math.min(8, qrAttemptId.length())))
                    + "\n");
        } catch (Exception ignored) {
        }
    }

    /** 真正结束会话：用户刷新/取消、过期、登录成功、页面被关掉时用。 */
    private void closeQrSession() {
        qrSharedGeneration++;
        QrLoginManager previous = qrShared;
        qrLog("close");
        qrShared = null;
        qrSharedState = null;
        if (previous != null) { previous.cancel(); previous.close(); }
    }

    private void cancelQrFromUi() {
        stopQrLogin();
        qrStatus = "cancelled";
        qrStatusView.setText("已取消扫码登录，刷新二维码即可重试");
        qrPlaceholder.setText("已取消扫码登录");
        qrExpiryView.setText("");
        qrRefreshBtn.requestFocus();
    }

    private static boolean isQrTerminal(String status) {
        return "confirmed".equals(status) || "expired".equals(status) || "cancelled".equals(status) || "failed".equals(status);
    }

    /** 表单右侧的数字盘。 */
    private LinearLayout keypadHost;

    /** 小屏兜底滚动区；数字盘与表单共享真实布局空间。 */
    private ScrollView pageSv;

    /** 键盘是否正在显示。 */
    private boolean keypadShown;
    private boolean keypadClosing;

    /**
     * 显示键盘。
     *
     * @param target 0=手机号 1=验证码；<0 表示只显示、不切换目标
     */
    private void showKeypad(int target) {
        if (keypadClosing) return;
        if (Account.load(this).loggedIn() || loginForm.getVisibility() != View.VISIBLE) {
            clearKeypad();
            return;
        }
        if (target >= 0) {
            selectKeypadTarget(target);
        }
        if (keypadShown) {
            return;
        }
        keypadShown = true;
        keypadHost.animate().cancel();
        keypadHost.setVisibility(View.VISIBLE);
        loginForm.post(this::wireKeypadFocus);
    }

    /** Hide deterministically; focusing an EditText here would immediately reopen the keypad. */
    private void hideKeypad() {
        boolean hadFocus = keypadHost.hasFocus();
        clearKeypad();
        if (!hadFocus) return;
        if (Account.load(this).loggedIn()) focusAccountAction();
        else if (loginBtn != null && loginBtn.isShown()) loginBtn.requestFocus();
        else if (accountBack != null) accountBack.requestFocus();
    }

    private void clearKeypad() {
        keypadClosing = true;
        keypadShown = false;
        if (keypadHost != null) {
            keypadHost.animate().cancel();
            keypadHost.clearFocus();
            keypadHost.setVisibility(View.GONE);
            keypadHost.setTranslationY(0);
        }
        if (pageSv != null) pageSv.setPadding(0, 0, 0, 0);
        keypadClosing = false;
    }

    private void focusAccountAction() {
        View action = lists == null ? null : lists.findViewWithTag("account-history");
        if (action != null && action.isShown()) action.requestFocus();
        else if (accountBack != null) accountBack.requestFocus();
    }

    private void buildLoginForm() {
        loginFields = TvUi.column(this);
        loginForm.addView(loginFields, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams keypadLayout = new LinearLayout.LayoutParams(dp(324), ViewGroup.LayoutParams.WRAP_CONTENT);
        keypadLayout.setMargins(dp(28), 0, 0, 0);
        loginForm.addView(keypadHost, keypadLayout);
        loginForm.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob) -> wireKeypadFocus());
        addInputLabel("手机号");
        // 手机号行
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        mobileInput = new EditText(this);
        mobileInput.setId(View.generateViewId());
        mobileInput.setHint("手机号");
        mobileInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        mobileInput.setSingleLine(true);
        mobileInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        mobileInput.setImeOptions(EditorInfo.IME_ACTION_NEXT);
        styleLoginInput(mobileInput);
        mobileInput.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence value, int start, int count, int after) { }
            public void afterTextChanged(android.text.Editable value) { }
            public void onTextChanged(CharSequence value, int start, int before, int count) {
                smsAttempt.changeNumber(value.toString().trim());
                smsBusy = false;
                refreshSmsButtons();
            }
        });
        // 不弹系统输入法：改用下面的内置数字面板。
        //
        // 为什么必须自己画：电视/盒子的系统输入法要么根本没有，要么是
        // 遥控器逐字符在九宫格里挪（输 11 位手机号要按几十下），要么是
        // 厂商定制的残缺键盘。电视上的通行做法就是 App 自己给数字面板。
        disableSoftKeyboard(mobileInput);
        // 焦点/点击进入手机号框 → 自动弹出键盘
        mobileInput.setOnFocusChangeListener((v, has) -> {
            if (has) {
                showKeypad(0);
            }
        });
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(0, dp(48), 1f);
        row.addView(mobileInput, mlp);
        loginFields.addView(row);

        sendCodeBtn = formAction("获取验证码", this::doSendCode, false);
        loginFields.addView(sendCodeBtn, formRowLayout(42, 6));
        addInputLabel("验证码");

        // 验证码行
        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams r2lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        r2lp.setMargins(0, dp(10), 0, 0);
        row2.setLayoutParams(r2lp);

        codeInput = new EditText(this);
        codeInput.setId(View.generateViewId());
        codeInput.setHint("验证码");
        codeInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        codeInput.setSingleLine(true);
        codeInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        codeInput.setImeOptions(EditorInfo.IME_ACTION_DONE);
        styleLoginInput(codeInput);
        disableSoftKeyboard(codeInput);
        codeInput.setOnFocusChangeListener((v, has) -> {
            if (has) {
                showKeypad(1);
            }
        });
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        row2.addView(codeInput, clp);
        loginFields.addView(row2);
        loginBtn = formAction("登录", this::doLogin, true);
        loginFields.addView(loginBtn, formRowLayout(44, 8));

        // 内置数字面板：右侧三列数字盘。
        buildKeypad();

        TextView hint = new TextView(this);
        hint.setText("上下切换步骤，向右进入数字盘；按返回收起。");
        hint.setTextColor(0xFF7A7A7A);
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        hint.setPadding(dp(2), dp(8), 0, 0);
        loginFields.addView(hint);

        // 手动打开键盘的入口。
        //
        // 键盘默认隐藏，输入时在表单右侧展开。
        // 聚焦输入框会自动弹出，但电视上用户可能用方向键跳到别处再想回来，
        // 给一个显式按钮最稳。
        Button openKeypad = formAction("打开数字键盘", () -> {showKeypad(keypadTarget); focusKeypad();}, false);
        openKeypadBtn = openKeypad;
        openKeypad.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        LinearLayout.LayoutParams okp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        okp.setMargins(0, dp(10), 0, 0);
        okp.height=dp(32);
        loginFields.addView(openKeypad, okp);

        // 备用登录方式：从电脑版导入。
        //
        // 「从电脑版导入登录」保留为**可选的旁路**（不是必需）：
        // 验证码登录本身已经能用，但有些账号会要求 2046 身份验证，
        // 那条链路 TV 端还没实现，导入电脑版已登录的会话可以绕过去。
        Button importBtn = formAction("导入旧版账号备份（可选）", this::showImportDialog, false);
        importAccountBtn = importBtn;
        importBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        LinearLayout.LayoutParams ibp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ibp.setMargins(0, dp(6), 0, 0);
        ibp.height=dp(32);
        loginFields.addView(importBtn, ibp);
    }

    private Button openKeypadBtn;
    private Button importAccountBtn;

    private void addInputLabel(String label) {
        TextView view = TvUi.text(this, label, 12, TvUi.DIM);
        view.setPadding(dp(2), dp(6), 0, dp(5));
        loginFields.addView(view);
    }

    private void styleLoginInput(EditText input) {
        input.setTextColor(TvUi.TEXT);
        input.setHintTextColor(TvUi.DIM);
        input.setPadding(dp(14), 0, dp(14), 0);
        input.setCursorVisible(false);
        input.setBackground(TvFocus.stateBg(this, 10, TvUi.SURFACE, TvFocus.FOCUSED, 0xFF324259, TvFocus.ACCENT));
    }

    private Button formAction(String text, Runnable action, boolean primary) {
        Button button = new Button(this);
        button.setId(View.generateViewId());
        button.setText(text);
        button.setTextSize(14);
        button.setTextColor(TvUi.TEXT);
        button.setAllCaps(false);
        button.setPadding(dp(14), 0, dp(14), 0);
        button.setMinHeight(0);
        button.setMinimumHeight(0);
        button.setBackground(TvFocus.stateBg(this, 10, primary ? 0xFF304159 : TvUi.SURFACE,
                TvFocus.FOCUSED, 0xFF324259, TvFocus.ACCENT));
        button.setOnClickListener(v -> action.run());
        return button;
    }

    private LinearLayout.LayoutParams formRowLayout(int height, int marginTop) {
        LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(height));
        layout.setMargins(0, dp(marginTop), 0, 0);
        return layout;
    }

    /**
     * 导入电脑版登录态。
     *
     * 电脑版把会话存在
     *   %APPDATA%\cn.guoban.desktop-companion\desktop-account.json
     * 里，字段是 cookie / uid / user_name / mobile。这里让用户把那个文件
     * 的内容整段粘进来（电视上打字不方便，但只需要粘一次）。
     */
    private void showImportDialog() {
        final EditText input = new EditText(this);
        input.setHint("粘贴已有的旧版账号备份（JSON）");
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        input.setMinLines(4);
        input.setGravity(Gravity.TOP | Gravity.START);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);

        new android.app.AlertDialog.Builder(this)
                .setTitle("导入旧版账号备份")
                .setMessage("仅适用于有旧版账号备份的用户。新版 PC 的登录信息由 Windows 加密保存，电视端可直接通过手机号登录同一账号。")
                .setView(input)
                .setPositiveButton("导入", (d, w) -> doImport(input.getText().toString()))
                .setNegativeButton("取消", null)
                .show();
    }

    private void doImport(String text) {
        String raw = text == null ? "" : text.trim();
        if (raw.isEmpty()) {
            setStatus("没有内容");
            return;
        }
        // 手机版「从电脑导入」给的是一串压缩码（HGV1）；旧版备份才是 JSON。两种都认。
        if (!raw.startsWith("{")) {
            try {
                cn.hongguo.tv.account.LoginCode.Session session =
                        cn.hongguo.tv.account.LoginCode.parse(raw);
                if (!session.usable()) {
                    setStatus("导入失败：这串码里没有登录态");
                    return;
                }
                Account.save(this, session.cookie, session.token, session.uid, session.name, "");
                setStatus("导入成功");
                refresh();
                library.sync(true);
                return;
            } catch (Throwable ignored) {
                // 落到下面按 JSON 再试一次。
            }
        }
        try {
            JSONObject j = new JSONObject(raw);
            String cookie = j.optString("cookie", "");
            if (cookie.isEmpty()) {
                setStatus("内容里没有 cookie，请确认复制的是桌面版账号文件");
                return;
            }
            String uid = j.optString("uid", "");
            String name = j.optString("user_name", "");
            String mobile = j.optString("mobile", "");
            Account.save(this, cookie, "", uid, name, mobile);
            setStatus("导入成功");
            refresh();
            library.sync(true);
        } catch (Throwable e) {
            setStatus("导入失败：格式不对（应是以 { 开头的 JSON 或电脑导出的登录码）");
        }
    }

    // ------------------------------------------------------------ 缓存

    /** 后台读缓存占用，更新顶栏按钮文字。 */
    private void updateCacheLabel() {
        final Button button = cacheButton;
        if (button == null) return;
        new Thread(() -> {
            final long bytes = TvCacheJanitor.usedBytes(this);
            runOnUiThread(() -> {
                if (button != cacheButton || isFinishing() || isDestroyed()) return;
                button.setText(bytes > 0 ? "清理缓存 " + TvCacheJanitor.format(bytes) : "清理缓存");
            });
        }, "tv-cache-size").start();
    }

    private void confirmClearCache() {
        final long before = TvCacheJanitor.usedBytes(this);
        new android.app.AlertDialog.Builder(this)
                .setTitle("清理缓存")
                .setMessage("当前缓存 " + TvCacheJanitor.format(before)
                        + "。\n清理只删播放缓存和片库快照，不影响观看记录、追剧和预约；重新播放会重新缓存。")
                .setPositiveButton("清理", (dialog, which) -> clearCacheNow())
                .setNegativeButton("取消", null)
                .show();
    }

    private void clearCacheNow() {
        new Thread(() -> {
            final long freed = TvCacheJanitor.clearAll(this);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                setStatus("已清理缓存 " + TvCacheJanitor.format(freed));
                updateCacheLabel();
            });
        }, "tv-cache-clear").start();
    }

    private void refresh() {
        Account a = Account.load(this);
        View focus = getCurrentFocus();
        boolean moveFocus = a.loggedIn() && (!loggedInUi || isInside(focus, loginForm)
                || isInside(focus, keypadHost) || isInside(focus, qrPanel) || isInside(focus, loginModes));
        loggedInUi = a.loggedIn();
        accountCard.removeAllViews();
        if (a.loggedIn()) {
            stopQrLogin();
            loginModes.setVisibility(View.GONE);
            qrPanel.setVisibility(View.GONE);
            loginForm.setVisibility(View.GONE);
            mobileInput.setFocusable(false);
            codeInput.setFocusable(false);
            mobileInput.clearFocus();
            codeInput.clearFocus();
            clearKeypad();
            codeInput.setText("");
            accountCard.addView(loggedInCard(a));
            loadLists();
            if (moveFocus) lists.post(() -> { if (!isDestroyed() && loggedInUi) focusAccountAction(); });
        } else {
            loginModes.setVisibility(View.VISIBLE);
            mobileInput.setFocusable(!qrMode);
            mobileInput.setFocusableInTouchMode(true);
            codeInput.setFocusable(!qrMode);
            codeInput.setFocusableInTouchMode(true);
            loginForm.setVisibility(qrMode ? View.GONE : View.VISIBLE);
            qrPanel.setVisibility(qrMode ? View.VISIBLE : View.GONE);
            wireLoginFocus();
            // 未登录不显示账号卡：一屏要放下表单 + 内置数字键盘，
            // 「未登录」这三个字不值得占掉一整行。
            lists.removeAllViews();
        }
    }

    private View anonymousCard() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        // 未登录卡片就是个「你是谁」的提示，不值得占高度：
        // 整块隐藏，把纵向空间全部让给输入表单 + 内置数字键盘。
        // 未登录时顶栏已经写着「账号」，用户不会分不清状态。
        box.setVisibility(View.GONE);
        return box;
    }

    private View loggedInCard(Account a) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setPadding(0, dp(6), 0, dp(6));

        String n = a.displayName();
        box.addView(avatarBubble(n.isEmpty() ? "我" : n.substring(0, 1)));

        LinearLayout text = new LinearLayout(this);
        text.setOrientation(LinearLayout.VERTICAL);
        text.setPadding(dp(12), 0, 0, 0);

        TextView name = new TextView(this);
        name.setText(n);
        name.setTextColor(Color.WHITE);
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        text.addView(name);

        String m = Account.maskMobile(a.mobile);
        if (!m.isEmpty()) {
            TextView sub = new TextView(this);
            sub.setText(m);
            sub.setTextColor(0xFF8A8A8A);
            sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            text.addView(sub);
        }
        box.addView(text);

        LinearLayout spacer = new LinearLayout(this);
        box.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        Button logout = new Button(this);
        logout.setTag("account-logout");
        logout.setId(View.generateViewId());
        logout.setFocusableInTouchMode(true);
        logout.setText("退出登录");
        logout.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        logout.setAllCaps(false);
        logout.setOnClickListener(v -> doLogout());
        box.addView(logout);
        return box;
    }

    /** 禁止 EditText 弹出系统输入法（电视上用内置面板代替）。 */
    private void disableSoftKeyboard(EditText e) {
        try {
            e.setShowSoftInputOnFocus(false);
        } catch (Throwable ignored) {
            // 低版本没有这个方法，靠 setInputType 兜底
        }
        // 按确定进入数字盘；仅用方向键经过输入框时保留输入框焦点。
        // 数字盘获得焦点后，dispatchKeyEvent 仍将实体数字键送到当前输入目标。
        e.setOnClickListener(v -> {
            if (e == mobileInput) {
                showKeypad(0);
            } else if (e == codeInput) {
                showKeypad(1);
            }
            focusKeypad();
        });
    }

    /** 当前内置键盘输入到哪个框：0=手机号 1=验证码。 */
    private int keypadTarget;

    /** 内置数字键（按遥控器方向键移动）。 */
    private final java.util.List<TextView> keypadKeys = new java.util.ArrayList<>();
    private final java.util.List<java.util.List<View>> keypadGrid = new java.util.ArrayList<>();
    private TextView keypadTargetLabel;

    /**
     * 内置数字面板：0-9 + 删除 + 清空。
     *
     * 布局 3 列，方向键左右在键之间移动、上下跨行；面板上方两个按钮把
     * 输入目标切到「手机号 / 验证码」。这是电视端输入数字的通行做法：
     * 系统输入法在盒子上基本不可用。
     */
    private void buildKeypad() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        keypadTargetLabel = TvUi.text(this, "正在输入：手机号", 13, TvUi.DIM);
        keypadTargetLabel.setPadding(0, 0, 0, dp(8));
        box.addView(keypadTargetLabel);

        // 目标切换行
        LinearLayout tabs = new LinearLayout(this);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        tabs.setGravity(Gravity.CENTER_VERTICAL);
        TextView tm = keypadTargetBtn("手机号", 0);
        TextView tc = keypadTargetBtn("验证码", 1);
        tabs.addView(tm, keypadTabLp());
        tabs.addView(tc, keypadTabLp());
        keypadTargetBtns[0] = tm;
        keypadTargetBtns[1] = tc;

        // 收起键盘：放在切换按钮同一行的最右。
        // 电视上没有「返回键收起输入法」这种约定（我们用的是自绘面板），
        // 必须给一个明确的关闭入口，否则键盘只能靠离开输入框才消失。
        TextView close = new TextView(this);
        close.setId(View.generateViewId());
        close.setText("收起");
        close.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        close.setTextColor(0xFFCFCFCF);
        close.setGravity(Gravity.CENTER);
        close.setFocusable(true);
        close.setClickable(true);
        close.setBackground(TvFocus.stateBg(this, 8,
                TvUi.SURFACE, TvFocus.FOCUSED, 0xFF324259, TvFocus.ACCENT));
        close.setOnClickListener(v -> hideKeypad());
        LinearLayout.LayoutParams clp2 = new LinearLayout.LayoutParams(0, dp(36), 1f);
        clp2.setMargins(0, 0, 0, dp(6));
        tabs.addView(close, clp2);
        keypadClose = close;

        box.addView(tabs);

        // 常见的电话数字盘顺序；左侧表单与右侧数字盘同时完整可见。
        String[][] rows = {
                {"1", "2", "3"},
                {"4", "5", "6"},
                {"7", "8", "9"},
                {"清空", "0", "删除"},
                {"完成输入"},
        };
        final java.util.List<java.util.List<View>> grid = keypadGrid;
        for (String[] r : rows) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            final java.util.List<View> cells = new java.util.ArrayList<>();
            for (String label : r) {
                TextView k = keypadKey(label);
                row.addView(k, keypadKeyLp());
                keypadKeys.add(k);
                cells.add(k);
            }
            box.addView(row);
            grid.add(cells);
        }
        // 显式焦点图：方向键在键盘内按列网格走（最后一行短，用 min 兜住）
        for (int r = 0; r < grid.size(); r++) {
            for (int c = 0; c < grid.get(r).size(); c++) {
                View v = grid.get(r).get(c);
                View left = grid.get(r).get(Math.max(0, c - 1));
                View right = grid.get(r).get(Math.min(grid.get(r).size() - 1, c + 1));
                View up = r > 0
                        ? grid.get(r - 1).get(Math.min(c, grid.get(r - 1).size() - 1))
                        : tm;
                View down = r + 1 < grid.size()
                        ? grid.get(r + 1).get(Math.min(c, grid.get(r + 1).size() - 1))
                        : null;
                TvFocus.ensureId(v, 0x7F100000 + r * 10 + c);
                v.setNextFocusLeftId(left.getId());
                v.setNextFocusRightId(right.getId());
                v.setNextFocusUpId(up.getId());
                v.setNextFocusDownId(down == null ? v.getId() : down.getId());
            }
        }
        // 目标切换按钮：向上回到输入框，向下进键盘第一行
        TvFocus.ensureId(tm, 0x7F0FF001);
        TvFocus.ensureId(tc, 0x7F0FF002);
        tm.setNextFocusRightId(tc.getId());
        tc.setNextFocusRightId(close.getId());
        tc.setNextFocusLeftId(tm.getId());
        close.setNextFocusLeftId(tc.getId());
        close.setNextFocusRightId(close.getId());
        tm.setNextFocusDownId(grid.get(0).get(0).getId());
        tc.setNextFocusDownId(grid.get(0).get(2).getId());
        close.setNextFocusDownId(grid.get(0).get(2).getId());
        tm.setNextFocusUpId(qrModeBtn.getId());
        tc.setNextFocusUpId(qrModeBtn.getId());
        close.setNextFocusUpId(qrModeBtn.getId());

        keypadHost.addView(box);
        selectKeypadTarget(0);
    }
    private final TextView[] keypadTargetBtns = new TextView[2];

    /** 键盘上的「收起」按钮。 */
    private TextView keypadClose;

    private TextView keypadTargetBtn(String text, final int idx) {
        TextView t = new TextView(this);
        t.setId(View.generateViewId());
        t.setText(text);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        t.setGravity(Gravity.CENTER);
        t.setFocusable(true);
        t.setClickable(true);
        t.setOnClickListener(v -> {selectKeypadTarget(idx); focusKeypad();});
        return t;
    }

    private LinearLayout.LayoutParams keypadTabLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(36), 1f);
        lp.setMargins(0, 0, dp(8), dp(6));
        return lp;
    }

    private TextView keypadKey(String label) {
        TextView t = new TextView(this);
        t.setId(View.generateViewId());
        t.setText(label);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        t.setTextColor(Color.WHITE);
        t.setGravity(Gravity.CENTER);
        t.setFocusable(true);
        t.setClickable(true);
        t.setBackground(TvFocus.stateBg(this, 8,
                0xFF202F44, TvFocus.FOCUSED, 0xFF324259, TvFocus.ACCENT));
        t.setOnFocusChangeListener((v, has) -> v.setElevation(has ? dp(6) : 0));
        t.setOnClickListener(v -> onKeypadKey(label));
        return t;
    }

    private LinearLayout.LayoutParams keypadKeyLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(compactLogin ? 42 : 46), 1f);
        lp.setMargins(0, 0, dp(6), dp(5));
        return lp;
    }

    private void selectKeypadTarget(int idx) {
        keypadTarget = idx;
        if (keypadTargetLabel != null) keypadTargetLabel.setText(idx == 0 ? "正在输入：手机号" : "正在输入：验证码");
        for (int i = 0; i < keypadTargetBtns.length; i++) {
            if (keypadTargetBtns[i] == null) {
                continue;
            }
            boolean on = i == idx;
            keypadTargetBtns[i].setTextColor(on ? TvUi.TEXT : TvUi.DIM);
            keypadTargetBtns[i].setBackground(TvFocus.stateBg(this, 8,
                    on ? 0xFF243447 : 0x00000000,
                    TvFocus.FOCUSED,
                    0x00000000,
                    TvFocus.ACCENT));
        }
        // 只更新高亮，不主动 requestFocus。
        //
        // 早先这里会 requestFocus 到对应输入框，而输入框的 onFocusChange
        // 又会调 showKeypad(0/1) —— 形成「选目标 → 请求焦点 → 触发聚焦 →
        // 再选目标」的递归，键盘会在显示/隐藏之间抖动。
        // 焦点由用户自己用方向键或点击控制，这里只负责高亮与 keypadTarget。
    }

    /** 把焦点送进键盘（点输入框时调用，避免焦点停在不可编辑的框上）。 */
    private void focusKeypad() {
        if (!keypadKeys.isEmpty()) {
            keypadKeys.get(0).requestFocus();
        }
    }

    /** Cross-column links follow the positions actually laid out on the screen. */
    private void wireKeypadFocus() {
        if (keypadGrid.isEmpty() || openKeypadBtn == null || !keypadShown) return;
        java.util.List<View> fields = new java.util.ArrayList<>();
        for (View field : java.util.Arrays.asList(mobileInput, sendCodeBtn, codeInput, loginBtn, openKeypadBtn, importAccountBtn)) {
            if (field.isShown() && field.isEnabled()) fields.add(field);
        }
        java.util.List<View> edge = new java.util.ArrayList<>();
        edge.add(keypadTargetBtns[0]);
        for (java.util.List<View> row : keypadGrid) edge.add(row.get(0));
        for (View field : fields) field.setNextFocusRightId(nearestVertical(field, edge).getId());
        for (View key : edge) key.setNextFocusLeftId(nearestVertical(key, fields).getId());
        java.util.List<View> tabs = java.util.Arrays.asList(keypadTargetBtns[0], keypadTargetBtns[1], keypadClose);
        for (int column=0; column<keypadGrid.get(0).size(); column++) {
            keypadGrid.get(0).get(column).setNextFocusUpId(tabs.get(column).getId());
            tabs.get(column).setNextFocusDownId(keypadGrid.get(0).get(column).getId());
        }
    }

    private View nearestVertical(View source, java.util.List<View> candidates) {
        int[] origin = new int[2];
        source.getLocationOnScreen(origin);
        int y = origin[1] + source.getHeight()/2;
        View nearest = candidates.get(0);
        int best = Integer.MAX_VALUE;
        for (View candidate : candidates) {
            int[] location = new int[2];
            candidate.getLocationOnScreen(location);
            int distance = Math.abs(location[1]+candidate.getHeight()/2-y);
            if (distance < best) {nearest=candidate;best=distance;}
        }
        return nearest;
    }

    private void onKeypadKey(String label) {
        if (Account.load(this).loggedIn() || !loginForm.isShown()) { clearKeypad(); return; }
        EditText target = keypadTarget == 0 ? mobileInput : codeInput;
        if (target == null) {
            return;
        }
        String cur = target.getText().toString();
        if ("完成输入".equals(label) || "确定".equals(label)) {
            hideKeypad();
            (keypadTarget == 0 ? sendCodeBtn : loginBtn).requestFocus();
            return;
        }
        if ("删除".equals(label)) {
            if (!cur.isEmpty()) {
                target.setText(cur.substring(0, cur.length() - 1));
                target.setSelection(target.getText().length());
            }
            return;
        }
        if ("清空".equals(label)) {
            target.setText("");
            return;
        }
        // 手机号最多 11 位，验证码 8 位；到上限就不再追加
        int max = keypadTarget == 0 ? 11 : 8;
        if (cur.length() >= max) {
            setStatus(keypadTarget == 0 ? "手机号已满 11 位" : "验证码最多 8 位");
            return;
        }
        target.setText(cur + label);
        target.setSelection(target.getText().length());
    }

    private TextView avatarBubble(String ch) {
        TextView av = new TextView(this);
        av.setText(ch);
        av.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        av.setTextColor(Color.WHITE);
        av.setGravity(Gravity.CENTER);
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(TvFocus.ACCENT);
        av.setBackground(g);
        av.setLayoutParams(new LinearLayout.LayoutParams(dp(44), dp(44)));
        return av;
    }

    private void setStatus(String s) {
        Log.i(TAG, s);
        runOnUiThread(() -> statusView.setText(s));
    }

    // --------------------------------------------------------------- 登录

    private void doSendCode() {
        // 短信验证码登录已下线：发码接口和验证码登录接口都已从 AccountApi 删除。
        setStatus("短信验证码登录已下线，请用扫码登录。");
    }


    static String smsSendErrorMessage(JSONObject data, int errCode) {
        String shown = data == null ? "" : data.optString("description", "");
        // error_code=7 是客户端校验失败，不是频率限制。
        if (errCode == 7) {
            return "本机组件未通过服务端校验，暂时无法发送验证码（换号、重试都无效）。请先升级到最新版本。";
        }
        if (shown.isEmpty()) return "发送失败（错误码 " + errCode + "）";
        if (errCode == 1206) return "这个号码发送太频繁，请稍后再试（或换一个号码）";
        return shown;
    }

    private boolean smsAttemptCurrent(long request, String mobile, String identity) {
        return foreground && !qrMode && !isFinishing() && !isDestroyed()
                && smsAttempt.current(request, mobile)
                && identity.equals(Account.load(this).sessionIdentity());
    }

    private void invalidateSmsAttempt() {
        smsAttempt.invalidate();
        smsBusy = false;
        if (sendCodeBtn != null) sendCodeBtn.removeCallbacks(smsCountdown);
    }

    private void refreshSmsButtons() {
        if (sendCodeBtn == null || loginBtn == null) return;
        sendCodeBtn.removeCallbacks(smsCountdown);
        long seconds = Math.max(0L, (smsCooldownUntil - android.os.SystemClock.elapsedRealtime() + 999L) / 1000L);
        sendCodeBtn.setText(seconds == 0 ? "获取验证码" : seconds + "s");
        sendCodeBtn.setEnabled(!smsBusy && seconds == 0);
        loginBtn.setEnabled(!smsBusy);
        wireLoginFocus();
        if (foreground && !qrMode && seconds > 0) sendCodeBtn.postDelayed(smsCountdown, 1000L);
    }

    private void doLogin() {
        // 短信验证码登录已下线：不再提交登录请求。
        setStatus("短信验证码登录已下线，请用扫码登录。");
    }


    private void doLogout() {
        stopQrLogin();
        invalidateSmsAttempt();
        Account.clear(this);
        if(library!=null)library.sync(false);
        setStatus("已退出登录");
        refresh();
    }

    // ------------------------------------------------------------ 收藏/历史

    private void loadLists() {
        if(library==null||isDestroyed())return;
        View focused=getCurrentFocus();Object tag=focused==null?null:focused.getTag();
        boolean restore=isInside(focused,lists);
        int scrollY=pageSv.getScrollY();
        lists.removeAllViews();
        TextView summary=TvUi.text(this,"本机保存 "+library.store().count(library.owner())+" 部观看记录 · "+(library.syncing()?"正在同步":"联网后自动同步"),15,TvUi.DIM);
        summary.setPadding(0,dp(18),0,dp(14));lists.addView(summary);
        LinearLayout entries=TvUi.row(this);
        TextView history=TvUi.button(this,"完整观看历史",false,()->startActivity(LibraryActivity.intent(this,false)));
        history.setTag("account-history");
        entries.addView(history,new LinearLayout.LayoutParams(0,dp(44),1));
        TextView favorites=TvUi.button(this,"我的追剧",false,()->startActivity(LibraryActivity.intent(this,true)));
        favorites.setTag("account-favorites");
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(0,dp(44),1);p.setMargins(dp(12),0,0,0);entries.addView(favorites,p);
        TextView sync=TvUi.button(this,"立即同步",true,()->library.sync(true));sync.setTag("account-sync");p=new LinearLayout.LayoutParams(0,dp(44),1);p.setMargins(dp(12),0,0,0);entries.addView(sync,p);lists.addView(entries);
        if(!library.error().isEmpty()){TextView error=TvUi.text(this,library.error(),14,TvUi.ACCENT);error.setPadding(0,dp(12),0,0);lists.addView(error);}
        TvFocus.linkRows(java.util.Collections.singletonList(java.util.Arrays.asList(history,favorites,sync)));
        View logout=accountCard.findViewWithTag("account-logout");
        for(View action:java.util.Arrays.asList(history,favorites,sync))action.setNextFocusUpId(logout==null?accountBack.getId():logout.getId());
        if(logout!=null)logout.setNextFocusDownId(sync.getId());
        if(restore&&tag!=null)lists.post(()->{if(isDestroyed())return;View action=lists.findViewWithTag(tag);if(action!=null)action.requestFocus();pageSv.scrollTo(0,scrollY);});
    }

    private View sectionTitle(String text, int count) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(18), 0, dp(10));

        View bar = new View(this);
        GradientDrawable g = new GradientDrawable();
        g.setColor(TvFocus.ACCENT);
        g.setCornerRadius(dp(2));
        bar.setBackground(g);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(4), dp(20));
        blp.setMargins(0, 0, dp(10), 0);
        row.addView(bar, blp);

        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(Color.WHITE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        row.addView(t);

        TextView c = new TextView(this);
        c.setText("  " + count);
        c.setTextColor(0xFF7A7A7A);
        c.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        row.addView(c);
        return row;
    }

    /**
     * 收藏网格：竖版海报 + 标题。
     *
     * 云端书架只回 series_id，标题/封面由 {@link Api#seriesMeta} 批量补齐。
     * 补不到的（上游对该 id 回空，通常是已下架）退化成「编号」卡片，
     * 仍然可点 —— 点击后取集失败会给出提示，不会静默无反应。
     */
    private View favoriteGrid(List<String> ids, java.util.Map<String, Api.SeriesMeta> meta) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);

        int perRow = 6;
        LinearLayout row = null;
        for (int i = 0; i < ids.size(); i++) {
            if (i % perRow == 0) {
                row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setClipChildren(false);
                col.addView(row);
            }
            String sid = ids.get(i);
            Api.SeriesMeta m = meta == null ? null : meta.get(sid);
            row.addView(favoriteCard(sid, m));
        }
        return col;
    }

    /** 单张收藏卡片：海报 + 两行标题。尺寸与首页网格同量级。 */
    private View favoriteCard(String sid, Api.SeriesMeta m) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(6), dp(6), dp(6), dp(8));
        // 复用首页的卡片焦点样式（红描边 + 抬层级，不缩放）
        box.setFocusable(true);
        box.setClickable(true);
        box.setBackground(TvFocus.stateBg(this, 8,
                0xFF1C1C1C, 0xFF3A2020, 0xFF2A2A2A, TvFocus.ACCENT));
        box.setOnFocusChangeListener((v, has) -> v.setElevation(has ? dp(10) : 0));

        int h = dp(150);
        int w = (int) (h * 0.72);
        ImageView img = new ImageView(this);
        img.setScaleType(ImageView.ScaleType.CENTER_CROP);
        img.setBackgroundColor(0xFF2A2A2A);
        String cover = m == null ? "" : m.cover;
        ImageLoader.load(img, cover);
        box.addView(img, new LinearLayout.LayoutParams(w, h));

        TextView t = new TextView(this);
        String title = m == null ? "" : m.title;
        t.setText(title.isEmpty() ? "#" + sid : title);
        t.setTextColor(Color.WHITE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        // 固定两行高度：一行/两行混排会让整行卡片下边缘参差
        t.setMaxLines(2);
        t.setMinLines(2);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        t.setPadding(dp(2), dp(6), dp(2), 0);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT);
        box.addView(t, tlp);

        TextView d = new TextView(this);
        int cnt = m == null ? 0 : m.episodeCount;
        d.setText(cnt > 0 ? "共 " + cnt + " 集" : "");
        d.setTextColor(0xFF8A8A8A);
        d.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        d.setMaxLines(1);
        d.setMinLines(1);
        d.setPadding(dp(2), dp(2), dp(2), 0);
        box.addView(d);

        final String openTitle = title;
        final String openCover = cover;
        box.setOnClickListener(v -> openById(sid, openTitle, openCover));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 0, dp(10), 0);
        box.setLayoutParams(lp);
        return box;
    }

    private View historyRow(AccountApi.HistoryItem it) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(8), dp(6), dp(8), dp(6));
        row.setBackground(TvFocus.stateBg(this, 8,
                0xFF161616, 0xFF3A2020, 0xFF242424, TvFocus.ACCENT));
        row.setFocusable(true);
        row.setClickable(true);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.setMargins(0, 0, 0, dp(6));
        row.setLayoutParams(rlp);

        ImageView img = new ImageView(this);
        img.setScaleType(ImageView.ScaleType.CENTER_CROP);
        img.setBackgroundColor(0xFF2A2A2A);
        ImageLoader.load(img, it.cover);
        row.addView(img, new LinearLayout.LayoutParams(dp(48), dp(64)));

        LinearLayout text = new LinearLayout(this);
        text.setOrientation(LinearLayout.VERTICAL);
        text.setPadding(dp(12), 0, 0, 0);

        TextView t = new TextView(this);
        t.setText(it.title.isEmpty() ? it.seriesId : it.title);
        t.setTextColor(Color.WHITE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        text.addView(t);

        TextView sub = new TextView(this);
        StringBuilder sb = new StringBuilder("看到第 ").append(it.episode).append(" 集");
        if (it.total > 0) {
            sb.append(" / 共 ").append(it.total).append(" 集");
        }
        sub.setText(sb.toString());
        sub.setTextColor(0xFF9E9E9E);
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        text.addView(sub);

        row.addView(text, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.setOnClickListener(v -> openById(it.seriesId, it.title, it.cover));
        return row;
    }

    /** 按剧集 id 打开：先取集列表，再带起始集号进播放器。 */
    private void openById(String seriesId, String title) {
        openById(seriesId, title, "");
    }

    private void openById(String seriesId, String title, String cover) {
        setStatus("加载中…");
        new Thread(() -> {
            try {
                JSONObject j = api.episodes(seriesId);
                JSONArray eps = Api.parseEpisodes(j, seriesId);
                if (eps.length() == 0) {
                    runOnUiThread(() -> setStatus("没有可播放的集"));
                    return;
                }
                Intent i = PlayerActivity.intent(this, seriesId,
                        title == null ? "" : title, cover == null ? "" : cover,
                        eps.toString());
                runOnUiThread(() -> startActivity(i));
            } catch (Throwable e) {
                Log.e(TAG, "取集失败", e);
                runOnUiThread(() -> setStatus("取集失败：" + e.getMessage()));
            }
        }, "episodes").start();
    }

    // ------------------------------------------------------------ 更新检查

    /** 防止连点开出多个对话框（连点会让人以为「弹出来一下就没了」）。 */
    private boolean updateBusy;

    /**
     * 检查更新。走和首页完全相同的流程 —— 之前这里只弹一句「发现新版本」
     * 就结束，没有下载/安装入口，用户只能去首页再点一次。
     */
    private void checkUpdate() {
        if (updateBusy) {
            return;
        }
        updateBusy = true;
        // 收起键盘：输入法占着下半屏时弹窗会被挤到很窄的位置，
        // 甚至因为 adjustResize 触发的重新布局而看起来「一闪就没」。
        try {
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager)
                            getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null && getCurrentFocus() != null) {
                imm.hideSoftInputFromWindow(getCurrentFocus().getWindowToken(), 0);
            }
            mobileInput.clearFocus();
            codeInput.clearFocus();
        } catch (Throwable ignored) {
        }
        setStatus("检查更新…");
        new Thread(() -> {
            try {
                cn.hongguo.tv.update.Updater.Result r =
                        cn.hongguo.tv.update.Updater.check(this);
                runOnUiThread(() -> {
                    updateBusy = false;
                    if (!foreground || isFinishing() || isDestroyed()) return;
                    setStatus(r.message());
                    if (!r.ok) {
                        new android.app.AlertDialog.Builder(this)
                                .setTitle("检查更新失败")
                                .setMessage(r.error)
                                .setPositiveButton("知道了", null)
                                .show();
                        return;
                    }
                    if (!r.updateAvailable) {
                        new android.app.AlertDialog.Builder(this)
                                .setTitle("已是最新版本")
                                .setMessage("当前版本 " + r.current)
                                .setPositiveButton("知道了", null)
                                .show();
                        return;
                    }
                    showUpdateDialog(r);
                });
            } catch (Throwable e) {
                runOnUiThread(() -> {
                    updateBusy = false;
                    setStatus("检查更新失败：" + e.getMessage());
                });
            }
        }, "check-update").start();
    }

    /** 发现新版：确认后下载并安装（与首页同一套逻辑）。 */
    private void showUpdateDialog(cn.hongguo.tv.update.Updater.Result r) {
        String msg = r.notes.isEmpty() ? "是否下载并安装？" : r.notes;
        if (r.size > 0) {
            msg += "\n\n安装包 " + (r.size / 1024 / 1024) + "MB";
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle("发现新版本 " + r.latest)
                .setMessage(msg)
                .setPositiveButton("下载并安装", (d, w) -> downloadAndInstall(r))
                .setNeutralButton("用浏览器下载", (d, w) ->
                        cn.hongguo.tv.update.Updater.openDownloadPage(this, r.pageUrl))
                .setNegativeButton("稍后", null)
                .show();
    }

    private final cn.hongguo.tv.update.ApkInstaller.Handoff updateHandoff = new cn.hongguo.tv.update.ApkInstaller.Handoff();

    private void startInstall(java.io.File apk, String version) {
        if (!foreground || isFinishing() || isDestroyed()) return;
        if (updateHandoff.start(this, apk, version) == cn.hongguo.tv.update.ApkInstaller.InstallResult.FAILED) {
            setStatus("安装包与当前应用不匹配，或系统安装器不可用。");
        }
    }

    private void downloadAndInstall(cn.hongguo.tv.update.Updater.Result r) {
        if (r.apkUrl.isEmpty()) {
            setStatus("更新信息里没有安装包地址");
            return;
        }
        java.io.File dir = new java.io.File(getCacheDir(), "updates");
        if (!dir.isDirectory() && !dir.mkdirs()) {
            setStatus("无法创建下载目录");
            return;
        }
        final java.io.File dst = new java.io.File(dir, "hongguo-tv-" + r.latest + ".apk");
        // 已经下好且校验通过就直接装，不再重下（授权完回来走这条路）
        if (dst.isFile() && dst.length() == r.size && sha256Matches(dst, r.sha256)) {
            startInstall(dst, r.latest);
            return;
        }

        final android.app.ProgressDialog pd = new android.app.ProgressDialog(this);
        pd.setTitle("下载更新 " + r.latest);
        pd.setMessage("准备中…");
        pd.setProgressStyle(android.app.ProgressDialog.STYLE_HORIZONTAL);
        pd.setMax(100);
        pd.setCancelable(false);
        pd.show();

        new Thread(() -> cn.hongguo.tv.update.ApkInstaller.download(
                r.apkUrl, r.sha256, r.size, dst,
                new cn.hongguo.tv.update.ApkInstaller.Progress() {
                    @Override
                    public void onProgress(int pct, long done, long total) {
                        runOnUiThread(() -> {
                            if (isFinishing() || isDestroyed()) return;
                            pd.setProgress(pct);
                            pd.setMessage(pct + "%  " + (done / 1024 / 1024)
                                    + " / " + (total / 1024 / 1024) + " MB");
                        });
                    }

                    @Override
                    public void onError(String message) {
                        runOnUiThread(() -> {
                            if (isFinishing() || isDestroyed()) return;
                            pd.dismiss();
                            setStatus(message);
                        });
                    }

                    @Override
                    public void onDone(java.io.File apk) {
                        runOnUiThread(() -> {
                            if (isFinishing() || isDestroyed()) return;
                            pd.dismiss();
                            setStatus("下载完成，正在安装…");
                            startInstall(apk, r.latest);
                        });
                    }
                }), "update-download").start();
    }

    private static boolean sha256Matches(java.io.File f, String expect) {
        try {
            return expect.equalsIgnoreCase(
                    cn.hongguo.tv.update.ApkInstaller.sha256(f));
        } catch (Throwable e) {
            return false;
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        foreground = true;
        if(loginForm!=null)refresh();
        updateCacheLabel();
        refreshSmsButtons();
        // 回前台只恢复轮询，不要重新生成二维码：手机上确认的是旧码，换码就永远对不上。
        qrOwner = new java.lang.ref.WeakReference<>(this);
        restoreQrSession();
        if(library!=null){library.observe(libraryUpdated);library.sync(false);}
        if (updateHandoff.resume(this) == cn.hongguo.tv.update.ApkInstaller.InstallResult.FAILED) {
            setStatus("无法安装更新，请重新检查更新。");
        }
    }

    // 注意：这里不再 stopQrLogin()。电视被切走时保留二维码会话，回来继续轮询同一个码，
    // 否则手机扫的旧码作废、界面换成新码，看起来就是「提示登录成功后二维码刷新了」。
    @Override protected void onPause(){foreground=false;invalidateSmsAttempt();clearKeypad();if(library!=null)library.unobserve(libraryUpdated);super.onPause();}
    @Override protected void onStop(){super.onStop();}
    @Override protected void onDestroy(){if(isFinishing())stopQrLogin();qrOwner=null;if(library!=null)library.unobserve(libraryUpdated);super.onDestroy();}

    @Override protected boolean routeHorizontalFocusFromInput(EditText input) {
        return input == mobileInput || input == codeInput;
    }

    private boolean keypadBackPressed;
    private int keypadHardwareKey;

    @Override
    public boolean dispatchKeyEvent(android.view.KeyEvent event) {
        int hardwareCode = event.getKeyCode();
        if (event.getAction() == android.view.KeyEvent.ACTION_UP && hardwareCode == keypadHardwareKey) {
            keypadHardwareKey = 0;return true;
        }
        if (keypadShown && isInside(getCurrentFocus(), keypadHost)
                && event.getAction() == android.view.KeyEvent.ACTION_DOWN) {
            String label = null;
            if (hardwareCode >= android.view.KeyEvent.KEYCODE_0 && hardwareCode <= android.view.KeyEvent.KEYCODE_9)
                label = Integer.toString(hardwareCode - android.view.KeyEvent.KEYCODE_0);
            else if (hardwareCode >= android.view.KeyEvent.KEYCODE_NUMPAD_0 && hardwareCode <= android.view.KeyEvent.KEYCODE_NUMPAD_9)
                label = Integer.toString(hardwareCode - android.view.KeyEvent.KEYCODE_NUMPAD_0);
            else if (hardwareCode == android.view.KeyEvent.KEYCODE_DEL) label = "删除";
            if (label != null) {onKeypadKey(label);keypadHardwareKey=hardwareCode;return true;}
        }
        if (event.getKeyCode() == android.view.KeyEvent.KEYCODE_BACK) {
            if (keypadBackPressed && event.getAction() == android.view.KeyEvent.ACTION_UP) {
                keypadBackPressed=false;return true;
            }
            if (keypadShown && event.getAction() == android.view.KeyEvent.ACTION_DOWN) {
                keypadBackPressed=true;hideKeypad();return true;
            }
        }
        if (event.getAction() == android.view.KeyEvent.ACTION_DOWN
                && event.getKeyCode() == android.view.KeyEvent.KEYCODE_DPAD_RIGHT
                && !keypadShown && isInside(getCurrentFocus(), loginFields)) {
            showKeypad(keypadTarget);focusKeypad();return true;
        }
        if (keypadShown && Account.load(this).loggedIn()) { clearKeypad(); focusAccountAction(); }
        boolean handled = super.dispatchKeyEvent(event);
        if (event.getAction() == android.view.KeyEvent.ACTION_UP && keypadShown) {
            // 放到下一轮消息循环：此刻焦点可能还在切换过程中
            getWindow().getDecorView().post(this::autoHideKeypadIfLeft);
        }
        return handled;
    }

    /** 焦点若已离开键盘与输入框，收起键盘。 */
    private void autoHideKeypadIfLeft() {
        if(Account.load(this).loggedIn()){clearKeypad();return;}
        if (!keypadShown) {
            return;
        }
        View f = getCurrentFocus();
        if (f == null) {
            return;
        }
        // 键盘内部、两个输入框，以及「获取验证码 / 登录 / 清空 / 删除 / 确定」
        // 这些同一表单里的控件都算「还在输入」，不收起。
        if (isInside(f, keypadHost) || f == mobileInput || f == codeInput
                || f == sendCodeBtn || f == loginBtn) {
            return;
        }
        hideKeypad();
    }

    private static boolean isInside(View v, ViewGroup root) {
        if (root == null || v == null) {
            return false;
        }
        View p = v;
        while (p != null) {
            if (p == root) {
                return true;
            }
            p = (p.getParent() instanceof View) ? (View) p.getParent() : null;
        }
        return false;
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics());
    }
}
