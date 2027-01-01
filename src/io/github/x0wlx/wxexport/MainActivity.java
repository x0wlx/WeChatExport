package io.github.x0wlx.wxexport;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.app.Dialog;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.StateSet;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.view.animation.LinearInterpolator;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.DatePicker;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 模块主界面（纯原生零依赖 Material 3 极简风格 · 微信绿 Seed 色板 · Edge-to-Edge）
 */
public class MainActivity extends Activity {

    private static final String PREFS = "wxexport_status";
    private static final Typeface TF_MEDIUM = Typeface.create("sans-serif-medium", Typeface.NORMAL);

    // MD3 语义色 Token（由 res/values/colors.xml 与 res/values-night/colors.xml 注入）
    private int cSurface, cSurfaceContainer, cSurfaceContainerHigh;
    private int cPrimary, cOnPrimary, cPrimaryContainer, cOnPrimaryContainer;
    private int cErrorContainer, cOnErrorContainer;
    private int cOnSurface, cOnSurfaceVariant, cOutline, cOutlineVariant;
    private int cHeroStripBg, cHeroStripFg, cRipple, cRippleOnPrimary;

    // 主界面组件
    private LinearLayout rootShell, contentBox;
    private LinearLayout heroCard, heroPathStrip, btnExport;
    private ImageView ivHeroIcon, ivCopyPath, ivExport;
    private TextView tvVerWarn, tvStage, tvTime, tvDetail, tvSaveInfo, tvExport;
    private TextView tvScope, tvDateAction;
    private LinearLayout btnStartDateWrap, btnEndDateWrap;
    private ImageView ivStartDate, ivEndDate;
    private TextView tvStartDate, tvEndDate;
    private WavyProgressBar wavyProgress;
    private Md3Switch swWantImages;

    // 底部日志抽屉（ModalBottomSheet 模拟）
    private Dialog logSheetDialog;
    private TextView tvSheetLog;
    private ScrollView svSheetLog;

    private BroadcastReceiver rx;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private long lastSeen = 0;
    private long exportRequestedAt = 0;
    private boolean wasExporting = false;
    private String currentCopyPath = "";
    private String currentRawLog = "";

    private String startDay = "";
    private String endDay = "";

    private final List<ContactItem> contacts = new ArrayList<ContactItem>();
    private final Set<String> selectedTalkers = new LinkedHashSet<String>();

    private static class ContactItem {
        final String talker;
        final String name;
        final int count;

        ContactItem(String talker, String name, int count) {
            this.talker = talker;
            this.name = name;
            this.count = count;
        }
    }

