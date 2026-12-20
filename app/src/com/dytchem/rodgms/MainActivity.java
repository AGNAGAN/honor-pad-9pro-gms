package com.dytchem.rodgms;

import android.animation.ObjectAnimator;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.RemoteException;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowInsetsController;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import org.json.JSONObject;
import moe.shizuku.api.BinderContainer;
import rikka.shizuku.Shizuku;
import rikka.shizuku.ShizukuProvider;

import java.io.File;

public class MainActivity extends Activity {
    private static final int REQ_SHIZUKU = 1001;
    private static final long GRACE_ROTATE_MARGIN_MS = 6L * 60L * 60L * 1000L;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private IShellWorker worker;
    private boolean bindingService = false;
    private long bindingStartedAtMs = 0L;
    private boolean directRootActive = false;
    private boolean isForeground = false;
    private boolean busy = false;
    private boolean refreshing = false;
    private boolean permissionRequested = false;
    private boolean returnedFromRescan = false;
    private boolean autoFlowTriggered = false;
    private boolean recoverySessionActive = false;
    private boolean autoPlayLaunchScheduled = false;
    private String currentAndroidId = "";
    private String lastLoggedSummary = "";
    private ThemePalette pal;

    private TextView badgeStatus;
    private View badgeDot;
    private LinearLayout badgeBox;

    private LinearLayout progressCard;
    private TextView txtProgressLabel;
    private TextView txtProgressPct;
    private ProgressBar progressBar;
    private int currentProgress = 0;

    private TextView valChannel, subChannel;
    private View dotChannel;
    private TextView valGms, subGms;
    private View dotGms;
    private TextView valNet, subNet;
    private View dotNet;
    private TextView valVending, subVending;
    private View dotVending;

    private TextView txtHint;
    private TextView txtLog;
    private ScrollView logScroll;
    private Button btnPrimary;
    private Button btnSecondary;
    private Button btnTertiary;
    private Button btnRotate;
    private TextView btnCopyId;
    private TextView btnCopyLog;
    private TextView btnRefresh;

    private Runnable pendingAutoRunnable;
    private boolean pullingShizukuBinder = false;
    private long lastBinderRequestBroadcastMs = 0L;
    private final Runnable shizukuWaitPollRunnable = () -> {
        if (!isForeground || busy || directRootActive) return;
        boolean binderAlive = Shizuku.pingBinder();
        boolean bindTimedOut = worker == null && bindingService && bindingStartedAtMs > 0L
                && System.currentTimeMillis() - bindingStartedAtMs > 5000L;
        if (!binderAlive || bindTimedOut) {
            probeChannelAndRefresh();
        }
    };

    // M14: Periodic refresh while waiting for account service readiness.
    private final Runnable accountReadyPollRunnable = () -> {
        if (isForeground && !busy) {
            probeChannelAndRefresh();
        }
    };

    private static final class ThemePalette {
        final boolean dark;
        final String pageBg;
        final String headerTop;
        final String headerBot;
        final String cardBg;
        final String cardStroke;
        final String textPrimary;
        final String textSecondary;
        final String textMuted;
        final String secBtnTop;
        final String secBtnBot;
        final String secBtnStroke;
        final String secBtnFg;
        final String chipBg;
        final String chipStroke;
        final String chipFg;
        final String consoleBg;
        final String consoleStroke;
        final String consoleFg;
        final String trackBg;

        final String okBg, okStroke, okFg, okDot;
        final String warnBg, warnStroke, warnFg, warnDot;
        final String infoBg, infoStroke, infoFg, infoDot;
        final String errBg, errStroke, errFg, errDot;

        ThemePalette(boolean dark) {
            this.dark = dark;
            if (dark) {
                pageBg = "#0F172A";
                headerTop = "#1E293B";
                headerBot = "#172033";
                cardBg = "#1E293B";
                cardStroke = "#334155";
                textPrimary = "#F8FAFC";
                textSecondary = "#94A3B8";
                textMuted = "#94A3B8";
                secBtnTop = "#1E293B";
                secBtnBot = "#172033";
                secBtnStroke = "#334155";
                secBtnFg = "#E2E8F0";
                chipBg = "#1E293B";
                chipStroke = "#334155";
                chipFg = "#60A5FA";
                consoleBg = "#0B1220";
                consoleStroke = "#273549";
                consoleFg = "#CBD5E1";
                trackBg = "#334155";

                okBg = "#064E3B"; okStroke = "#10B981"; okFg = "#6EE7B7"; okDot = "#34D399";
                warnBg = "#451A03"; warnStroke = "#F59E0B"; warnFg = "#FCD34D"; warnDot = "#FBBF24";
                infoBg = "#172554"; infoStroke = "#3B82F6"; infoFg = "#93C5FD"; infoDot = "#60A5FA";
                errBg = "#450A0A"; errStroke = "#EF4444"; errFg = "#FCA5A5"; errDot = "#F87171";
            } else {
                pageBg = "#F3F6FB";
                headerTop = "#FFFFFF";
                headerBot = "#F8FAFC";
                cardBg = "#FFFFFF";
                cardStroke = "#DCE4F0";
                textPrimary = "#0F172A";
                textSecondary = "#475569";
                textMuted = "#64748B";
                secBtnTop = "#FFFFFF";
                secBtnBot = "#F8FAFC";
                secBtnStroke = "#CBD5E1";
                secBtnFg = "#1E293B";
                chipBg = "#EFF6FF";
                chipStroke = "#BFDBFE";
                chipFg = "#2563EB";
                consoleBg = "#FFFFFF";
                consoleStroke = "#CBD5E1";
                consoleFg = "#1E293B";
                trackBg = "#E2E8F0";

                okBg = "#ECFDF5"; okStroke = "#6EE7B7"; okFg = "#047857"; okDot = "#10B981";
                warnBg = "#FFFBEB"; warnStroke = "#FCD34D"; warnFg = "#B45309"; warnDot = "#F59E0B";
                infoBg = "#EFF6FF"; infoStroke = "#93C5FD"; infoFg = "#1D4ED8"; infoDot = "#3B82F6";
                errBg = "#FEF2F2"; errStroke = "#FCA5A5"; errFg = "#B91C1C"; errDot = "#EF4444";
            }
        }
    }

    private final Runnable progressPollRunnable = new Runnable() {
        @Override
        public void run() {
            if (isFinishing() || isDestroyed() || !isForeground) return;
            new Thread(() -> {
                try {
                    if (RootBridge.isPortOpen(RootBridge.GL_PORT)) {
                        JSONObject p = RootBridge.pollProgressDirectRoot();
                        ui.post(() -> {
                            if (isFinishing() || isDestroyed() || !isForeground) return;
                            String st = p.optString("restoreState", "");
                            boolean lock = p.optBoolean("lockActive", false);
                            updateProgressState(st, lock);
                            if (lock && !"DONE".equals(st) && !"FAILED".equals(st)) {
                                ui.postDelayed(progressPollRunnable, 900);
                            } else {
                                refreshStatus();
                            }
                        });
                    } else {
                        ui.post(() -> {
                            if (!isFinishing() && !isDestroyed() && isForeground) {
                                probeChannelAndRefresh();
                            }
                        });
                    }
                } catch (Exception ignored) {
                    ui.post(() -> {
                        if (isForeground && !isFinishing() && !isDestroyed()) {
                            ui.postDelayed(progressPollRunnable, 1500);
                        }
                    });
                }
            }).start();
        }
    };

    private final Shizuku.UserServiceArgs workerArgs =
            new Shizuku.UserServiceArgs(new ComponentName("com.dytchem.rodgms", ShellWorker.class.getName()))
                    .daemon(true)
                    .processNameSuffix("shell_worker")
                    .debuggable(false)
                    .version(5);

    private final ServiceConnection workerConn = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            bindingService = false;
            bindingStartedAtMs = 0L;
            ui.removeCallbacks(shizukuWaitPollRunnable);
            worker = IShellWorker.Stub.asInterface(service);
            appendLog("已连接 Shizuku ShellWorker (uid=2000)");
            refreshStatus();
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            bindingService = false;
            bindingStartedAtMs = 0L;
            worker = null;
            appendLog("Shizuku ShellWorker 连接已断开");
            if (!directRootActive && isForeground) {
                probeChannelAndRefresh();
            }
        }
    };

    private final Shizuku.OnBinderReceivedListener binderReceivedListener = () -> ui.post(() -> {
        if (isForeground) probeChannelAndRefresh();
    });
    private final Shizuku.OnBinderDeadListener binderDeadListener = () -> ui.post(() -> {
        worker = null;
        bindingService = false;
        bindingStartedAtMs = 0L;
        if (isForeground) probeChannelAndRefresh();
    });
    private final Shizuku.OnRequestPermissionResultListener permListener = (requestCode, grantResult) -> {
        if (requestCode == REQ_SHIZUKU) {
            ui.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (grantResult == PackageManager.PERMISSION_GRANTED) {
                    appendLog("Shizuku 授权成功");
                    probeChannelAndRefresh();
                } else {
                    appendLog("Shizuku 授权被拒绝，请允许本应用访问 Shizuku");
                    refreshUiDisconnected();
                }
            });
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        installCrashLogger();
        boolean night = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        pal = new ThemePalette(night);

        returnedFromRescan = getIntent() != null && getIntent().getBooleanExtra("from_rescan", false);
        if (returnedFromRescan) {
            recoverySessionActive = true;
        }
        buildUi();
        configureSystemBars();
        loadRecentPersistentLogs();
        String appVer = getAppVersionName();
        appendLog("应用启动 v" + appVer + " (" + (night ? "深色模式" : "浅色模式") + ")");

        Shizuku.addBinderReceivedListenerSticky(binderReceivedListener);
        Shizuku.addBinderDeadListener(binderDeadListener);
        Shizuku.addRequestPermissionResultListener(permListener);
        if (returnedFromRescan) {
            showProgressCard("正在完成框架重载后的放行与校验...", 65);
            appendLog("系统框架重载完成，正在接续 Play 缓存与网络放行...");
        }
    }

    private void installCrashLogger() {
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            try {
                RootBridge.appendLocalLog(getAppLogFile(),
                        "CRASH thread=" + t.getName() + " err=" + Log.getStackTraceString(e));
            } catch (Throwable ignored) {
            }
            if (prev != null) {
                prev.uncaughtException(t, e);
            }
        });
    }

    private File getAppLogFile() {
        return new File(getFilesDir(), "rodgms.log");
    }

    private void loadRecentPersistentLogs() {
        String recent = RootBridge.readTail(getAppLogFile().getAbsolutePath(), 12);
        if (!recent.trim().isEmpty()) {
            txtLog.append("── 近期历史记录 ──\n" + recent.trim() + "\n── 当前会话 ──\n");
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent != null && intent.getBooleanExtra("from_rescan", false)) {
            returnedFromRescan = true;
            recoverySessionActive = true;
            if (isForeground) {
                probeChannelAndRefresh();
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        isForeground = true;
        if (!busy) {
            probeChannelAndRefresh();
        }
    }

    @Override
    protected void onPause() {
        isForeground = false;
        boolean hadPendingAuto = pendingAutoRunnable != null;
        cancelPendingAuto();
        if (hadPendingAuto) {
            // A countdown interrupted by backgrounding must be allowed to arm again on return.
            autoFlowTriggered = false;
        }
        ui.removeCallbacks(progressPollRunnable);
        ui.removeCallbacks(shizukuWaitPollRunnable);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        isForeground = false;
        cancelPendingAuto();
        ui.removeCallbacks(progressPollRunnable);
        ui.removeCallbacks(shizukuWaitPollRunnable);
        Shizuku.removeBinderReceivedListener(binderReceivedListener);
        Shizuku.removeBinderDeadListener(binderDeadListener);
        Shizuku.removeRequestPermissionResultListener(permListener);
        try {
            if (worker != null || bindingService) {
                Shizuku.unbindUserService(workerArgs, workerConn, false);
            }
        } catch (Throwable ignored) {
        }
        worker = null;
        bindingService = false;
        super.onDestroy();
    }

    @SuppressWarnings("deprecation")
    private void configureSystemBars() {
        Window w = getWindow();
        int barColor = Color.parseColor(pal.pageBg);
        w.setStatusBarColor(barColor);
        w.setNavigationBarColor(barColor);
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController c = w.getInsetsController();
            if (c != null) {
                int lightFlags = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                c.setSystemBarsAppearance(pal.dark ? 0 : lightFlags, lightFlags);
            }
        }
    }

    private void buildUi() {
        FrameLayout outer = new FrameLayout(this);
        outer.setBackgroundColor(Color.parseColor(pal.pageBg));

        ScrollView pageScroll = new ScrollView(this);
        pageScroll.setFillViewport(true);
        outer.addView(pageScroll, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        DisplayMetrics dm = getResources().getDisplayMetrics();
        int widthDp = Math.round(dm.widthPixels / dm.density);
        int containerMaxPx = widthDp > 720 ? dp(680) : LinearLayout.LayoutParams.MATCH_PARENT;

        FrameLayout centerWrap = new FrameLayout(this);
        pageScroll.addView(centerWrap, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        root.setPadding(pad, dp(22), pad, dp(24));
        FrameLayout.LayoutParams rootLp = new FrameLayout.LayoutParams(
                containerMaxPx, FrameLayout.LayoutParams.MATCH_PARENT);
        rootLp.gravity = Gravity.CENTER_HORIZONTAL;
        centerWrap.addView(root, rootLp);

        // --- Hero Header Card ---
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setPadding(dp(20), dp(20), dp(20), dp(18));
        header.setBackground(gradientCard(pal.headerTop, pal.headerBot, pal.cardStroke, 20));

        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        ImageView icon = new ImageView(this);
        icon.setImageResource(R.mipmap.ic_launcher);
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(54), dp(54));
        iconLp.rightMargin = dp(14);
        icon.setLayoutParams(iconLp);
        topRow.addView(icon);

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView title = new TextView(this);
        title.setText("ROD GMS 助手");
        title.setTextColor(Color.parseColor(pal.textPrimary));
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        title.setTypeface(null, Typeface.BOLD);
        titleCol.addView(title);

        TextView sub = new TextView(this);
        sub.setText("HONOR Pad 9 Pro（柔光版） · 原生 Google Play 恢复与直连");
        sub.setTextColor(Color.parseColor(pal.textSecondary));
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        sub.setPadding(0, dp(3), 0, 0);
        titleCol.addView(sub);
        topRow.addView(titleCol);
        header.addView(topRow);

        // Status pill inside header
        LinearLayout pillRow = new LinearLayout(this);
        pillRow.setOrientation(LinearLayout.HORIZONTAL);
        pillRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams prLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        prLp.topMargin = dp(14);
        pillRow.setLayoutParams(prLp);

        badgeBox = new LinearLayout(this);
        badgeBox.setOrientation(LinearLayout.HORIZONTAL);
        badgeBox.setGravity(Gravity.CENTER_VERTICAL);
        badgeBox.setPadding(dp(12), dp(6), dp(14), dp(6));
        badgeBox.setBackground(rounded(pal.infoBg, pal.infoStroke, 20));

        badgeDot = new View(this);
        LinearLayout.LayoutParams bdLp = new LinearLayout.LayoutParams(dp(8), dp(8));
        bdLp.rightMargin = dp(8);
        badgeDot.setLayoutParams(bdLp);
        badgeDot.setBackground(circle(pal.infoDot));
        badgeBox.addView(badgeDot);

        badgeStatus = new TextView(this);
        badgeStatus.setText("正在检查设备状态...");
        badgeStatus.setTextColor(Color.parseColor(pal.infoFg));
        badgeStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        badgeStatus.setTypeface(null, Typeface.BOLD);
        badgeBox.addView(badgeStatus);
        pillRow.addView(badgeBox);

        View spacer = new View(this);
        spacer.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1f));
        pillRow.addView(spacer);

        TextView chipKernel = new TextView(this);
        chipKernel.setText("v" + getAppVersionName() + " · SDK 34");
        chipKernel.setTextColor(Color.parseColor(pal.textMuted));
        chipKernel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        chipKernel.setTypeface(Typeface.MONOSPACE);
        pillRow.addView(chipKernel);

        header.addView(pillRow);
        root.addView(header);

        // --- Smooth Progress Card ---
        progressCard = new LinearLayout(this);
        progressCard.setOrientation(LinearLayout.VERTICAL);
        progressCard.setPadding(dp(16), dp(12), dp(16), dp(14));
        progressCard.setBackground(rounded(pal.infoBg, pal.infoStroke, 14));
        LinearLayout.LayoutParams pcLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        pcLp.topMargin = dp(12);
        progressCard.setLayoutParams(pcLp);
        progressCard.setVisibility(View.GONE);

        LinearLayout pTop = new LinearLayout(this);
        pTop.setOrientation(LinearLayout.HORIZONTAL);
        pTop.setGravity(Gravity.CENTER_VERTICAL);

        txtProgressLabel = new TextView(this);
        txtProgressLabel.setText("准备恢复...");
        txtProgressLabel.setTextColor(Color.parseColor(pal.textPrimary));
        txtProgressLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        txtProgressLabel.setTypeface(null, Typeface.BOLD);
        txtProgressLabel.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        pTop.addView(txtProgressLabel);

        txtProgressPct = new TextView(this);
        txtProgressPct.setText("0%");
        txtProgressPct.setTextColor(Color.parseColor(pal.infoFg));
        txtProgressPct.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        txtProgressPct.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        pTop.addView(txtProgressPct);
        progressCard.addView(pTop);

        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(1000);
        progressBar.setProgress(0);
        progressBar.setProgressDrawable(makeProgressDrawable(pal.trackBg, pal.infoDot));
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(7));
        pbLp.topMargin = dp(8);
        progressBar.setLayoutParams(pbLp);
        progressCard.addView(progressBar);
        root.addView(progressCard);

        // --- 2x2 Metric Grid ---
        LinearLayout gridRow1 = new LinearLayout(this);
        gridRow1.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams gr1Lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        gr1Lp.topMargin = dp(12);
        gridRow1.setLayoutParams(gr1Lp);

        MetricCard c1 = makeMetricCard("控制通道", true);
        dotChannel = c1.dot; valChannel = c1.val; subChannel = c1.sub;
        gridRow1.addView(c1.box);

        MetricCard c2 = makeMetricCard("GMS 核心挂载", false);
        dotGms = c2.dot; valGms = c2.val; subGms = c2.sub;
        gridRow1.addView(c2.box);
        root.addView(gridRow1);

        LinearLayout gridRow2 = new LinearLayout(this);
        gridRow2.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams gr2Lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        gr2Lp.topMargin = dp(10);
        gridRow2.setLayoutParams(gr2Lp);

        MetricCard c3 = makeMetricCard("网络与 Checkin", true);
        dotNet = c3.dot; valNet = c3.val; subNet = c3.sub;
        gridRow2.addView(c3.box);

        MetricCard c4 = makeMetricCard("Google Play", false);
        dotVending = c4.dot; valVending = c4.val; subVending = c4.sub;
        gridRow2.addView(c4.box);
        root.addView(gridRow2);

        // --- Primary & Secondary Controls ---
        btnPrimary = makeButton("检查中...", "#2563EB", "#1D4ED8", "#3B82F6", "#FFFFFF", 56, 16);
        LinearLayout.LayoutParams pLp = (LinearLayout.LayoutParams) btnPrimary.getLayoutParams();
        pLp.topMargin = dp(16);
        root.addView(btnPrimary);

        txtHint = new TextView(this);
        txtHint.setText("每次重启仅需 1 次恢复；提权后即使 Shizuku 退出也能直连工作");
        txtHint.setTextColor(Color.parseColor(pal.textMuted));
        txtHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        txtHint.setGravity(Gravity.CENTER);
        txtHint.setPadding(0, dp(7), 0, dp(2));
        root.addView(txtHint);

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams r2Lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        r2Lp.topMargin = dp(10);
        row2.setLayoutParams(r2Lp);

        btnSecondary = makeButton("仅放行网络 · 不重载",
                pal.secBtnTop, pal.secBtnBot, pal.secBtnStroke, pal.secBtnFg, 46, 12);
        btnSecondary.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(0, dp(46), 1f);
        sLp.rightMargin = dp(5);
        btnSecondary.setLayoutParams(sLp);
        row2.addView(btnSecondary);

        btnTertiary = makeButton("刷新缓存与权限",
                pal.secBtnTop, pal.secBtnBot, pal.secBtnStroke, pal.secBtnFg, 46, 12);
        btnTertiary.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0, dp(46), 1f);
        tLp.leftMargin = dp(5);
        btnTertiary.setLayoutParams(tLp);
        row2.addView(btnTertiary);
        root.addView(row2);

        btnRotate = makeButton("换新认证宽限",
                pal.secBtnTop, pal.secBtnBot, pal.secBtnStroke, pal.secBtnFg, 44, 12);
        btnRotate.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        LinearLayout.LayoutParams rotLp = (LinearLayout.LayoutParams) btnRotate.getLayoutParams();
        rotLp.topMargin = dp(8);
        btnRotate.setLayoutParams(rotLp);
        btnRotate.setOnClickListener(v -> {
            cancelPendingAuto();
            triggerAction("rotate_grace", "主动换新 GSF ID，获取新的 Play 临时认证宽限（不清数据/账号）...");
        });
        root.addView(btnRotate);

        // --- Console Log Card ---
        LinearLayout logBar = new LinearLayout(this);
        logBar.setOrientation(LinearLayout.HORIZONTAL);
        logBar.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams lbLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lbLp.topMargin = dp(16);
        lbLp.bottomMargin = dp(6);
        logBar.setLayoutParams(lbLp);

        TextView logTitle = new TextView(this);
        logTitle.setText("实时诊断日志（已持久保存）");
        logTitle.setTextColor(Color.parseColor(pal.textSecondary));
        logTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        logTitle.setTypeface(null, Typeface.BOLD);
        logTitle.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        logBar.addView(logTitle);

        btnCopyId = makeChipAction("复制 GSF ID");
        btnCopyId.setOnClickListener(v -> {
            cancelPendingAuto();
            if (currentAndroidId.isEmpty() || "0".equals(currentAndroidId)) {
                appendLog("暂无有效的 GSF ID，可先点左下角【仅放行网络】触发 Checkin");
            } else {
                copyText("GSF ID", currentAndroidId);
            }
        });
        logBar.addView(btnCopyId);

        btnCopyLog = makeChipAction("复制日志");
        btnCopyLog.setOnClickListener(v -> {
            cancelPendingAuto();
            String diskLog = RootBridge.readTail(getAppLogFile().getAbsolutePath(), 80);
            String full = txtLog.getText().toString()
                    + (diskLog.isEmpty() ? "" : "\n--- disk rodgms.log ---\n" + diskLog);
            copyText("ROD GMS 完整日志", full);
        });
        logBar.addView(btnCopyLog);

        btnRefresh = makeChipAction("↻ 刷新");
        btnRefresh.setOnClickListener(v -> {
            cancelPendingAuto();
            probeChannelAndRefresh();
        });
        logBar.addView(btnRefresh);
        root.addView(logBar);

        logScroll = new ScrollView(this);
        logScroll.setBackground(rounded(pal.consoleBg, pal.consoleStroke, 14));
        logScroll.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams scLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(200), 1f);
        logScroll.setLayoutParams(scLp);

        txtLog = new TextView(this);
        txtLog.setTextColor(Color.parseColor(pal.consoleFg));
        txtLog.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        txtLog.setLineSpacing(dp(2), 1.0f);
        txtLog.setTypeface(Typeface.MONOSPACE);
        logScroll.addView(txtLog);
        root.addView(logScroll);

        setContentView(outer);
    }

    private LayerDrawable makeProgressDrawable(String trackHex, String fillHex) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(4));
        bg.setColor(Color.parseColor(trackHex));

        GradientDrawable fg = new GradientDrawable();
        fg.setCornerRadius(dp(4));
        fg.setColor(Color.parseColor(fillHex));
        ClipDrawable clip = new ClipDrawable(fg, Gravity.LEFT, ClipDrawable.HORIZONTAL);

        LayerDrawable ld = new LayerDrawable(new android.graphics.drawable.Drawable[]{bg, clip});
        ld.setId(0, android.R.id.background);
        ld.setId(1, android.R.id.progress);
        return ld;
    }

    private void showProgressCard(String label, int pct) {
        progressCard.setVisibility(View.VISIBLE);
        txtProgressLabel.setText(label);
        txtProgressPct.setText(pct + "%");
        if (pct >= 100) {
            progressCard.setBackground(rounded(pal.okBg, pal.okStroke, 14));
            txtProgressPct.setTextColor(Color.parseColor(pal.okFg));
            progressBar.setProgressDrawable(makeProgressDrawable(pal.trackBg, pal.okDot));
        } else {
            progressCard.setBackground(rounded(pal.infoBg, pal.infoStroke, 14));
            txtProgressPct.setTextColor(Color.parseColor(pal.infoFg));
            progressBar.setProgressDrawable(makeProgressDrawable(pal.trackBg, pal.infoDot));
        }
        int target = Math.max(0, Math.min(1000, pct * 10));
        if (target != currentProgress) {
            ObjectAnimator anim = ObjectAnimator.ofInt(progressBar, "progress", currentProgress, target);
            anim.setDuration(420);
            anim.setInterpolator(new AccelerateDecelerateInterpolator());
            anim.start();
            currentProgress = target;
        }
    }

    private void updateProgressState(String state, boolean lockActive) {
        if ("EXPLOIT".equals(state)) {
            showProgressCard("① 正在获取临时 Root 权限...", 20);
        } else if ("MOUNTING".equals(state)) {
            showProgressCard("② 正在挂载系统级 GMS...", 35);
        } else if ("RESCANNING".equals(state)) {
            showProgressCard("③ 正在等待系统框架重载完成...", 50);
        } else if ("INSTALLING_PLAY".equals(state)) {
            showProgressCard("④ 正在离线恢复新版 Play 商店...", 68);
        } else if ("UNBLOCKING".equals(state)) {
            showProgressCard("⑤ 正在放行 HAware 网络并同步 Checkin...", 82);
        } else if ("PERMS".equals(state)) {
            showProgressCard("⑥ 正在补全运行时权限与白名单...", 92);
        } else if ("DONE".equals(state)) {
            showProgressCard("✓ 全部恢复完成，Google Play 已就绪", 100);
        } else if ("FAILED".equals(state)) {
            progressCard.setVisibility(View.VISIBLE);
            progressCard.setBackground(rounded(pal.errBg, pal.errStroke, 14));
            txtProgressLabel.setText("恢复未完全通过，请查看下方日志");
            txtProgressPct.setText("!");
            txtProgressPct.setTextColor(Color.parseColor(pal.errFg));
        } else if (lockActive) {
            showProgressCard("后台恢复进行中...", 55);
        }
    }

    private void cancelPendingAuto() {
        if (pendingAutoRunnable != null) {
            ui.removeCallbacks(pendingAutoRunnable);
            pendingAutoRunnable = null;
        }
    }

    private void scheduleAutoAction(String buttonLabel, int delayMs, Runnable action) {
        cancelPendingAuto();
        btnPrimary.setText(buttonLabel);
        pendingAutoRunnable = () -> {
            pendingAutoRunnable = null;
            if (!isFinishing() && !isDestroyed() && isForeground && !busy) {
                action.run();
            }
        };
        ui.postDelayed(pendingAutoRunnable, delayMs);
    }

    private TextView makeChipAction(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(Color.parseColor(pal.chipFg));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tv.setPadding(dp(10), dp(4), dp(10), dp(4));
        tv.setBackground(rounded(pal.chipBg, pal.chipStroke, 12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(6);
        tv.setLayoutParams(lp);
        return tv;
    }

    private void copyText(String label, String text) {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText(label, text));
                appendLog("已复制 " + label + (text.length() <= 32 ? ": " + text : ""));
            }
        } catch (Exception e) {
            appendLog("复制失败: " + e.getMessage());
        }
    }

    private static final class MetricCard {
        LinearLayout box;
        View dot;
        TextView val;
        TextView sub;
    }

    private MetricCard makeMetricCard(String labelText, boolean leftInRow) {
        MetricCard mc = new MetricCard();
        mc.box = new LinearLayout(this);
        mc.box.setOrientation(LinearLayout.VERTICAL);
        mc.box.setPadding(dp(14), dp(12), dp(14), dp(12));
        mc.box.setBackground(rounded(pal.cardBg, pal.cardStroke, 14));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        if (leftInRow) {
            lp.rightMargin = dp(5);
        } else {
            lp.leftMargin = dp(5);
        }
        mc.box.setLayoutParams(lp);

        LinearLayout labelRow = new LinearLayout(this);
        labelRow.setOrientation(LinearLayout.HORIZONTAL);
        labelRow.setGravity(Gravity.CENTER_VERTICAL);

        mc.dot = new View(this);
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(dp(7), dp(7));
        dLp.rightMargin = dp(6);
        mc.dot.setLayoutParams(dLp);
        mc.dot.setBackground(circle(pal.textMuted));
        labelRow.addView(mc.dot);

        TextView lbl = new TextView(this);
        lbl.setText(labelText);
        lbl.setTextColor(Color.parseColor(pal.textSecondary));
        lbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        labelRow.addView(lbl);
        mc.box.addView(labelRow);

        mc.val = new TextView(this);
        mc.val.setText("检测中...");
        mc.val.setTextColor(Color.parseColor(pal.textPrimary));
        mc.val.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        mc.val.setTypeface(null, Typeface.BOLD);
        mc.val.setSingleLine(true);
        mc.val.setEllipsize(TextUtils.TruncateAt.END);
        mc.val.setPadding(0, dp(6), 0, dp(2));
        mc.box.addView(mc.val);

        mc.sub = new TextView(this);
        mc.sub.setText("—");
        mc.sub.setTextColor(Color.parseColor(pal.textMuted));
        mc.sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        mc.sub.setSingleLine(true);
        mc.sub.setEllipsize(TextUtils.TruncateAt.END);
        mc.box.addView(mc.sub);

        return mc;
    }

    private Button makeButton(String text, String topHex, String botHex, String strokeHex,
                              String fgHex, int heightDp, int radiusDp) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(Color.parseColor(fgHex));
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        b.setTypeface(null, Typeface.BOLD);
        b.setGravity(Gravity.CENTER);
        b.setBackground(gradientCard(topHex, botHex, strokeHex, radiusDp));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(heightDp));
        b.setLayoutParams(lp);
        return b;
    }

    private GradientDrawable rounded(String fillHex, String strokeHex, int radiusDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(Color.parseColor(fillHex));
        gd.setCornerRadius(dp(radiusDp));
        gd.setStroke(dp(1), Color.parseColor(strokeHex));
        return gd;
    }

    private GradientDrawable gradientCard(String topHex, String botHex, String strokeHex, int radiusDp) {
        GradientDrawable gd = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{Color.parseColor(topHex), Color.parseColor(botHex)});
        gd.setCornerRadius(dp(radiusDp));
        gd.setStroke(dp(1), Color.parseColor(strokeHex));
        return gd;
    }

    private GradientDrawable circle(String hex) {
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.OVAL);
        gd.setColor(Color.parseColor(hex));
        return gd;
    }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    private File getPayloadDir() {
        return new File(getFilesDir(), "payload");
    }

    private void appendLog(String msg) {
        RootBridge.appendLocalLog(getAppLogFile(), msg);
        ui.post(() -> {
            if (isFinishing() || isDestroyed()) return;
            txtLog.append("• " + msg + "\n");
            logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
        });
    }

    private void setBadge(String text, String bgHex, String borderHex, String fgHex, String dotHex) {
        badgeStatus.setText(text);
        badgeStatus.setTextColor(Color.parseColor(fgHex));
        badgeBox.setBackground(rounded(bgHex, borderHex, 20));
        badgeDot.setBackground(circle(dotHex));
    }

    private void setMetric(View dot, TextView val, TextView sub,
                           String dotHex, String vText, String vHex, String sText) {
        dot.setBackground(circle(dotHex));
        val.setText(vText);
        val.setTextColor(Color.parseColor(vHex));
        sub.setText(sText);
    }

    private void probeChannelAndRefresh() {
        if (isFinishing() || isDestroyed()) return;
        new Thread(() -> {
            boolean rootOpen = RootBridge.isPortOpen(RootBridge.GL_PORT);
            ui.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                directRootActive = rootOpen;
                if (rootOpen) {
                    ui.removeCallbacks(shizukuWaitPollRunnable);
                    refreshStatus();
                } else {
                    checkAndBindShizuku();
                }
            });
        }).start();
    }

    @SuppressWarnings("deprecation")
    private void tryPullShizukuBinder() {
        if (pullingShizukuBinder || isFinishing() || isDestroyed()) return;
        pullingShizukuBinder = true;
        new Thread(() -> {
            IBinder pulled = null;
            try {
                Uri uri = Uri.parse("content://" + ShizukuProvider.MANAGER_APPLICATION_ID + ".shizuku");
                Bundle reply = getContentResolver().call(uri, ShizukuProvider.METHOD_GET_BINDER, null, new Bundle());
                if (reply != null) {
                    reply.setClassLoader(BinderContainer.class.getClassLoader());
                    BinderContainer bc = reply.getParcelable(ShizukuProvider.MANAGER_APPLICATION_ID + ".intent.extra.BINDER");
                    if (bc != null && bc.binder != null && bc.binder.pingBinder()) {
                        pulled = bc.binder;
                    }
                }
            } catch (Throwable ignored) {
            }
            if (pulled == null) {
                long now = System.currentTimeMillis();
                if (now - lastBinderRequestBroadcastMs >= 3500L) {
                    lastBinderRequestBroadcastMs = now;
                    try {
                        sendBroadcast(new Intent("rikka.shizuku.intent.action.REQUEST_BINDER")
                                .setPackage(ShizukuProvider.MANAGER_APPLICATION_ID));
                    } catch (Throwable ignored) {
                    }
                }
            }
            final IBinder found = pulled;
            ui.post(() -> {
                pullingShizukuBinder = false;
                if (isFinishing() || isDestroyed()) return;
                if (found != null) {
                    try {
                        if (!Shizuku.pingBinder()) {
                            Shizuku.onBinderReceived(found, getPackageName());
                            appendLog("已检测到 Shizuku 启动，正在自动连接...");
                        } else if (isForeground && !busy) {
                            probeChannelAndRefresh();
                        }
                    } catch (Throwable t) {
                        appendLog("同步 Shizuku 连接失败: " + t.getMessage());
                    }
                }
            });
        }).start();
    }

    private void checkAndBindShizuku() {
        if (isFinishing() || isDestroyed()) return;
        if (!Shizuku.pingBinder()) {
            tryPullShizukuBinder();
            refreshUiDisconnected();
            ui.removeCallbacks(shizukuWaitPollRunnable);
            if (isForeground && !busy) {
                ui.postDelayed(shizukuWaitPollRunnable, 1000L);
            }
            return;
        }
        ui.removeCallbacks(shizukuWaitPollRunnable);
        try {
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                setMetric(dotChannel, valChannel, subChannel, pal.warnDot, "等待授权", pal.warnFg, "请点击【始终允许】");
                setBadge("需要授权 Shizuku", pal.warnBg, pal.warnStroke, pal.warnFg, pal.warnDot);
                btnPrimary.setEnabled(true);
                btnPrimary.setText("授权使用 Shizuku");
                btnPrimary.setBackground(gradientCard("#D97706", "#B45309", "#F59E0B", 16));
                btnPrimary.setOnClickListener(v -> Shizuku.requestPermission(REQ_SHIZUKU));
                if (!permissionRequested) {
                    permissionRequested = true;
                    Shizuku.requestPermission(REQ_SHIZUKU);
                }
                return;
            }
        } catch (Throwable t) {
            refreshUiDisconnected();
            return;
        }
        permissionRequested = false;

        setMetric(dotChannel, valChannel, subChannel, pal.okDot, "Shizuku 就绪", pal.okFg, "正在连接 UserService...");
        if (bindingService && (System.currentTimeMillis() - bindingStartedAtMs) > 5000L) {
            bindingService = false;
        }
        if (worker == null && !bindingService) {
            bindingService = true;
            bindingStartedAtMs = System.currentTimeMillis();
            try {
                Shizuku.bindUserService(workerArgs, workerConn);
                if (isForeground) {
                    ui.removeCallbacks(shizukuWaitPollRunnable);
                    ui.postDelayed(shizukuWaitPollRunnable, 6000L);
                }
            } catch (Throwable t) {
                bindingService = false;
                bindingStartedAtMs = 0L;
                appendLog("绑定 Shizuku UserService 失败: " + t.getMessage());
                if (isForeground) {
                    ui.removeCallbacks(shizukuWaitPollRunnable);
                    ui.postDelayed(shizukuWaitPollRunnable, 3000L);
                }
            }
        } else if (worker != null) {
            refreshStatus();
        }
    }

    private void refreshUiDisconnected() {
        ui.removeCallbacks(progressPollRunnable);
        setMetric(dotChannel, valChannel, subChannel, pal.warnDot, "未启动", pal.warnFg, "需先通过 Shizuku 获取 shell");
        setMetric(dotGms, valGms, subGms, pal.textMuted, "待连接", pal.textSecondary, "等待通道就绪");
        setMetric(dotNet, valNet, subNet, pal.textMuted, "待连接", pal.textSecondary, "—");
        setMetric(dotVending, valVending, subVending, pal.textMuted, "待连接", pal.textSecondary, "—");

        setBadge("等待 Shizuku 启动", pal.warnBg, pal.warnStroke, pal.warnFg, pal.warnDot);
        btnPrimary.setEnabled(true);
        btnPrimary.setText("打开 Shizuku 并点击【启动】");
        btnPrimary.setBackground(gradientCard("#D97706", "#B45309", "#F59E0B", 16));
        txtHint.setText("冷启动需先点一次 Shizuku 启动；提权完成后本应用可直连 Root，不再依赖 Shizuku");
        btnPrimary.setOnClickListener(v -> {
            Intent it = getPackageManager().getLaunchIntentForPackage("moe.shizuku.privileged.api");
            if (it != null) {
                startActivity(it);
            } else {
                appendLog("未找到 Shizuku 应用，请先安装 Shizuku");
            }
        });
        btnSecondary.setEnabled(false);
        btnTertiary.setEnabled(false);
        btnRotate.setEnabled(false);
    }

    private void refreshStatus() {
        if (refreshing) return;
        final IShellWorker w = worker;
        refreshing = true;
        new Thread(() -> {
            boolean rootAttempted = false;
            boolean rootUsed = false;
            boolean workerAttempted = false;
            try {
                rootAttempted = RootBridge.isPortOpen(RootBridge.GL_PORT);
                JSONObject status = null;
                Exception rootError = null;
                if (rootAttempted) {
                    try {
                        status = RootBridge.getStatusDirectRoot(getPackageCodePath(), getPayloadDir());
                        rootUsed = true;
                    } catch (Exception e) {
                        rootError = e;
                    }
                }
                if (status == null && w != null) {
                    workerAttempted = true;
                    status = new JSONObject(w.getStatusJson(getPackageCodePath()));
                }
                if (status == null) {
                    if (rootError != null) throw rootError;
                    throw new IllegalStateException("没有可用的状态通道");
                }
                final JSONObject result = status;
                final boolean direct = rootUsed;
                ui.post(() -> {
                    refreshing = false;
                    if (isFinishing() || isDestroyed()) return;
                    directRootActive = direct;
                    applyStatus(result);
                });
            } catch (Exception e) {
                final boolean workerFailed = workerAttempted && e instanceof RemoteException;
                ui.post(() -> {
                    refreshing = false;
                    if (isFinishing() || isDestroyed()) return;
                    directRootActive = false;
                    if (workerFailed) {
                        worker = null;
                        bindingService = false;
                        bindingStartedAtMs = 0L;
                    }
                    appendLog("读取状态失败: " + e.getMessage());
                    showStatusError(e.getMessage() == null ? "未知错误" : e.getMessage());
                });
            }
        }).start();
    }

    private void showStatusError(String message) {
        cancelPendingAuto();
        recoverySessionActive = false;
        setBadge("状态读取失败", pal.errBg, pal.errStroke, pal.errFg, pal.errDot);
        btnPrimary.setEnabled(true);
        btnPrimary.setBackground(gradientCard("#2563EB", "#1D4ED8", "#60A5FA", 16));
        btnPrimary.setText("重试状态检查");
        btnPrimary.setOnClickListener(v -> {
            cancelPendingAuto();
            probeChannelAndRefresh();
        });
        btnSecondary.setEnabled(false);
        btnTertiary.setEnabled(false);
        btnRotate.setEnabled(false);
        txtHint.setText("状态读取失败：" + message);
    }

    private String getAppVersionName() {
        try {
            String vn = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            if (vn != null && !vn.isEmpty()) return vn;
        } catch (Exception ignored) {
        }
        return "1.2.8";
    }

    private static long parseLongSafe(String value, long fallback) {
        try {
            return Long.parseLong(value.trim());
        } catch (Exception ignored) {
            return fallback;
        }
    }

    private static String formatExpiryMs(long ms) {
        if (ms <= 0) return "未知";
        return new java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.US)
                .format(new java.util.Date(ms));
    }

    private static String shortVer(String full) {
        if (full == null || full.isEmpty()) return "未知";
        int idx = full.indexOf(' ');
        return idx > 0 ? full.substring(0, idx) : full;
    }

    private void launchPlayStore() {
        cancelPendingAuto();
        if (!isForeground) return;
        Intent it = getPackageManager().getLaunchIntentForPackage("com.android.vending");
        if (it != null) {
            startActivity(it);
        } else {
            appendLog("无法拉起 Google Play，请先点左下角【仅放行网络】检查");
        }
    }

    private void applyStatus(JSONObject j) {
        ui.removeCallbacks(progressPollRunnable);
        ui.removeCallbacks(shizukuWaitPollRunnable);
        String statusError = j.optString("error", "");
        if (!statusError.isEmpty()) {
            appendLog("读取状态失败: " + statusError);
            showStatusError(statusError);
            return;
        }

        String channel = j.optString("channel", "shizuku");
        boolean rootOpen = j.optBoolean("rootPortOpen", false);
        boolean mounted = j.optBoolean("gmsMounted", false);
        String gmsVer = shortVer(j.optString("gmsVersion", ""));
        String vendVer = shortVer(j.optString("vendingVersion", ""));
        String cacheCnt = j.optString("vendingCacheCount", "0");
        boolean glReady = j.optBoolean("glReady", false);
        boolean gmsSysReady = j.optBoolean("gmsSysReady", false);
        boolean backupReady = j.optBoolean("checkinBackupReady", false);
        boolean accountBackupFlag = j.optBoolean("accountBackupReady", false);
        boolean wl = j.optBoolean("whitelisted", false);
        boolean gmsRestricted = j.optBoolean("gmsRestricted", false);
        boolean playRestricted = j.optBoolean("playRestricted", false);
        String androidId = j.optString("androidId", "");
        String uncertStatus = j.optString("uncertifiedStatus", "unknown");
        long uncertExpiryMs = parseLongSafe(j.optString("uncertifiedExpiryMs", "0"), 0L);
        boolean graceValid = "1".equals(uncertStatus)
                && uncertExpiryMs >= System.currentTimeMillis() + GRACE_ROTATE_MARGIN_MS;
        currentAndroidId = androidId;
        boolean lockActive = j.optBoolean("lockActive", false);
        boolean compatOk = j.optBoolean("compatOk", false);
        String state = j.optString("restoreState", "");
        String postTail = j.optString("postLogTail", "");
        String model = j.optString("model", "");
        String sdk = j.optString("sdk", "");
        String kernel = j.optString("kernel", "");

        String summary = "STATE ch=" + channel + " root=" + rootOpen + " mounted=" + mounted
                + " gmsRes=" + gmsRestricted + " playRes=" + playRestricted
                + " aid=" + (androidId.isEmpty() ? "0" : androidId)
                + " uncert=" + uncertStatus + " exp=" + uncertExpiryMs + " grace=" + graceValid + " wl=" + wl;
        if (!summary.equals(lastLoggedSummary)) {
            lastLoggedSummary = summary;
            RootBridge.appendLocalLog(getAppLogFile(), summary);
        }

        ui.removeCallbacks(accountReadyPollRunnable);
        if ("root_direct".equals(channel) || rootOpen) {
            setMetric(dotChannel, valChannel, subChannel, pal.okDot, "Root 直连", pal.okFg, ":34567 已就绪 · 免 Shizuku");
        } else {
            setMetric(dotChannel, valChannel, subChannel, pal.okDot, "Shizuku", pal.okFg, "uid=2000 (shell)");
        }

        boolean netBlocked = gmsRestricted || playRestricted;
        boolean verified = j.optBoolean("unblockVerified", false);
        boolean accountReady = j.optBoolean("accountReady", false);
        boolean missingId = (androidId.isEmpty() || "0".equals(androidId)) && !verified;

        if (mounted) {
            setMetric(dotGms, valGms, subGms, pal.okDot, "已系统级挂载", pal.okFg,
                    "GMS " + gmsVer + (backupReady ? " · ID已备份" : "") + (accountBackupFlag ? " · 账号已备份" : ""));
            if (netBlocked) {
                setMetric(dotNet, valNet, subNet, pal.warnDot, "HAware 受限", pal.warnFg, "正在准备自动放行");
            } else if (missingId) {
                setMetric(dotNet, valNet, subNet, pal.warnDot, "待 Checkin", pal.warnFg, "缺少 GSF android_id");
            } else if (!graceValid) {
                String detail = "status=" + uncertStatus
                        + (uncertExpiryMs > 0 ? " · 至 " + formatExpiryMs(uncertExpiryMs) : "");
                setMetric(dotNet, valNet, subNet, pal.warnDot, "认证宽限失效", pal.warnFg, detail);
            } else {
                String shortId = androidId.length() > 10
                        ? androidId.substring(0, 6) + "…" + androidId.substring(androidId.length() - 4)
                        : androidId;
                setMetric(dotNet, valNet, subNet, pal.okDot, "认证宽限有效", pal.okFg,
                        "至 " + formatExpiryMs(uncertExpiryMs) + " · " + shortId);
            }
            setMetric(dotVending, valVending, subVending,
                    wl ? pal.okDot : pal.warnDot,
                    vendVer,
                    wl ? pal.okFg : pal.warnFg,
                    (wl ? "白名单就绪" : "待补白名单") + " · " + cacheCnt + " 分包缓存");
        } else {
            setMetric(dotGms, valGms, subGms, pal.warnDot, "未挂载", pal.warnFg,
                    (gmsSysReady && glReady) ? "本地资源与提权模块就绪" : "缺少 gl_sdy 或 gms_sys");
            setMetric(dotNet, valNet, subNet, pal.textMuted, "待恢复", pal.textSecondary,
                    backupReady ? "含 GSF ID 离线备份" : "挂载后自动放行");
            setMetric(dotVending, valVending, subVending, pal.textMuted, "待挂载", pal.textSecondary,
                    cacheCnt + " 个离线缓存包");
        }

        if (returnedFromRescan && (mounted || postTail.contains("POST_RESCAN_DONE"))) {
            returnedFromRescan = false;
            if (!postTail.isEmpty()) {
                appendLog("--- 最近重扫日志 ---\n" + postTail.trim());
            }
        }

        if (!compatOk) {
            // Distinguish "confirmed mismatch" from "identity unknown" (partial output).
            boolean identityKnown = !model.isEmpty() && !sdk.isEmpty() && !kernel.isEmpty();
            if (identityKnown) {
                setBadge("设备或内核不兼容", pal.errBg, pal.errStroke, pal.errFg, pal.errDot);
                btnPrimary.setEnabled(false);
                btnPrimary.setText("已拦截：内核不匹配");
                btnSecondary.setEnabled(false);
                btnTertiary.setEnabled(false);
                btnRotate.setEnabled(false);
                txtHint.setText("仅支持 ROD-W19 / SDK 34 / " + RootBridge.EXPECTED_KERNEL + "（当前 " + model + " / " + kernel + "）");
                return;
            } else {
                // Identity unknown (partial status read) — warn but allow retry.
                // Integration fix: do not fall through into the auto/manual action
                // flow with an unknown identity; disable actions (refresh stays
                // available) unless a lock is already active (handled below).
                setBadge("状态读取不完整", pal.warnBg, pal.warnStroke, pal.warnFg, pal.warnDot);
                txtHint.setText("状态读取不完整（model/sdk/kernel 缺失），请点「刷新」重试");
                if (!lockActive) {
                    btnPrimary.setEnabled(false);
                    btnSecondary.setEnabled(false);
                    btnTertiary.setEnabled(false);
                    btnRotate.setEnabled(false);
                    return;
                }
            }
        }

        if (lockActive) {
            recoverySessionActive = true;
            updateProgressState(state, true);
            setBadge("后台恢复执行中 (" + state + ")", pal.infoBg, pal.infoStroke, pal.infoFg, pal.infoDot);
            btnPrimary.setEnabled(false);
            btnPrimary.setText("恢复进行中，完成后将自动就绪...");
            btnSecondary.setEnabled(false);
            btnTertiary.setEnabled(false);
            btnRotate.setEnabled(false);
            if (isForeground) {
                ui.postDelayed(progressPollRunnable, 900);
            }
            return;
        }

        btnSecondary.setEnabled(true);
        btnTertiary.setEnabled(true);
        btnRotate.setEnabled(true);
        btnSecondary.setOnClickListener(v -> {
            cancelPendingAuto();
            triggerAction("unblock_only", "执行 HAware 网络放行与 Checkin 校验（不重载桌面）...");
        });
        btnTertiary.setOnClickListener(v -> {
            cancelPendingAuto();
            triggerAction("grant_perms", "同步新版 Play 离线缓存并补全权限与白名单...");
        });

        if (mounted) {
            if (netBlocked || missingId) {
                setBadge(netBlocked ? "HAware 网络受限 · 正在放行" : "Checkin 待同步 · 正在处理",
                        pal.warnBg, pal.warnStroke, pal.warnFg, pal.warnDot);
                btnPrimary.setEnabled(true);
                btnPrimary.setBackground(gradientCard("#D97706", "#B45309", "#F59E0B", 16));
                if (!autoFlowTriggered && isForeground) {
                    autoFlowTriggered = true;
                    txtHint.setText("检测到网络或 Checkin 未就绪，2 秒后自动放行（点按钮可取消）");
                    btnPrimary.setOnClickListener(v -> {
                        cancelPendingAuto();
                        btnPrimary.setText("立即放行网络并同步 Checkin");
                        btnPrimary.setOnClickListener(vv -> triggerAction("unblock_only", "执行 HAware 网络放行与 Checkin 校验..."));
                        txtHint.setText("已取消自动执行，可随时手动点击放行");
                    });
                    scheduleAutoAction("即将自动放行网络 (点此取消)...", 1800,
                            () -> triggerAction("unblock_only", "自动执行 HAware 网络放行与 Checkin 校验..."));
                } else {
                    btnPrimary.setText("立即放行网络并同步 Checkin");
                    btnPrimary.setOnClickListener(v -> triggerAction("unblock_only", "执行 HAware 网络放行与 Checkin 校验..."));
                    txtHint.setText("请点击上方按钮完成 HAware 放行与 Checkin");
                }
            } else if (!accountReady) {
                // Readiness gate: recovery chain finished (unblock VERIFIED) but the post-rescan
                // system_server is still booting (heavy GMS registration) — account service not up yet.
                setBadge("系统服务就绪中…", pal.infoBg, pal.infoStroke, pal.infoFg, pal.infoDot);
                btnPrimary.setEnabled(false);
                btnPrimary.setText("系统服务就绪中…");
                txtHint.setText("恢复链已完成，账号服务仍在启动（约数分钟）；就绪后将自动提示可打开 Play");
                // M14: Schedule periodic refresh (~10s) so UI auto-transitions when account service comes up.
                ui.removeCallbacks(accountReadyPollRunnable);
                ui.postDelayed(accountReadyPollRunnable, 10000);
            } else if (!graceValid) {
                setBadge("认证宽限已过期 / 未认证", pal.warnBg, pal.warnStroke, pal.warnFg, pal.warnDot);
                recoverySessionActive = false;
                btnPrimary.setEnabled(true);
                btnPrimary.setBackground(gradientCard("#D97706", "#B45309", "#F59E0B", 16));
                if (!autoFlowTriggered && isForeground) {
                    autoFlowTriggered = true;
                    txtHint.setText("检测到认证宽限已过期或未生效，2 秒后自动校验并按需换新 GSF ID（不清数据/账号，点此取消）");
                    btnPrimary.setText("即将自动刷新认证宽限 (点此取消)...");
                    btnPrimary.setOnClickListener(v -> {
                        cancelPendingAuto();
                        btnPrimary.setText("一键刷新认证宽限");
                        btnPrimary.setOnClickListener(vv -> triggerAction("rotate_grace",
                                "检测到未认证，正在校验并按需换新 GSF ID、重新 Checkin..."));
                        txtHint.setText("已取消自动刷新，可随时点击按钮刷新认证宽限");
                    });
                    scheduleAutoAction("即将自动换新 GSF ID (点此取消)...", 1800,
                            () -> triggerAction("rotate_grace", "认证宽限失效，自动校验并按需换新 GSF ID 并重新 Checkin..."));
                } else {
                    btnPrimary.setText("一键刷新认证宽限");
                    btnPrimary.setOnClickListener(v -> triggerAction("rotate_grace",
                            "检测到未认证，正在校验并按需换新 GSF ID、重新 Checkin..."));
                    txtHint.setText("点击按钮自动校验并按需换新 GSF ID 并重新 Checkin，获取约 25 小时认证宽限（不清数据/账号）");
                }
            } else {
                // Re-arm auto refresh for the next expiry while this Activity stays alive.
                autoFlowTriggered = false;
                setBadge("Google Play 可用 · 临时宽限", pal.okBg, pal.okStroke, pal.okFg, pal.okDot);
                if (recoverySessionActive) {
                    updateProgressState("DONE", false);
                }
                btnPrimary.setEnabled(true);
                btnPrimary.setBackground(gradientCard("#059669", "#047857", "#34D399", 16));
                if (recoverySessionActive && !autoPlayLaunchScheduled && isForeground) {
                    autoPlayLaunchScheduled = true;
                    recoverySessionActive = false;
                    txtHint.setText("✓ 已全部就绪！认证宽限至 " + formatExpiryMs(uncertExpiryMs)
                            + "，2.5 秒后自动打开 Google Play（点按钮可留在本页）");
                    btnPrimary.setOnClickListener(v -> {
                        cancelPendingAuto();
                        btnPrimary.setText("打开 Google Play 商店");
                        btnPrimary.setOnClickListener(vv -> launchPlayStore());
                        txtHint.setText("✓ 已全部完成，随时点击打开 Google Play 商店");
                    });
                    scheduleAutoAction("✓ 全部完成 · 即将打开 Play 商店 (点此留在本页)", 2500, this::launchPlayStore);
                } else {
                    btnPrimary.setText("打开 Google Play 商店");
                    txtHint.setText("认证宽限有效至 " + formatExpiryMs(uncertExpiryMs)
                            + "；到期前应用会自动换新 GSF ID，也可点下方【换新认证宽限】立即刷新");
                    btnPrimary.setOnClickListener(v -> launchPlayStore());
                }
            }
        } else {
            setBadge("待恢复（开机后 1 次即可）", pal.infoBg, pal.infoStroke, pal.infoFg, pal.infoDot);
            btnRotate.setEnabled(false);
            btnPrimary.setEnabled(true);
            btnPrimary.setBackground(gradientCard("#2563EB", "#1D4ED8", "#60A5FA", 16));
            if (gmsSysReady && glReady && !autoFlowTriggered && isForeground) {
                autoFlowTriggered = true;
                txtHint.setText("冷启动自动恢复将在 2 秒后开始（点按钮可取消；会短暂重载桌面约 25 秒）");
                btnPrimary.setOnClickListener(v -> {
                    cancelPendingAuto();
                    btnPrimary.setText("一键恢复 Google 服务");
                    btnPrimary.setOnClickListener(vv -> triggerAction("restore_full",
                            "开始恢复：GhostLock 提权 -> 挂载 -> 单次桌面重载..."));
                    txtHint.setText("已取消自动恢复，点击上方按钮可随时手动开始");
                });
                scheduleAutoAction("即将自动恢复 Google 服务 (点此取消)...", 2000,
                        () -> triggerAction("restore_full", "自动开始恢复：GhostLock 提权 -> 挂载 -> 单次桌面重载..."));
            } else {
                btnPrimary.setText("一键恢复 Google 服务");
                txtHint.setText("将进行 1 次提权并短暂重载桌面约 25 秒，完成后会自动弹回并提示完成");
                btnPrimary.setOnClickListener(v -> triggerAction("restore_full",
                        "开始恢复：GhostLock 提权 -> 挂载 -> 单次桌面重载（完成后将自动返回）..."));
            }
        }
    }

    private void triggerAction(String action, String startMsg) {
        if (busy) return;
        cancelPendingAuto();
        final IShellWorker w = worker;
        busy = true;
        if ("restore_full".equals(action)) {
            recoverySessionActive = true;
            showProgressCard("① 正在提权并准备系统挂载...", 20);
        } else if ("unblock_only".equals(action) || "rotate_grace".equals(action)) {
            recoverySessionActive = true;
            autoPlayLaunchScheduled = false;
            showProgressCard("正在放行 HAware 网络并刷新认证宽限...", 55);
        }
        btnPrimary.setEnabled(false);
        btnSecondary.setEnabled(false);
        btnTertiary.setEnabled(false);
        btnRotate.setEnabled(false);
        appendLog(startMsg);

        new Thread(() -> {
            final boolean rootNow = RootBridge.isPortOpen(RootBridge.GL_PORT);
            try {
                String res;
                if (rootNow) {
                    res = RootBridge.runActionDirectRoot(action, getPackageCodePath(), getPayloadDir());
                } else if (w != null) {
                    res = w.runAction(action, getPackageCodePath());
                } else {
                    res = "ERR: 控制通道未就绪，请先启动 Shizuku 或刷新状态";
                }
                final String safeRes = (res == null) ? "" : res.trim();
                ui.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    busy = false;
                    appendLog(safeRes.isEmpty() ? "(无输出)" : safeRes);
                    if ("RESCAN_STARTED".equals(safeRes)) {
                        showProgressCard("③ 正在等待系统框架重载完成...", 50);
                        setBadge("框架重载与 Play 恢复中（完成后自动返回）", pal.infoBg, pal.infoStroke, pal.infoFg, pal.infoDot);
                        if (isForeground) {
                            ui.postDelayed(progressPollRunnable, 2000);
                        }
                    } else if ("ALREADY_MOUNTED".equals(safeRes)) {
                        recoverySessionActive = false;
                        progressCard.setVisibility(View.GONE);
                        btnRotate.setEnabled(true);
                        probeChannelAndRefresh();
                    } else if (safeRes.startsWith("ERR:") || safeRes.startsWith("BUSY:")) {
                        recoverySessionActive = false;
                        updateProgressState("FAILED", false);
                        setBadge("操作未完成 · 请查看日志", pal.errBg, pal.errStroke, pal.errFg, pal.errDot);
                        btnPrimary.setEnabled(true);
                        btnSecondary.setEnabled(true);
                        btnTertiary.setEnabled(true);
                        btnRotate.setEnabled(true);
                        autoPlayLaunchScheduled = false;
                        probeChannelAndRefresh();
                    } else {
                        probeChannelAndRefresh();
                    }
                });
            } catch (Exception e) {
                ui.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    busy = false;
                    recoverySessionActive = false;
                    autoPlayLaunchScheduled = false;
                    if (!rootNow && w != null && e instanceof RemoteException) {
                        worker = null;
                        bindingService = false;
                        bindingStartedAtMs = 0L;
                    }
                    updateProgressState("FAILED", false);
                    setBadge("操作未完成 · 请查看日志", pal.errBg, pal.errStroke, pal.errFg, pal.errDot);
                    btnPrimary.setEnabled(true);
                    btnSecondary.setEnabled(true);
                    btnTertiary.setEnabled(true);
                    btnRotate.setEnabled(true);
                    String msg = e.getMessage();
                    if (e instanceof android.os.DeadObjectException
                            || msg != null && msg.contains("Connection reset")
                            || msg != null && msg.contains("SocketTimeout")) {
                        appendLog("连接重置（若桌面正在重载属正常现象）: " + msg);
                    } else {
                        appendLog("操作失败（若桌面正在重载属正常现象）: " + msg);
                    }
                    if (isForeground) {
                        probeChannelAndRefresh();
                    }
                });
            }
        }).start();
    }
}