    private final Runnable pingLoop = new Runnable() {
        @Override
        public void run() {
            Status.pingWeChat(MainActivity.this);
            render();
            handler.postDelayed(this, 2000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        loadThemeTokens();
        restoreState(savedInstanceState);
        setContentView(buildView());
        setupEdgeToEdge();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            applySystemBarAppearance();
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putLong("last_seen_ms", lastSeen);
    }

    private void loadThemeTokens() {
        cSurface = getColor(R.color.md3_surface);
        cSurfaceContainer = getColor(R.color.md3_surface_container);
        cSurfaceContainerHigh = getColor(R.color.md3_surface_container_high);

        cPrimary = getColor(R.color.md3_primary);
        cOnPrimary = getColor(R.color.md3_on_primary);
        cPrimaryContainer = getColor(R.color.md3_primary_container);
        cOnPrimaryContainer = getColor(R.color.md3_on_primary_container);

        cErrorContainer = getColor(R.color.md3_error_container);
        cOnErrorContainer = getColor(R.color.md3_on_error_container);

        cOnSurface = getColor(R.color.md3_on_surface);
        cOnSurfaceVariant = getColor(R.color.md3_on_surface_variant);
        cOutline = getColor(R.color.md3_outline);
        cOutlineVariant = getColor(R.color.md3_outline_variant);

        cHeroStripBg = getColor(R.color.md3_hero_strip_bg);
        cHeroStripFg = getColor(R.color.md3_hero_strip_fg);
        cRipple = getColor(R.color.md3_ripple);
        cRippleOnPrimary = getColor(R.color.md3_ripple_on_primary);
    }

    private boolean isNightMode() {
        int mode = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return mode == Configuration.UI_MODE_NIGHT_YES;
    }

    private void setupEdgeToEdge() {
        try {
            Window w = getWindow();
            w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
            w.setStatusBarColor(Color.TRANSPARENT);
            w.setNavigationBarColor(Color.TRANSPARENT);
            if (Build.VERSION.SDK_INT >= 29) {
                w.setNavigationBarContrastEnforced(false);
            }
            if (Build.VERSION.SDK_INT >= 30) {
                w.setDecorFitsSystemWindows(false);
            }
            applySystemBarAppearance();
            w.getDecorView().post(new Runnable() {
                @Override
                public void run() {
                    applySystemBarAppearance();
                }
            });
        } catch (Throwable ignored) {
        }
    }

    private void applySystemBarAppearance() {
        try {
            Window w = getWindow();
            boolean night = isNightMode();
            if (Build.VERSION.SDK_INT >= 30) {
                WindowInsetsController ctrl = w.getInsetsController();
                if (ctrl != null) {
                    int lightMask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                            | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                    ctrl.setSystemBarsAppearance(night ? 0 : lightMask, lightMask);
                }
            } else {
                View decor = w.getDecorView();
                int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
                if (!night) {
                    flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                    if (Build.VERSION.SDK_INT >= 27) {
                        flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                    }
                }
                decor.setSystemUiVisibility(flags);
            }
        } catch (Throwable ignored) {
        }
    }

    private void restoreState(Bundle savedInstanceState) {
        SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
        parseContacts(sp.getString("contacts_tsv", ""));
        Set<String> saved = sp.getStringSet("selected_talkers", null);
        selectedTalkers.clear();
        if (saved != null) selectedTalkers.addAll(saved);
        startDay = str(sp.getString("start_day", ""));
        endDay = str(sp.getString("end_day", ""));
        // 深浅色切换/旋转触发 Activity 重建时，保留最近挂载心跳时间，避免闪现「未检测到」
        long spSeen = sp.getLong("last_seen_ms", 0);
        long stateSeen = savedInstanceState != null ? savedInstanceState.getLong("last_seen_ms", 0) : 0;
        lastSeen = Math.max(spSeen, stateSeen);
    }

    private void saveSelection() {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putStringSet("selected_talkers", new HashSet<String>(selectedTalkers))
                .apply();
    }

    private void saveDates() {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString("start_day", startDay)
                .putString("end_day", endDay)
                .apply();
    }

    private boolean isWeChatLive() {
        return lastSeen > 0 && System.currentTimeMillis() - lastSeen < 12000;
    }

    private void parseContacts(String tsv) {
        contacts.clear();
        if (tsv == null || tsv.length() == 0) return;
        for (String line : tsv.split("\n")) {
            if (line.length() == 0) continue;
            String[] p = line.split("\t");
            if (p.length < 3) continue;
            int cnt = 0;
            try {
                cnt = Integer.parseInt(p[2].trim());
            } catch (Throwable ignored) {
            }
            contacts.add(new ContactItem(p[0], p[1], cnt));
        }
    }

    private void copyToClipboard(String label, String text, String toastMsg) {
        if (text == null || text.trim().length() == 0) {
            Toast.makeText(this, "暂无可复制的内容", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText(label, text));
                Toast.makeText(this, toastMsg, Toast.LENGTH_SHORT).show();
            }
        } catch (Throwable ignored) {
        }
    }

    private String getAppVersionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Throwable ignored) {
            return Status.MODULE_VER;
        }
    }

    private View buildView() {
        rootShell = new LinearLayout(this);
        rootShell.setOrientation(LinearLayout.VERTICAL);
        rootShell.setBackgroundColor(cSurface);
        if (Build.VERSION.SDK_INT >= 29) {
            rootShell.setForceDarkAllowed(false);
        }

        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);

        contentBox = new LinearLayout(this);
        contentBox.setOrientation(LinearLayout.VERTICAL);
        contentBox.setPadding(dp(20), dp(14), dp(20), dp(16));

        // ============================================================
        // 1. 顶部极简导航栏（大标题 + 小版本号 + 终端/刷新图标按钮）
        // ============================================================
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(dp(2), dp(8), 0, dp(18));

        LinearLayout titleWrap = new LinearLayout(this);
        titleWrap.setOrientation(LinearLayout.HORIZONTAL);
        titleWrap.setGravity(Gravity.BOTTOM);

        TextView tvTitle = new TextView(this);
        tvTitle.setText("微信聊天记录导出");
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        tvTitle.setTypeface(TF_MEDIUM);
        tvTitle.setTextColor(cOnSurface);
        titleWrap.addView(tvTitle);

        TextView tvVerTag = new TextView(this);
        tvVerTag.setText("v" + getAppVersionName());
        tvVerTag.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tvVerTag.setTypeface(Typeface.MONOSPACE);
        tvVerTag.setTextColor(cOnSurfaceVariant);
        tvVerTag.setPadding(dp(8), 0, 0, dp(3));
        titleWrap.addView(tvVerTag);

        topBar.addView(titleWrap, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        ImageView btnLog = makeCircleIconButton(R.drawable.ic_terminal, cOnSurfaceVariant, "运行日志");
        btnLog.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showLogBottomSheet();
            }
        });
        LinearLayout.LayoutParams logBtnLp = new LinearLayout.LayoutParams(dp(42), dp(42));
        logBtnLp.rightMargin = dp(4);
        topBar.addView(btnLog, logBtnLp);

        ImageView btnRefresh = makeCircleIconButton(R.drawable.ic_refresh, cOnSurfaceVariant, "刷新状态");
        btnRefresh.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Status.pingWeChat(MainActivity.this);
                Status.requestContacts(MainActivity.this);
                Toast.makeText(MainActivity.this, "已刷新挂载状态与联系人", Toast.LENGTH_SHORT).show();
                render();
            }
        });
        topBar.addView(btnRefresh, new LinearLayout.LayoutParams(dp(42), dp(42)));
        contentBox.addView(topBar);

        // 版本不一致提醒横幅（仅在微信进程运行旧版 Hook 时显示）
        tvVerWarn = new TextView(this);
        tvVerWarn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tvVerWarn.setTypeface(TF_MEDIUM);
        tvVerWarn.setTextColor(cOnErrorContainer);
        tvVerWarn.setLineSpacing(0f, 1.35f);
        tvVerWarn.setPadding(dp(16), dp(12), dp(16), dp(12));
        GradientDrawable warnBg = new GradientDrawable();
        warnBg.setColor(cErrorContainer);
        warnBg.setCornerRadius(dp(18));
        tvVerWarn.setBackground(warnBg);
        LinearLayout.LayoutParams warnLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        warnLp.bottomMargin = dp(14);
        tvVerWarn.setVisibility(View.GONE);
        contentBox.addView(tvVerWarn, warnLp);

        // ============================================================
        // 2. Hero 状态大卡（24dp 圆角，无边框无阴影，支持 MD3 Expressive 波浪进度条）
        // ============================================================
        heroCard = new LinearLayout(this);
        heroCard.setOrientation(LinearLayout.VERTICAL);
        heroCard.setPadding(dp(20), dp(16), dp(20), dp(16));
        heroCard.setElevation(0f);

        LinearLayout heroTop = new LinearLayout(this);
        heroTop.setOrientation(LinearLayout.HORIZONTAL);
        heroTop.setGravity(Gravity.TOP);

        ivHeroIcon = new ImageView(this);
        ivHeroIcon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        LinearLayout.LayoutParams heroIconLp = new LinearLayout.LayoutParams(dp(26), dp(26));
        heroIconLp.topMargin = dp(1);
        heroIconLp.rightMargin = dp(12);
        heroTop.addView(ivHeroIcon, heroIconLp);

        LinearLayout heroTextCol = new LinearLayout(this);
        heroTextCol.setOrientation(LinearLayout.VERTICAL);

        LinearLayout heroTitleRow = new LinearLayout(this);
        heroTitleRow.setOrientation(LinearLayout.HORIZONTAL);
        heroTitleRow.setGravity(Gravity.CENTER_VERTICAL);

        tvStage = new TextView(this);
        tvStage.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17.5f);
        tvStage.setTypeface(TF_MEDIUM);
        heroTitleRow.addView(tvStage, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        tvTime = new TextView(this);
        tvTime.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tvTime.setTypeface(TF_MEDIUM);
        tvTime.setFontFeatureSettings("tnum");
        tvTime.setAlpha(0.8f);
        heroTitleRow.addView(tvTime);
        heroTextCol.addView(heroTitleRow);

        // MD3 Expressive 波浪进度条（仅在导出进行中显示）
        wavyProgress = new WavyProgressBar(this);
        wavyProgress.setVisibility(View.GONE);
        LinearLayout.LayoutParams wpLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(14));
        wpLp.topMargin = dp(10);
        wpLp.bottomMargin = dp(6);
        heroTextCol.addView(wavyProgress, wpLp);

        tvDetail = new TextView(this);
        tvDetail.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tvDetail.setFontFeatureSettings("tnum");
        tvDetail.setLineSpacing(0f, 1.35f);
        tvDetail.setAlpha(0.88f);
        tvDetail.setPadding(0, dp(4), 0, 0);
        heroTextCol.addView(tvDetail);

        heroTop.addView(heroTextCol, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        heroCard.addView(heroTop);

        // Hero 底部中性路径条（单行中间省略 + 点击复制完整路径）
        heroPathStrip = new LinearLayout(this);
        heroPathStrip.setOrientation(LinearLayout.HORIZONTAL);
        heroPathStrip.setGravity(Gravity.CENTER_VERTICAL);
        heroPathStrip.setPadding(dp(12), dp(10), dp(6), dp(10));
        GradientDrawable stripBg = new GradientDrawable();
        stripBg.setColor(cHeroStripBg);
        stripBg.setCornerRadius(dp(12));
        heroPathStrip.setBackground(stripBg);

        tvSaveInfo = new TextView(this);
        tvSaveInfo.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tvSaveInfo.setSingleLine(true);
        tvSaveInfo.setMaxLines(1);
        tvSaveInfo.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        tvSaveInfo.setIncludeFontPadding(false);
        tvSaveInfo.setTextColor(cHeroStripFg);
        heroPathStrip.addView(tvSaveInfo, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        ivCopyPath = makeCircleIconButton(R.drawable.ic_copy, cHeroStripFg, "复制路径");
        ivCopyPath.setPadding(dp(6), dp(6), dp(6), dp(6));
        ivCopyPath.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                copyToClipboard("WeChatExportPath", currentCopyPath, "已复制完整路径");
            }
        });
        LinearLayout.LayoutParams copyLp = new LinearLayout.LayoutParams(dp(30), dp(30));
        copyLp.leftMargin = dp(6);
        heroPathStrip.addView(ivCopyPath, copyLp);

        LinearLayout.LayoutParams stripLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        stripLp.topMargin = dp(10);
        heroCard.addView(heroPathStrip, stripLp);

        LinearLayout.LayoutParams heroLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        heroLp.bottomMargin = dp(16);
        contentBox.addView(heroCard, heroLp);

        // ============================================================
        // 3. 原生列表式配置区（24dp 圆角 surfaceContainer，无边框无阴影）
        // ============================================================
        LinearLayout configGroup = new LinearLayout(this);
        configGroup.setOrientation(LinearLayout.VERTICAL);
        configGroup.setElevation(0f);
        GradientDrawable cfgBg = new GradientDrawable();
        cfgBg.setColor(cSurfaceContainer);
        cfgBg.setCornerRadius(dp(24));
        configGroup.setBackground(cfgBg);

        // 行 1：导出对象（整行可点击，上下 20dp 统一节奏，标题与副标题 4dp）
        LinearLayout scopeRow = new LinearLayout(this);
        scopeRow.setOrientation(LinearLayout.HORIZONTAL);
        scopeRow.setGravity(Gravity.CENTER_VERTICAL);
        scopeRow.setPadding(dp(20), dp(20), dp(16), dp(20));
        scopeRow.setClickable(true);
        scopeRow.setFocusable(true);
        scopeRow.setBackground(makeTopRoundedRipple(24));
        scopeRow.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (contacts.isEmpty()) {
                    if (!isWeChatLive()) {
                        Status.pingWeChat(MainActivity.this);
                        Toast.makeText(MainActivity.this, "未检测到微信运行，请先打开微信后再试", Toast.LENGTH_SHORT).show();
                    } else {
                        Status.requestContacts(MainActivity.this);
                        Toast.makeText(MainActivity.this, "正在向微信拉取联系人列表，请稍候再点…", Toast.LENGTH_SHORT).show();
                    }
                } else {
                    showContactPicker();
                }
            }
        });

        LinearLayout scopeTextCol = new LinearLayout(this);
        scopeTextCol.setOrientation(LinearLayout.VERTICAL);

        TextView lblScope = new TextView(this);
        lblScope.setText("导出对象");
        lblScope.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        lblScope.setTypeface(TF_MEDIUM);
        lblScope.setTextColor(cOnSurface);
        scopeTextCol.addView(lblScope);

        tvScope = new TextView(this);
        tvScope.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tvScope.setTextColor(cOnSurfaceVariant);
        tvScope.setPadding(0, dp(4), dp(8), 0);
        scopeTextCol.addView(tvScope);
        scopeRow.addView(scopeTextCol, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        ImageView ivArrow = new ImageView(this);
        ivArrow.setImageResource(R.drawable.ic_chevron_right);
        ivArrow.setColorFilter(cOnSurfaceVariant, PorterDuff.Mode.SRC_IN);
        scopeRow.addView(ivArrow, new LinearLayout.LayoutParams(dp(22), dp(22)));
        configGroup.addView(scopeRow);

        configGroup.addView(makeInsetDivider());

        // 行 2：时间范围（按天）+ 标题右侧单槽位（全部时间 / 重置）+ 两枚胶囊中间带「—」连接符
        LinearLayout dateSection = new LinearLayout(this);
        dateSection.setOrientation(LinearLayout.VERTICAL);
        dateSection.setPadding(dp(20), dp(20), dp(20), dp(20));

        LinearLayout dateHeader = new LinearLayout(this);
        dateHeader.setOrientation(LinearLayout.HORIZONTAL);
        dateHeader.setGravity(Gravity.CENTER_VERTICAL);

        TextView lblDate = new TextView(this);
        lblDate.setText("时间范围（按天）");
        lblDate.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        lblDate.setTypeface(TF_MEDIUM);
        lblDate.setTextColor(cOnSurface);
        dateHeader.addView(lblDate, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        tvDateAction = new TextView(this);
        tvDateAction.setText("全部时间");
        tvDateAction.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tvDateAction.setTextColor(cOnSurfaceVariant);
        tvDateAction.setIncludeFontPadding(false);
        tvDateAction.setPadding(dp(8), dp(4), dp(2), dp(4));
        tvDateAction.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (startDay.length() == 0 && endDay.length() == 0) return;
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                startDay = "";
                endDay = "";
                saveDates();
                render();
                Toast.makeText(MainActivity.this, "已重置为导出全部时间", Toast.LENGTH_SHORT).show();
            }
        });
        dateHeader.addView(tvDateAction);
        dateSection.addView(dateHeader);

        LinearLayout chipRow = new LinearLayout(this);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        chipRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams chipRowLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        chipRowLp.topMargin = dp(12);

        btnStartDateWrap = makeOutlinedDateButton("开始日期", true);
        btnStartDateWrap.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openDatePicker(true);
            }
        });
        chipRow.addView(btnStartDateWrap, new LinearLayout.LayoutParams(0, dp(40), 1f));

        TextView tvDash = new TextView(this);
        tvDash.setText("—");
        tvDash.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        tvDash.setTextColor(cOnSurfaceVariant);
        tvDash.setIncludeFontPadding(false);
        tvDash.setAlpha(0.7f);
        LinearLayout.LayoutParams dashLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        dashLp.leftMargin = dp(8);
        dashLp.rightMargin = dp(8);
        chipRow.addView(tvDash, dashLp);

        btnEndDateWrap = makeOutlinedDateButton("结束日期", false);
        btnEndDateWrap.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openDatePicker(false);
            }
        });
        chipRow.addView(btnEndDateWrap, new LinearLayout.LayoutParams(0, dp(40), 1f));

        dateSection.addView(chipRow, chipRowLp);
        configGroup.addView(dateSection);

        configGroup.addView(makeInsetDivider());

        // 行 3：包含图片（上下 20dp 统一节奏，标题与副标题 4dp）
        LinearLayout imgRow = new LinearLayout(this);
        imgRow.setOrientation(LinearLayout.HORIZONTAL);
        imgRow.setGravity(Gravity.CENTER_VERTICAL);
        imgRow.setPadding(dp(20), dp(20), dp(20), dp(20));
        imgRow.setClickable(true);
        imgRow.setFocusable(true);
        // 整行点击也只反馈开关动画，避免叠加扩散波纹。
        imgRow.setBackground(null);

        LinearLayout imgTextCol = new LinearLayout(this);
        imgTextCol.setOrientation(LinearLayout.VERTICAL);

        TextView tvImgTitle = new TextView(this);
        tvImgTitle.setText("包含图片");
        tvImgTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        tvImgTitle.setTypeface(TF_MEDIUM);
        tvImgTitle.setTextColor(cOnSurface);
        imgTextCol.addView(tvImgTitle);

        TextView tvImgSub = new TextView(this);
        tvImgSub.setText("自动解码 wxgf，建议配合选人或时间段使用");
        tvImgSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tvImgSub.setTextColor(cOnSurfaceVariant);
        tvImgSub.setPadding(0, dp(4), dp(12), 0);
        imgTextCol.addView(tvImgSub);
        imgRow.addView(imgTextCol, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        SharedPreferences spInit = getSharedPreferences(PREFS, MODE_PRIVATE);
        swWantImages = new Md3Switch(this);
        swWantImages.setChecked(spInit.getBoolean("want_images", false), false);
        swWantImages.setOnToggleListener(new OnSwitchToggleListener() {
            @Override
            public void onToggle(boolean isChecked) {
                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                        .putBoolean("want_images", isChecked).apply();
            }
        });
        imgRow.addView(swWantImages);
        imgRow.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                swWantImages.toggle();
            }
        });
        configGroup.addView(imgRow);

        contentBox.addView(configGroup, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        // ============================================================
        // 4. 主操作按钮：标准 MD3 FilledButton（999dp 全圆角胶囊，48dp 高，与配置区统一 16dp 间距）
        // ============================================================
        btnExport = new LinearLayout(this);
        btnExport.setOrientation(LinearLayout.HORIZONTAL);
        btnExport.setGravity(Gravity.CENTER);
        btnExport.setClickable(true);
        btnExport.setFocusable(true);

        ivExport = new ImageView(this);
        ivExport.setImageResource(R.drawable.ic_export);
        LinearLayout.LayoutParams expIconLp = new LinearLayout.LayoutParams(dp(18), dp(18));
        expIconLp.rightMargin = dp(8);
        btnExport.addView(ivExport, expIconLp);

        tvExport = new TextView(this);
        tvExport.setText("立即导出");
        tvExport.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        tvExport.setTypeface(TF_MEDIUM);
        tvExport.setIncludeFontPadding(false);
        btnExport.addView(tvExport);
        styleExportButton(false);

        btnExport.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!isWeChatLive()) {
                    Status.pingWeChat(MainActivity.this);
                    Toast.makeText(MainActivity.this, "未检测到微信运行，请先打开微信后再试", Toast.LENGTH_SHORT).show();
                    return;
                }
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                long sMs = dayToStartMs(startDay);
                long eMs = dayToEndMs(endDay);
                boolean wantImg = swWantImages != null && swWantImages.isChecked();
                ArrayList<String> list = new ArrayList<String>(selectedTalkers);
                exportRequestedAt = System.currentTimeMillis();
                wasExporting = true;
                Status.requestExportNow(MainActivity.this, sMs, eMs, wantImg, list);
                render();
                String scopeTip = list.isEmpty() ? "全部会话" : ("选定 " + list.size() + " 个会话");
                String rangeTip = formatUiDateRange(startDay, endDay);
                Toast.makeText(MainActivity.this,
                        "已发送导出指令（" + scopeTip + " · " + rangeTip + (wantImg ? " · 含图片" : "") + "）",
                        Toast.LENGTH_SHORT).show();
            }
        });
        LinearLayout.LayoutParams expLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(48));
        expLp.topMargin = dp(16);
        contentBox.addView(btnExport, expLp);

        sv.addView(contentBox);
        rootShell.addView(sv, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT));

        // Edge-to-Edge 安全区适配（顶部避让状态栏，底部避让导航条）
        rootShell.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                int topInset;
                int bottomInset;
                if (Build.VERSION.SDK_INT >= 30) {
                    android.graphics.Insets sys = insets.getInsets(WindowInsets.Type.systemBars());
                    topInset = sys.top;
                    bottomInset = sys.bottom;
                } else {
                    topInset = insets.getSystemWindowInsetTop();
                    bottomInset = insets.getSystemWindowInsetBottom();
                }
                contentBox.setPadding(dp(20), topInset + dp(10), dp(20), bottomInset + dp(24));
                return insets;
            }
        });

        return rootShell;
    }

    // ============================================================
    // 5. 底部抽屉式运行日志（模拟 MD3 ModalBottomSheet）
    // ============================================================
    private void showLogBottomSheet() {
        if (logSheetDialog != null && logSheetDialog.isShowing()) {
            refreshLogSheetContent();
            return;
        }
        Dialog dlg = new Dialog(this);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout sheet = new LinearLayout(this);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setPadding(dp(20), dp(12), dp(20), dp(24));
        GradientDrawable sheetBg = new GradientDrawable();
        sheetBg.setColor(cSurfaceContainerHigh);
        float r = dp(28);
        sheetBg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        sheet.setBackground(sheetBg);

        // 顶部拖拽指示条
        View handle = new View(this);
        GradientDrawable handleBg = new GradientDrawable();
        handleBg.setColor(cOutlineVariant);
        handleBg.setCornerRadius(dp(99));
        handle.setBackground(handleBg);
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(dp(36), dp(4));
        hLp.gravity = Gravity.CENTER_HORIZONTAL;
        hLp.bottomMargin = dp(16);
        sheet.addView(handle, hLp);

        // 抽屉标题栏
        LinearLayout hdr = new LinearLayout(this);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        hdr.setPadding(0, 0, 0, dp(14));

        TextView tvTitle = new TextView(this);
        tvTitle.setText("运行日志");
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        tvTitle.setTypeface(TF_MEDIUM);
        tvTitle.setTextColor(cOnSurface);
        hdr.addView(tvTitle, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView btnCopy = makePillButton("复制日志", cPrimaryContainer, cOnPrimaryContainer, cRipple);
        btnCopy.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        btnCopy.setPadding(dp(14), dp(7), dp(14), dp(7));
        btnCopy.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                copyToClipboard("WeChatExportLog", currentRawLog, "已复制运行日志");
            }
        });
        LinearLayout.LayoutParams cpLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        cpLp.rightMargin = dp(8);
        hdr.addView(btnCopy, cpLp);

        TextView btnClose = makePillButton("关闭", cSurfaceContainer, cOnSurfaceVariant, cRipple);
        btnClose.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        btnClose.setPadding(dp(14), dp(7), dp(14), dp(7));
        btnClose.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dlg.dismiss();
            }
        });
        hdr.addView(btnClose);
        sheet.addView(hdr);

        // 日志滚动区域
        svSheetLog = new ScrollView(this);
        GradientDrawable logBoxBg = new GradientDrawable();
        logBoxBg.setColor(cSurface);
        logBoxBg.setCornerRadius(dp(16));
        svSheetLog.setBackground(logBoxBg);
        svSheetLog.setVerticalScrollBarEnabled(true);

        tvSheetLog = new TextView(this);
        tvSheetLog.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tvSheetLog.setTypeface(Typeface.MONOSPACE);
        tvSheetLog.setTextColor(cOnSurfaceVariant);
        tvSheetLog.setLineSpacing(0f, 1.38f);
        tvSheetLog.setPadding(dp(14), dp(12), dp(14), dp(12));
        tvSheetLog.setTextIsSelectable(true);
        tvSheetLog.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int l, int t, int r1, int b,
                                       int ol, int ot, int or, int ob) {
                if ((b - t) != (ob - ot)) {
                    scrollSheetLogToBottom();
                }
            }
        });
        svSheetLog.addView(tvSheetLog, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));

        int maxH = Math.min(dp(420), (int) (getResources().getDisplayMetrics().heightPixels * 0.52f));
        sheet.addView(svSheetLog, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, maxH));

        dlg.setContentView(sheet);
        Window w = dlg.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setGravity(Gravity.BOTTOM);
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.dimAmount = 0.45f;
            w.setAttributes(lp);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        }
        dlg.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(DialogInterface dialog) {
                logSheetDialog = null;
                tvSheetLog = null;
                svSheetLog = null;
            }
        });

        logSheetDialog = dlg;
        refreshLogSheetContent();
        dlg.show();
        scrollSheetLogToBottom();
    }

    private void refreshLogSheetContent() {
        if (tvSheetLog == null) return;
        String displayLog = currentRawLog.length() == 0 ? "暂无日志，打开微信后将实时显示。" : currentRawLog;
        if (!displayLog.equals(tvSheetLog.getText().toString())) {
            tvSheetLog.setText(displayLog);
            scrollSheetLogToBottom();
        }
    }

    private void scrollSheetLogToBottom() {
        if (svSheetLog == null || tvSheetLog == null) return;
        svSheetLog.post(new Runnable() {
            @Override
            public void run() {
                if (svSheetLog == null || tvSheetLog == null) return;
                int targetY = Math.max(0, tvSheetLog.getBottom() - svSheetLog.getHeight());
                svSheetLog.scrollTo(0, targetY);
            }
        });
    }

    // ============================================================
    // UI 组件构造辅助方法（全部基于原生 SDK，零依赖）
    // ============================================================
    private ImageView makeCircleIconButton(int resId, int tintColor, String contentDesc) {
        ImageView iv = new ImageView(this);
        iv.setImageResource(resId);
        iv.setColorFilter(tintColor, PorterDuff.Mode.SRC_IN);
        iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        iv.setPadding(dp(9), dp(9), dp(9), dp(9));
        iv.setClickable(true);
        iv.setFocusable(true);
        iv.setContentDescription(contentDesc);
        GradientDrawable mask = new GradientDrawable();
        mask.setShape(GradientDrawable.OVAL);
        mask.setColor(Color.WHITE);
        RippleDrawable ripple = new RippleDrawable(ColorStateList.valueOf(cRipple), null, mask);
        iv.setBackground(ripple);
        return iv;
    }

    private TextView makePillButton(String text, int bgColor, int fgColor, int rippleColor) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(fgColor);
        tv.setTypeface(TF_MEDIUM);
        tv.setGravity(Gravity.CENTER);
        tv.setClickable(true);
        tv.setFocusable(true);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(bgColor);
        bg.setCornerRadius(dp(999));
        tv.setBackground(new RippleDrawable(ColorStateList.valueOf(rippleColor), bg, null));
        return tv;
    }

    private void styleExportButton(boolean exporting) {
        if (btnExport == null) return;
        btnExport.setEnabled(!exporting);
        btnExport.setClickable(!exporting);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(999));
        if (exporting) {
            bg.setColor(cSurfaceContainerHigh);
            btnExport.setBackground(bg);
            ivExport.setColorFilter(cOnSurfaceVariant, PorterDuff.Mode.SRC_IN);
            tvExport.setTextColor(cOnSurfaceVariant);
            tvExport.setText("导出中…");
        } else {
            bg.setColor(cPrimary);
            btnExport.setBackground(new RippleDrawable(ColorStateList.valueOf(cRippleOnPrimary), bg, null));
            ivExport.setColorFilter(cOnPrimary, PorterDuff.Mode.SRC_IN);
            tvExport.setTextColor(cOnPrimary);
            tvExport.setText("立即导出");
        }
    }

    private LinearLayout makeOutlinedDateButton(String defaultLabel, boolean isStart) {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.HORIZONTAL);
        wrap.setGravity(Gravity.CENTER);
        wrap.setClickable(true);
        wrap.setFocusable(true);
        wrap.setPadding(dp(10), 0, dp(10), 0);

        ImageView iv = new ImageView(this);
        iv.setImageResource(R.drawable.ic_calendar);
        LinearLayout.LayoutParams ivLp = new LinearLayout.LayoutParams(dp(16), dp(16));
        ivLp.rightMargin = dp(7);
        wrap.addView(iv, ivLp);

        TextView tv = new TextView(this);
        tv.setText(defaultLabel);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        tv.setIncludeFontPadding(false);
        tv.setFontFeatureSettings("tnum");
        tv.setSingleLine(true);
        wrap.addView(tv);

        if (isStart) {
            ivStartDate = iv;
            tvStartDate = tv;
        } else {
            ivEndDate = iv;
            tvEndDate = tv;
        }
        styleOutlinedDateButton(wrap, iv, tv, false);
        return wrap;
    }

    private void styleOutlinedDateButton(LinearLayout wrap, ImageView iv, TextView tv, boolean selected) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(999));
        if (selected) {
            bg.setColor(cPrimaryContainer);
            iv.setColorFilter(cOnPrimaryContainer, PorterDuff.Mode.SRC_IN);
            tv.setTextColor(cOnPrimaryContainer);
            tv.setTypeface(TF_MEDIUM);
        } else {
            bg.setColor(Color.TRANSPARENT);
            bg.setStroke(dp(1), cOutlineVariant);
            iv.setColorFilter(cOnSurfaceVariant, PorterDuff.Mode.SRC_IN);
            tv.setTextColor(cOnSurfaceVariant);
            tv.setTypeface(Typeface.DEFAULT);
        }
        GradientDrawable mask = new GradientDrawable();
        mask.setColor(Color.WHITE);
        mask.setCornerRadius(dp(999));
        wrap.setBackground(new RippleDrawable(ColorStateList.valueOf(cRipple), bg, mask));
    }

    private View makeInsetDivider() {
        View v = new View(this);
        v.setBackgroundColor(cOutlineVariant);
        v.setAlpha(0.55f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(0.75f));
        lp.leftMargin = dp(20);
        lp.rightMargin = dp(20);
        v.setLayoutParams(lp);
        return v;
    }

    private RippleDrawable makeTopRoundedRipple(int radiusDp) {
        float r = dp(radiusDp);
        GradientDrawable mask = new GradientDrawable();
        mask.setColor(Color.WHITE);
        mask.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        return new RippleDrawable(ColorStateList.valueOf(cRipple), null, mask);
    }

    /**
     * 纯原生 Material 3 Expressive 波浪进度条（Canvas + Path 流动波浪 + 断点间隙 + 直线底轨 + 终点圆点）
     */
    private final class WavyProgressBar extends View {
        private final Paint activePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path wavePath = new Path();
        private ValueAnimator waveAnim;
        private float phase = 0f;
        private float fraction = -1f; // <0 表示不确定流动态，0..1 表示精确进度

        WavyProgressBar(Context ctx) {
            super(ctx);
            float sw = dp(3.5f);
            activePaint.setStyle(Paint.Style.STROKE);
            activePaint.setStrokeWidth(sw);
            activePaint.setStrokeCap(Paint.Cap.ROUND);
            activePaint.setStrokeJoin(Paint.Join.ROUND);

            trackPaint.setStyle(Paint.Style.STROKE);
            trackPaint.setStrokeWidth(sw);
            trackPaint.setStrokeCap(Paint.Cap.ROUND);

            dotPaint.setStyle(Paint.Style.FILL);
        }

        void setColors(int activeColor, int trackColor) {
            activePaint.setColor(activeColor);
            dotPaint.setColor(activeColor);
            trackPaint.setColor(trackColor);
            invalidate();
        }

        void setProgressFraction(float f) {
            this.fraction = f;
            invalidate();
        }

        void setActive(boolean active) {
            setVisibility(active ? View.VISIBLE : View.GONE);
            if (active) {
                startAnim();
            } else {
                stopAnim();
            }
        }

        private void startAnim() {
            if (waveAnim != null && waveAnim.isRunning()) return;
            waveAnim = ValueAnimator.ofFloat(0f, (float) (Math.PI * 2.0));
            waveAnim.setDuration(900);
            waveAnim.setRepeatCount(ValueAnimator.INFINITE);
            waveAnim.setInterpolator(new LinearInterpolator());
            waveAnim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override
                public void onAnimationUpdate(ValueAnimator a) {
                    phase = (Float) a.getAnimatedValue();
                    invalidate();
                }
            });
            waveAnim.start();
        }

        private void stopAnim() {
            if (waveAnim != null) {
                waveAnim.cancel();
                waveAnim = null;
            }
        }

        @Override
        protected void onDetachedFromWindow() {
            super.onDetachedFromWindow();
            stopAnim();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            if (w <= 0 || h <= 0) return;

            float cy = h / 2f;
            float pad = dp(2.5f);
            float usableW = w - pad * 2f;
            float amp = dp(2.6f);
            float waveLen = dp(22f);
            float gap = dp(7f);
            float step = Math.max(2f, dp(2f));

            if (fraction < 0f) {
                // 不确定态：整条柔和流动波浪
                wavePath.reset();
                for (float x = 0f; x <= usableW; x += step) {
                    float y = cy + (float) Math.sin((x / waveLen) * Math.PI * 2.0 - phase) * amp;
                    if (x == 0f) wavePath.moveTo(pad + x, y);
                    else wavePath.lineTo(pad + x, y);
                }
                canvas.drawPath(wavePath, activePaint);
                return;
            }

            float clamped = Math.max(0.03f, Math.min(1f, fraction));
            float activeEnd = pad + usableW * clamped;

            // 1. 活跃段流动波浪
            wavePath.reset();
            float segLen = Math.max(dp(4), activeEnd - pad);
            for (float dx = 0f; dx <= segLen; dx += step) {
                float y = cy + (float) Math.sin((dx / waveLen) * Math.PI * 2.0 - phase) * amp;
                if (dx == 0f) wavePath.moveTo(pad + dx, y);
                else wavePath.lineTo(pad + dx, y);
            }
            canvas.drawPath(wavePath, activePaint);

            // 2. 断点间隙 + 直线底轨 + 终点圆点
            float trackStart = activeEnd + gap;
            float trackEnd = w - pad;
            if (trackEnd - trackStart > dp(4)) {
                canvas.drawLine(trackStart, cy, trackEnd, cy, trackPaint);
                canvas.drawCircle(trackEnd, cy, dp(1.8f), dotPaint);
            }
        }
    }

    private interface OnSwitchToggleListener {
        void onToggle(boolean isChecked);
    }

    /**
     * 纯原生标准 MD3 开关（52x32dp 轨道，完全屏蔽系统 Switch 默认着色、半透明与大灰圈波纹）
     * 关态：surfaceContainerHigh 填充 + 2dp outline 描边 + 16dp outline 圆点
     * 开态：100% 不透明 primary 实心轨道 + 24dp onPrimary 圆点
     */
    private final class Md3Switch extends View {
        private final int[] checkedState = {android.R.attr.state_checked};
        private final StateListDrawable track = new StateListDrawable();
        private final StateListDrawable thumb = new StateListDrawable();
        private boolean checked = false;
        private float progress = 0f;
        private ValueAnimator anim;
        private OnSwitchToggleListener listener;

        Md3Switch(Context ctx) {
            super(ctx);
            setBackground(null);
            setClickable(true);
            setFocusable(true);
            track.addState(checkedState, makeTrack(cPrimary, false));
            track.addState(StateSet.WILD_CARD, makeTrack(cSurfaceContainerHigh, true));
            thumb.addState(checkedState, makeThumb(cOnPrimary));
            thumb.addState(StateSet.WILD_CARD, makeThumb(cOutline));
            setOnClickListener(new OnClickListener() {
                @Override
                public void onClick(View v) {
                    toggle();
                }
            });
        }

        private GradientDrawable makeTrack(int color, boolean outlined) {
            GradientDrawable shape = new GradientDrawable();
            shape.setCornerRadius(dp(16));
            shape.setColor(color);
            if (outlined) shape.setStroke(dp(2), cOutline);
            return shape;
        }

        private GradientDrawable makeThumb(int color) {
            GradientDrawable shape = new GradientDrawable();
            shape.setShape(GradientDrawable.OVAL);
            shape.setColor(color);
            return shape;
        }

        void setOnToggleListener(OnSwitchToggleListener l) {
            this.listener = l;
        }

        boolean isChecked() {
            return checked;
        }

        void toggle() {
            setChecked(!checked, true);
        }

        void setChecked(boolean value, boolean animate) {
            boolean changed = (this.checked != value);
            this.checked = value;
            // 配色随选中状态立即切换，动画只改变圆点的位置和大小。
            int[] state = checked ? checkedState : StateSet.WILD_CARD;
            track.setState(state);
            thumb.setState(state);
            if (anim != null) {
                anim.cancel();
                anim = null;
            }
            float target = value ? 1f : 0f;
            if (animate) {
                anim = ValueAnimator.ofFloat(progress, target);
                anim.setDuration(150);
                anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                    @Override
                    public void onAnimationUpdate(ValueAnimator a) {
                        progress = (Float) a.getAnimatedValue();
                        invalidate();
                    }
                });
                anim.start();
            } else {
                progress = target;
                invalidate();
            }
            if (changed && listener != null) {
                listener.onToggle(checked);
            }
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            setMeasuredDimension(dp(52), dp(32));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            track.setBounds(0, 0, getWidth(), getHeight());
            track.draw(canvas);

            float cy = getHeight() / 2f;
            float cx = cy + (getWidth() - getHeight()) * progress;
            float radius = dp(8) + (dp(12) - dp(8)) * progress;
            thumb.setBounds(Math.round(cx - radius), Math.round(cy - radius),
                    Math.round(cx + radius), Math.round(cy + radius));
            thumb.draw(canvas);
        }
    }

    // ============================================================
    // 日期选择器与联系人选择弹窗
    // ============================================================
    private void openDatePicker(final boolean isStart) {
        Calendar cal = Calendar.getInstance();
        String curVal = isStart ? startDay : endDay;
        int[] ymd = parseDay(curVal);
        if (ymd != null) {
            cal.set(ymd[0], ymd[1] - 1, ymd[2]);
        }
        DatePickerDialog dlg = new DatePickerDialog(
                this,
                new DatePickerDialog.OnDateSetListener() {
                    @Override
                    public void onDateSet(DatePicker view, int year, int month, int dayOfMonth) {
                        String picked = String.format(Locale.US, "%04d-%02d-%02d", year, month + 1, dayOfMonth);
                        if (isStart) {
                            startDay = picked;
                            if (endDay.length() > 0 && startDay.compareTo(endDay) > 0) {
                                endDay = startDay;
                            }
                        } else {
                            endDay = picked;
                            if (startDay.length() > 0 && endDay.compareTo(startDay) < 0) {
                                startDay = endDay;
                            }
                        }
                        saveDates();
                        render();
                    }
                },
                cal.get(Calendar.YEAR),
                cal.get(Calendar.MONTH),
                cal.get(Calendar.DAY_OF_MONTH)
        );
        dlg.setTitle(isStart ? "选择开始日期" : "选择结束日期");
        dlg.show();
    }

    private static int[] parseDay(String day) {
        if (day == null || !day.matches("\\d{4}-\\d{2}-\\d{2}")) return null;
        try {
            return new int[]{
                    Integer.parseInt(day.substring(0, 4)),
                    Integer.parseInt(day.substring(5, 7)),
                    Integer.parseInt(day.substring(8, 10))
            };
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static long dayToStartMs(String day) {
        int[] ymd = parseDay(day);
        if (ymd == null) return 0L;
        Calendar c = Calendar.getInstance();
        c.set(ymd[0], ymd[1] - 1, ymd[2], 0, 0, 0);
        c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }

    private static long dayToEndMs(String day) {
        int[] ymd = parseDay(day);
        if (ymd == null) return 0L;
        Calendar c = Calendar.getInstance();
        c.set(ymd[0], ymd[1] - 1, ymd[2], 23, 59, 59);
        c.set(Calendar.MILLISECOND, 999);
        return c.getTimeInMillis();
    }

    private static String formatUiDateRange(String startDay, String endDay) {
        boolean hasS = startDay != null && startDay.length() > 0;
        boolean hasE = endDay != null && endDay.length() > 0;
        if (!hasS && !hasE) return "全部时间";
        if (hasS && !hasE) return startDay + " 至今";
        if (!hasS) return "截至 " + endDay;
        if (startDay.equals(endDay)) return startDay + " 当天";
        return startDay + " ~ " + endDay;
    }

    private void showContactPicker() {
        final Set<String> tempSel = new LinkedHashSet<String>(selectedTalkers);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(12), dp(18), dp(4));

        final EditText etSearch = new EditText(this);
        etSearch.setHint("搜索备注 / 昵称 / wxid…");
        etSearch.setSingleLine(true);
        etSearch.setTextColor(cOnSurface);
        etSearch.setHintTextColor(cOnSurfaceVariant);
        etSearch.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        etSearch.setPadding(dp(14), dp(11), dp(14), dp(11));
        GradientDrawable searchBg = new GradientDrawable();
        searchBg.setColor(cSurfaceContainerHigh);
        searchBg.setCornerRadius(dp(999));
        etSearch.setBackground(searchBg);
        box.addView(etSearch);

        LinearLayout ops = new LinearLayout(this);
        ops.setOrientation(LinearLayout.HORIZONTAL);
        ops.setPadding(0, dp(10), 0, dp(8));

        TextView bAll = makePillButton("全选当前", cPrimaryContainer, cOnPrimaryContainer, cRipple);
        bAll.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        LinearLayout.LayoutParams o1 = new LinearLayout.LayoutParams(0, dp(36), 1f);
        o1.rightMargin = dp(8);
        ops.addView(bAll, o1);

        TextView bClear = makePillButton("清空(导出全部)", cSurfaceContainerHigh, cOnSurfaceVariant, cRipple);
        bClear.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        LinearLayout.LayoutParams o2 = new LinearLayout.LayoutParams(0, dp(36), 1f);
        ops.addView(bClear, o2);
        box.addView(ops);

        final ScrollView sv = new ScrollView(this);
        final LinearLayout listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        sv.addView(listBox);
        box.addView(sv, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(350)));

        final List<ContactItem> visible = new ArrayList<ContactItem>();

        final Runnable rebuildList = new Runnable() {
            @Override
            public void run() {
                listBox.removeAllViews();
                visible.clear();
                String kw = etSearch.getText().toString().trim().toLowerCase(Locale.US);
                int shown = 0;
                for (final ContactItem item : contacts) {
                    if (kw.length() > 0) {
                        String hay = (item.name + " " + item.talker).toLowerCase(Locale.US);
                        if (!hay.contains(kw)) continue;
                    }
                    visible.add(item);
                    if (shown >= 300) continue;
                    shown++;
                    CheckBox cb = new CheckBox(MainActivity.this);
                    cb.setText(item.name + "  (" + item.count + " 条)");
                    cb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
                    cb.setTextColor(cOnSurface);
                    cb.setButtonTintList(ColorStateList.valueOf(cPrimary));
                    cb.setPadding(dp(4), dp(8), dp(4), dp(8));
                    cb.setChecked(tempSel.contains(item.talker));
                    cb.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                        @Override
                        public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                            if (isChecked) tempSel.add(item.talker);
                            else tempSel.remove(item.talker);
                        }
                    });
                    listBox.addView(cb);
                }
                if (visible.size() > 300) {
                    TextView more = new TextView(MainActivity.this);
                    more.setText("共匹配 " + visible.size() + " 项，仅显示前 300 项，请输入关键字缩小范围");
                    more.setTextColor(cOnSurfaceVariant);
                    more.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
                    more.setPadding(dp(4), dp(8), dp(4), dp(8));
                    listBox.addView(more);
                }
            }
        };

        bAll.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                for (ContactItem item : visible) tempSel.add(item.talker);
                rebuildList.run();
            }
        });
        bClear.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                tempSel.clear();
                rebuildList.run();
            }
        });
        etSearch.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                rebuildList.run();
            }
        });

        rebuildList.run();

        new AlertDialog.Builder(this)
                .setTitle("选择联系人 / 群聊（共 " + contacts.size() + " 个）")
                .setView(box)
                .setPositiveButton("确定", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        selectedTalkers.clear();
                        selectedTalkers.addAll(tempSel);
                        saveSelection();
                        render();
                    }
                })
                .setNeutralButton("刷新列表", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        Status.requestContacts(MainActivity.this);
                        Toast.makeText(MainActivity.this, "已请求微信刷新联系人列表", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    @Override
    protected void onResume() {
        super.onResume();
        rx = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (intent == null) return;
                String act = intent.getAction();
                lastSeen = System.currentTimeMillis();
                SharedPreferences.Editor e = getSharedPreferences(PREFS, MODE_PRIVATE).edit();
                e.putLong("last_seen_ms", lastSeen);

                if (Status.ACTION_CONTACTS.equals(act)) {
                    String tsv = str(intent.getStringExtra("tsv"));
                    if (tsv.length() > 0) {
                        e.putString("contacts_tsv", tsv);
                        e.apply();
                        parseContacts(tsv);
                        render();
                    } else {
                        e.apply();
                    }
                    return;
                }

                String inStage = str(intent.getStringExtra("stage"));
                String inDetail = str(intent.getStringExtra("detail"));
                String inPath = str(intent.getStringExtra("path"));
                String inZip = str(intent.getStringExtra("zip"));
                long inTs = intent.getLongExtra("ts", System.currentTimeMillis());

                e.putString("stage", inStage);
                e.putString("detail", inDetail);
                e.putString("path", inPath);
                e.putString("zip", inZip);
                e.putString("proc", str(intent.getStringExtra("proc")));
                e.putString("log", str(intent.getStringExtra("log")));
                e.putString("hookVer", str(intent.getStringExtra("hookVer")));
                e.putInt("cur", intent.getIntExtra("cur", 0));
                e.putInt("total", intent.getIntExtra("total", 0));
                e.putLong("ts", inTs);

                if ("导出完成".equals(inStage) && inZip.length() > 0) {
                    e.putString("last_ok_stage", inStage);
                    e.putString("last_ok_detail", inDetail);
                    e.putString("last_ok_path", inPath);
                    e.putString("last_ok_zip", inZip);
                    e.putLong("last_ok_ts", inTs);
                    if (wasExporting) {
                        wasExporting = false;
                        exportRequestedAt = 0;
                        if (rootShell != null) {
                            rootShell.performHapticFeedback(Build.VERSION.SDK_INT >= 30
                                    ? HapticFeedbackConstants.CONFIRM
                                    : HapticFeedbackConstants.VIRTUAL_KEY);
                        }
                    }
                } else if ("导出中".equals(inStage) || "等待微信开库".equals(inStage)) {
                    wasExporting = true;
                    exportRequestedAt = 0;
                } else if ("失败".equals(inStage) || "出错".equals(inStage)) {
                    wasExporting = false;
                    exportRequestedAt = 0;
                }
                e.apply();
                render();
            }
        };
        IntentFilter f = new IntentFilter();
        f.addAction(Status.ACTION_STATUS);
        f.addAction(Status.ACTION_CONTACTS);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(rx, f, Context.RECEIVER_EXPORTED);
        } else {
            registerReceiver(rx, f);
        }
        handler.removeCallbacks(pingLoop);
        handler.post(pingLoop);
        if (contacts.isEmpty()) Status.requestContacts(this);
        render();
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(pingLoop);
        try {
            if (rx != null) unregisterReceiver(rx);
        } catch (Throwable ignored) {
        }
        rx = null;
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        try {
            if (logSheetDialog != null && logSheetDialog.isShowing()) {
                logSheetDialog.dismiss();
            }
        } catch (Throwable ignored) {
        }
    }

    private static String str(String s) {
        return s == null ? "" : s;
    }

    private String lookupContactName(String talker) {
        for (ContactItem item : contacts) {
            if (item.talker.equals(talker)) return item.name;
        }
        return talker;
    }

    private static String formatHeroDetail(String raw) {
        if (raw == null || raw.length() == 0) return "";
        String s = raw.replace("，图片 ", " · ")
                .replace("，", " · ")
                .replace("（", " · ")
                .replace("）", "");
        // 将「· 1354 张」统一补齐为「· 1354 张图片」以更清晰紧凑
        if (raw.contains("图片 ") && s.contains(" 张")) {
            s = s.replaceFirst("(\\d+)\\s*张", "$1 张图片");
        }
        return s.trim();
    }

    private void render() {
        SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
        long ts = sp.getLong("ts", 0);
        boolean live = isWeChatLive();

        // 版本不一致警告横幅
        String hookVer = sp.getString("hookVer", "");
        if (live && !Status.MODULE_VER.equals(hookVer)) {
            String oldLabel = hookVer.length() == 0 ? "≤v2.7" : ("v" + hookVer);
            tvVerWarn.setText("⚠ 微信内仍是旧版模块（" + oldLabel + "），请先强行停止微信并重新打开");
            tvVerWarn.setVisibility(View.VISIBLE);
        } else {
            tvVerWarn.setVisibility(View.GONE);
        }

        // Hero 状态大卡计算
        String stage = sp.getString("stage", "");
        String detail = sp.getString("detail", "");
        String path = sp.getString("path", "");
        String zip = sp.getString("zip", "");
        long displayTs = ts;
        int cur = sp.getInt("cur", 0);
        int total = sp.getInt("total", 0);

        String lastOkZip = sp.getString("last_ok_zip", "");
        boolean pendingStart = exportRequestedAt > 0 && (System.currentTimeMillis() - exportRequestedAt < 8000);
        boolean isExporting = live && (pendingStart || "导出中".equals(stage) || "等待微信开库".equals(stage));

        boolean isIdleReady = "已就绪".equals(stage) || "已挂载".equals(stage);
        if (!isExporting && live && isIdleReady && lastOkZip.length() > 0) {
            stage = sp.getString("last_ok_stage", "导出完成");
            detail = sp.getString("last_ok_detail", "");
            String savedPath = sp.getString("last_ok_path", "");
            if (savedPath.length() > 0) path = savedPath;
            zip = lastOkZip;
            long savedTs = sp.getLong("last_ok_ts", 0);
            if (savedTs > 0) displayTs = savedTs;
        } else if (!isExporting && live && "已就绪".equals(stage)) {
            stage = "已挂载 · 就绪";
            detail = "已连接微信并同步联系人，点击下方「立即导出」即可备份";
        }

        boolean isErrorState = !live || stage.contains("失败") || stage.contains("出错");
        int cardBgColor = isErrorState ? cErrorContainer : cPrimaryContainer;
        int cardFgColor = isErrorState ? cOnErrorContainer : cOnPrimaryContainer;

        GradientDrawable heroBg = new GradientDrawable();
        heroBg.setColor(cardBgColor);
        heroBg.setCornerRadius(dp(24));
        heroCard.setBackground(heroBg);

        ivHeroIcon.setImageResource(isErrorState ? R.drawable.ic_error_circle : R.drawable.ic_check_circle);
        ivHeroIcon.setColorFilter(cardFgColor, PorterDuff.Mode.SRC_IN);
        tvStage.setTextColor(cardFgColor);
        tvTime.setTextColor(cardFgColor);
        tvDetail.setTextColor(cardFgColor);

        // 底部主按钮置灰/恢复
        styleExportButton(isExporting);

        if (!live) {
            tvStage.setText("未检测到挂载");
            tvDetail.setText("请在 LSPosed 启用模块并勾选微信，强停重开微信后自动连接");
            wavyProgress.setActive(false);
            heroPathStrip.setVisibility(View.VISIBLE);
            tvTime.setText("");
        } else if (isExporting) {
            String activeTitle = "等待微信开库".equals(stage) ? "等待微信开库" : "正在导出";
            tvStage.setText(activeTitle);
            int trackAlphaColor = Color.argb(56, Color.red(cardFgColor), Color.green(cardFgColor), Color.blue(cardFgColor));
            wavyProgress.setColors(cPrimary, trackAlphaColor);
            if (total > 0 && "导出中".equals(stage)) {
                int pct = Math.min(100, cur * 100 / Math.max(1, total));
                wavyProgress.setProgressFraction(pct / 100f);
                tvTime.setText(pct + "%");
            } else {
                wavyProgress.setProgressFraction(-1f);
                tvTime.setText("…");
            }
            wavyProgress.setActive(true);
            tvDetail.setText(detail.length() > 0 ? detail : "正在准备读取会话与消息…");
            heroPathStrip.setVisibility(View.GONE);
        } else if (stage.length() == 0) {
            tvStage.setText("已挂载 · 就绪");
            tvDetail.setText("已连接微信并同步联系人，点击下方「立即导出」即可备份");
            wavyProgress.setActive(false);
            heroPathStrip.setVisibility(View.VISIBLE);
            tvTime.setText("");
        } else {
            tvStage.setText(stage);
            tvDetail.setText(formatHeroDetail(detail));
            wavyProgress.setActive(false);
            heroPathStrip.setVisibility(View.VISIBLE);
            if (displayTs > 0) {
                tvTime.setText(new SimpleDateFormat("MM-dd HH:mm", Locale.US).format(new Date(displayTs)));
            } else {
                tvTime.setText("");
            }
        }

        String baseDir = path.length() > 0 ? path : ("内部存储/Documents/" + Out.DIR_NAME + "/");
        if (zip.length() == 0) {
            currentCopyPath = baseDir;
            tvSaveInfo.setText(baseDir);
        } else {
            currentCopyPath = baseDir + zip;
            tvSaveInfo.setText(zip);
        }

        // 导出对象文案
        if (selectedTalkers.isEmpty()) {
            tvScope.setText("全部会话" + (contacts.isEmpty() ? "" : "（共 " + contacts.size() + " 个）"));
        } else {
            StringBuilder sb = new StringBuilder();
            int n = 0;
            for (String t : selectedTalkers) {
                if (n > 0) sb.append("、");
                sb.append(lookupContactName(t));
                n++;
                if (n >= 2) break;
            }
            if (selectedTalkers.size() > 2) sb.append(" 等");
            tvScope.setText("已选 " + selectedTalkers.size() + " 个 · " + sb);
        }

        // 时间范围单槽位（全部时间 / 重置）+ 4 状态联动胶囊
        boolean hasStart = startDay.length() > 0;
        boolean hasEnd = endDay.length() > 0;
        boolean hasAnyDate = hasStart || hasEnd;

        if (hasAnyDate) {
            tvDateAction.setText("重置");
            tvDateAction.setTypeface(TF_MEDIUM);
            tvDateAction.setClickable(true);
        } else {
            tvDateAction.setText("全部时间");
            tvDateAction.setTypeface(Typeface.DEFAULT);
            tvDateAction.setClickable(false);
        }

        if (!hasStart && !hasEnd) {
            tvStartDate.setText("开始日期");
            tvEndDate.setText("结束日期");
        } else if (hasStart && !hasEnd) {
            tvStartDate.setText(startDay);
            tvEndDate.setText("至今");
        } else if (!hasStart) {
            tvStartDate.setText("最早");
            tvEndDate.setText(endDay);
        } else {
            tvStartDate.setText(startDay);
            tvEndDate.setText(endDay);
        }
        styleOutlinedDateButton(btnStartDateWrap, ivStartDate, tvStartDate, hasStart);
        styleOutlinedDateButton(btnEndDateWrap, ivEndDate, tvEndDate, hasEnd);

        // 同步底部日志抽屉内容
        String logText = sp.getString("log", "");
        currentRawLog = logText.trim();
        refreshLogSheetContent();
    }
}
