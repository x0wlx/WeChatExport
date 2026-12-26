package io.github.x0wlx.wxexport;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.DatePicker;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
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
 * 模块主界面 v2.5（高对比度清爽白绿卡片 UI · 按天时间段 + 选人导出）
 */
public class MainActivity extends Activity {

    private static final String PREFS = "wxexport_status";

    private static final int C_BG = Color.parseColor("#F2F7F4");
    private static final int C_CARD = Color.parseColor("#FFFFFF");
    private static final int C_BORDER = Color.parseColor("#DCE7E0");
    private static final int C_DIVIDER = Color.parseColor("#EDF2EF");

    private static final int C_GREEN = Color.parseColor("#07C160");
    private static final int C_GREEN_DARK = Color.parseColor("#069E4E");
    private static final int C_GREEN_SOFT = Color.parseColor("#E6F9EE");
    private static final int C_GREEN_STROKE = Color.parseColor("#B2E8CA");

    private static final int C_BLUE = Color.parseColor("#2563EB");
    private static final int C_BLUE_SOFT = Color.parseColor("#EFF6FF");
    private static final int C_BLUE_STROKE = Color.parseColor("#BFDBFE");

    private static final int C_RED = Color.parseColor("#DC2626");
    private static final int C_RED_SOFT = Color.parseColor("#FEF2F2");

    private static final int C_TEXT = Color.parseColor("#111827");
    private static final int C_BODY = Color.parseColor("#374151");
    private static final int C_SUB = Color.parseColor("#6B7280");

    private static final int C_LOG_BG = Color.parseColor("#161B22");
    private static final int C_LOG_FG = Color.parseColor("#E6EDF3");

    private TextView tvBadge, tvStage, tvDetail, tvScope, tvDateRange, tvSaveInfo, tvTime, tvLog;
    private TextView btnStartDate, btnEndDate;
    private ProgressBar progressBar;
    private BroadcastReceiver rx;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private long lastSeen = 0;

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
        setupSystemBars();
        restoreState();
        setContentView(buildView());
    }

    private void setupSystemBars() {
        try {
            Window w = getWindow();
            w.setStatusBarColor(C_BG);
            View decor = w.getDecorView();
            decor.setSystemUiVisibility(decor.getSystemUiVisibility() | View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        } catch (Throwable ignored) {
        }
    }

    private void restoreState() {
        SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
        parseContacts(sp.getString("contacts_tsv", ""));
        Set<String> saved = sp.getStringSet("selected_talkers", null);
        selectedTalkers.clear();
        if (saved != null) selectedTalkers.addAll(saved);
        startDay = str(sp.getString("start_day", ""));
        endDay = str(sp.getString("end_day", ""));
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
        return lastSeen > 0 && System.currentTimeMillis() - lastSeen < 7000;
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

    private View buildView() {
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(C_BG);
        sv.setFillViewport(true);
        if (Build.VERSION.SDK_INT >= 29) {
            sv.setForceDarkAllowed(false);
        }

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(16), dp(16), dp(24));

        // 顶部栏：标题 + 状态徽章 + 刷新按钮
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(2), dp(4), dp(2), dp(14));

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tcLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);

        TextView tvTitle = new TextView(this);
        tvTitle.setText("微信记录导出");
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        tvTitle.setTypeface(Typeface.DEFAULT_BOLD);
        tvTitle.setTextColor(C_TEXT);
        titleCol.addView(tvTitle);

        TextView tvSub = new TextView(this);
        tvSub.setText("纯文字 + 语音转文字 · v2.5");
        tvSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tvSub.setTextColor(C_GREEN_DARK);
        tvSub.setPadding(0, dp(2), 0, 0);
        titleCol.addView(tvSub);
        header.addView(titleCol, tcLp);

        tvBadge = new TextView(this);
        tvBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tvBadge.setTypeface(Typeface.DEFAULT_BOLD);
        tvBadge.setPadding(dp(10), dp(6), dp(10), dp(6));
        LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        badgeLp.rightMargin = dp(8);
        header.addView(tvBadge, badgeLp);

        TextView btnRefresh = makeOutlinePill("刷新", C_BLUE_SOFT, C_BLUE, C_BLUE_STROKE);
        btnRefresh.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        btnRefresh.setPadding(dp(12), dp(6), dp(12), dp(6));
        btnRefresh.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Status.pingWeChat(MainActivity.this);
                Status.requestContacts(MainActivity.this);
                Toast.makeText(MainActivity.this, "已发送刷新请求", Toast.LENGTH_SHORT).show();
                render();
            }
        });
        header.addView(btnRefresh);

        root.addView(header);

        // 卡片 1：运行状态
        LinearLayout statusCard = makeCard();

        LinearLayout stageRow = new LinearLayout(this);
        stageRow.setOrientation(LinearLayout.HORIZONTAL);
        stageRow.setGravity(Gravity.CENTER_VERTICAL);

        tvStage = new TextView(this);
        tvStage.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        tvStage.setTypeface(Typeface.DEFAULT_BOLD);
        tvStage.setTextColor(C_TEXT);
        stageRow.addView(tvStage, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        tvTime = new TextView(this);
        tvTime.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tvTime.setTextColor(C_SUB);
        stageRow.addView(tvTime);
        statusCard.addView(stageRow);

        tvDetail = new TextView(this);
        tvDetail.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tvDetail.setTextColor(C_BODY);
        tvDetail.setPadding(0, dp(6), 0, dp(8));
        statusCard.addView(tvDetail);

        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.setProgressTintList(ColorStateList.valueOf(C_GREEN));
        progressBar.setVisibility(View.GONE);
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(6));
        pbLp.bottomMargin = dp(8);
        statusCard.addView(progressBar, pbLp);

        statusCard.addView(makeDivider());

        tvSaveInfo = new TextView(this);
        tvSaveInfo.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tvSaveInfo.setTextColor(C_SUB);
        tvSaveInfo.setPadding(0, dp(8), 0, 0);
        statusCard.addView(tvSaveInfo);

        root.addView(statusCard, cardLp());

        // 卡片 2：导出配置与操作
        LinearLayout actionCard = makeCard();

        // 区块 A：导出对象（左右布局）
        LinearLayout scopeRow = new LinearLayout(this);
        scopeRow.setOrientation(LinearLayout.HORIZONTAL);
        scopeRow.setGravity(Gravity.CENTER_VERTICAL);
        scopeRow.setPadding(0, 0, 0, dp(12));

        LinearLayout scopeLeft = new LinearLayout(this);
        scopeLeft.setOrientation(LinearLayout.VERTICAL);

        TextView lblScope = new TextView(this);
        lblScope.setText("导出对象");
        lblScope.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        lblScope.setTextColor(C_SUB);
        scopeLeft.addView(lblScope);

        tvScope = new TextView(this);
        tvScope.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        tvScope.setTypeface(Typeface.DEFAULT_BOLD);
        tvScope.setTextColor(C_TEXT);
        tvScope.setPadding(0, dp(3), dp(8), 0);
        scopeLeft.addView(tvScope);
        scopeRow.addView(scopeLeft, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView btnPick = makeOutlinePill("选择联系人", C_GREEN_SOFT, C_GREEN_DARK, C_GREEN_STROKE);
        btnPick.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        btnPick.setPadding(dp(14), dp(8), dp(14), dp(8));
        btnPick.setOnClickListener(new View.OnClickListener() {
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
        scopeRow.addView(btnPick);
        actionCard.addView(scopeRow);

        actionCard.addView(makeDivider());

        // 区块 B：时间范围（按天）
        LinearLayout dateHeader = new LinearLayout(this);
        dateHeader.setOrientation(LinearLayout.HORIZONTAL);
        dateHeader.setGravity(Gravity.CENTER_VERTICAL);
        dateHeader.setPadding(0, dp(12), 0, dp(10));

        TextView lblDate = new TextView(this);
        lblDate.setText("时间范围（按天）");
        lblDate.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        lblDate.setTextColor(C_SUB);
        dateHeader.addView(lblDate, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        tvDateRange = new TextView(this);
        tvDateRange.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tvDateRange.setTypeface(Typeface.DEFAULT_BOLD);
        tvDateRange.setTextColor(C_GREEN_DARK);
        dateHeader.addView(tvDateRange);
        actionCard.addView(dateHeader);

        LinearLayout dateRow = new LinearLayout(this);
        dateRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams dateRowLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        dateRowLp.bottomMargin = dp(16);

        btnStartDate = makeOutlinePill("开始日期", C_GREEN_SOFT, C_GREEN_DARK, C_GREEN_STROKE);
        btnStartDate.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        btnStartDate.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openDatePicker(true);
            }
        });
        LinearLayout.LayoutParams d1Lp = new LinearLayout.LayoutParams(0, dp(40), 1.15f);
        d1Lp.rightMargin = dp(8);
        dateRow.addView(btnStartDate, d1Lp);

        btnEndDate = makeOutlinePill("结束日期", C_GREEN_SOFT, C_GREEN_DARK, C_GREEN_STROKE);
        btnEndDate.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        btnEndDate.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openDatePicker(false);
            }
        });
        LinearLayout.LayoutParams d2Lp = new LinearLayout.LayoutParams(0, dp(40), 1.15f);
        d2Lp.rightMargin = dp(8);
        dateRow.addView(btnEndDate, d2Lp);

        TextView btnResetDate = makeOutlinePill("重置", C_RED_SOFT, C_RED, Color.parseColor("#FECACA"));
        btnResetDate.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        btnResetDate.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startDay = "";
                endDay = "";
                saveDates();
                render();
                Toast.makeText(MainActivity.this, "已重置为导出全部时间", Toast.LENGTH_SHORT).show();
            }
        });
        LinearLayout.LayoutParams d3Lp = new LinearLayout.LayoutParams(0, dp(40), 0.7f);
        dateRow.addView(btnResetDate, d3Lp);
        actionCard.addView(dateRow, dateRowLp);

        // 主按钮：立即导出（鲜明微信绿）
        TextView btnExport = makeSolidPill("立即导出", C_GREEN, Color.WHITE);
        btnExport.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        btnExport.setElevation(dp(2));
        btnExport.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!isWeChatLive()) {
                    Status.pingWeChat(MainActivity.this);
                    Toast.makeText(MainActivity.this, "未检测到微信运行，请先打开微信后再试", Toast.LENGTH_SHORT).show();
                    return;
                }
                long sMs = dayToStartMs(startDay);
                long eMs = dayToEndMs(endDay);
                ArrayList<String> list = new ArrayList<String>(selectedTalkers);
                Status.requestExportNow(MainActivity.this, sMs, eMs, list);
                String scopeTip = list.isEmpty() ? "全部会话" : ("选定 " + list.size() + " 个会话");
                String rangeTip = Exporter.formatRangeLabel(sMs, eMs);
                Toast.makeText(MainActivity.this, "已发送导出指令（" + scopeTip + " · " + rangeTip + "）", Toast.LENGTH_SHORT).show();
            }
        });
        actionCard.addView(btnExport, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(48)));

        root.addView(actionCard, cardLp());

        // 卡片 3：运行日志终端
        LinearLayout logCard = makeCard();
        TextView logHeader = new TextView(this);
        logHeader.setText("运行日志");
        logHeader.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        logHeader.setTypeface(Typeface.DEFAULT_BOLD);
        logHeader.setTextColor(C_TEXT);
        logHeader.setPadding(0, 0, 0, dp(8));
        logCard.addView(logHeader);

        tvLog = new TextView(this);
        tvLog.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tvLog.setTypeface(Typeface.MONOSPACE);
        tvLog.setTextColor(C_LOG_FG);
        tvLog.setLineSpacing(dp(2), 1f);
        tvLog.setPadding(dp(12), dp(10), dp(12), dp(10));
        GradientDrawable logBg = new GradientDrawable();
        logBg.setColor(C_LOG_BG);
        logBg.setCornerRadius(dp(10));
        tvLog.setBackground(logBg);
        logCard.addView(tvLog);

        root.addView(logCard, cardLp());

        sv.addView(root);
        return sv;
    }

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

    private LinearLayout makeCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(14), dp(16), dp(14));
        card.setElevation(dp(1));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(C_CARD);
        bg.setCornerRadius(dp(16));
        bg.setStroke(dp(1), C_BORDER);
        card.setBackground(bg);
        return card;
    }

    private View makeDivider() {
        View v = new View(this);
        v.setBackgroundColor(C_DIVIDER);
        v.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(1)));
        return v;
    }

    private LinearLayout.LayoutParams cardLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(12);
        return lp;
    }

    private TextView makeSolidPill(String text, int bgColor, int fgColor) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(fgColor);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setClickable(true);
        tv.setFocusable(true);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(bgColor);
        bg.setCornerRadius(dp(12));
        tv.setBackground(bg);
        return tv;
    }

    private TextView makeOutlinePill(String text, int bgColor, int fgColor, int strokeColor) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(fgColor);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setClickable(true);
        tv.setFocusable(true);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(bgColor);
        bg.setCornerRadius(dp(10));
        bg.setStroke(dp(1), strokeColor);
        tv.setBackground(bg);
        return tv;
    }

    private void showContactPicker() {
        final Set<String> tempSel = new LinkedHashSet<String>(selectedTalkers);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(10), dp(16), dp(4));

        final EditText etSearch = new EditText(this);
        etSearch.setHint("搜索备注 / 昵称 / wxid…");
        etSearch.setSingleLine(true);
        etSearch.setTextColor(C_TEXT);
        etSearch.setHintTextColor(C_SUB);
        etSearch.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        etSearch.setPadding(dp(12), dp(10), dp(12), dp(10));
        GradientDrawable searchBg = new GradientDrawable();
        searchBg.setColor(C_BG);
        searchBg.setCornerRadius(dp(10));
        searchBg.setStroke(dp(1), C_BORDER);
        etSearch.setBackground(searchBg);
        box.addView(etSearch);

        LinearLayout ops = new LinearLayout(this);
        ops.setOrientation(LinearLayout.HORIZONTAL);
        ops.setPadding(0, dp(10), 0, dp(8));

        TextView bAll = makeOutlinePill("全选当前", C_GREEN_SOFT, C_GREEN_DARK, C_GREEN_STROKE);
        bAll.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        LinearLayout.LayoutParams o1 = new LinearLayout.LayoutParams(0, dp(36), 1f);
        o1.rightMargin = dp(8);
        ops.addView(bAll, o1);

        TextView bClear = makeOutlinePill("清空(导出全部)", C_RED_SOFT, C_RED, Color.parseColor("#FECACA"));
        bClear.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        LinearLayout.LayoutParams o2 = new LinearLayout.LayoutParams(0, dp(36), 1f);
        ops.addView(bClear, o2);
        box.addView(ops);

        final ScrollView sv = new ScrollView(this);
        final LinearLayout listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        sv.addView(listBox);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(350));
        box.addView(sv, lp);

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
                    cb.setTextColor(C_TEXT);
                    cb.setButtonTintList(ColorStateList.valueOf(C_GREEN));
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
                    more.setTextColor(C_SUB);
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

    private int dp(int v) {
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
                if (Status.ACTION_CONTACTS.equals(act)) {
                    String tsv = str(intent.getStringExtra("tsv"));
                    if (tsv.length() > 0) {
                        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                                .putString("contacts_tsv", tsv).apply();
                        parseContacts(tsv);
                        render();
                    }
                    return;
                }
                SharedPreferences.Editor e = getSharedPreferences(PREFS, MODE_PRIVATE).edit();
                e.putString("stage", str(intent.getStringExtra("stage")));
                e.putString("detail", str(intent.getStringExtra("detail")));
                e.putString("path", str(intent.getStringExtra("path")));
                e.putString("zip", str(intent.getStringExtra("zip")));
                e.putString("proc", str(intent.getStringExtra("proc")));
                e.putString("log", str(intent.getStringExtra("log")));
                e.putInt("cur", intent.getIntExtra("cur", 0));
                e.putInt("total", intent.getIntExtra("total", 0));
                e.putLong("ts", intent.getLongExtra("ts", System.currentTimeMillis()));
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

    private static String str(String s) {
        return s == null ? "" : s;
    }

    private String lookupContactName(String talker) {
        for (ContactItem item : contacts) {
            if (item.talker.equals(talker)) return item.name;
        }
        return talker;
    }

    private void render() {
        SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
        long ts = sp.getLong("ts", 0);
        boolean live = isWeChatLive();

        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setCornerRadius(dp(99));
        if (live) {
            tvBadge.setText("● 已挂载");
            tvBadge.setTextColor(C_GREEN_DARK);
            badgeBg.setColor(C_GREEN_SOFT);
            badgeBg.setStroke(dp(1), C_GREEN_STROKE);
        } else {
            tvBadge.setText("● 未检测到");
            tvBadge.setTextColor(C_RED);
            badgeBg.setColor(C_RED_SOFT);
            badgeBg.setStroke(dp(1), Color.parseColor("#FECACA"));
        }
        tvBadge.setBackground(badgeBg);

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

        long sMs = dayToStartMs(startDay);
        long eMs = dayToEndMs(endDay);
        tvDateRange.setText(Exporter.formatRangeLabel(sMs, eMs));
        btnStartDate.setText(startDay.length() > 0 ? startDay : "开始日期");
        btnEndDate.setText(endDay.length() > 0 ? endDay : "结束日期");

        String stage = sp.getString("stage", "");
        String detail = sp.getString("detail", "");
        int cur = sp.getInt("cur", 0);
        int total = sp.getInt("total", 0);

        if (stage.length() == 0) {
            tvStage.setText("等待微信启动");
            tvDetail.setText("请在 LSPosed 启用模块并勾选微信，强停重开微信后自动连接。");
            progressBar.setVisibility(View.GONE);
        } else {
            String s = stage;
            if (total > 0 && "导出中".equals(stage)) {
                s += "  (" + cur + "/" + total + ")";
                progressBar.setVisibility(View.VISIBLE);
                progressBar.setProgress(Math.min(100, cur * 100 / Math.max(1, total)));
            } else {
                progressBar.setVisibility(View.GONE);
            }
            tvStage.setText(s);
            tvDetail.setText(detail);
        }

        // 单一保存位置显示（消除目录与文件名的重复显示）
        String path = sp.getString("path", "");
        String zip = sp.getString("zip", "");
        String baseDir = path.length() > 0 ? path : ("内部存储/Documents/" + Out.DIR_NAME + "/");
        if (zip.length() == 0) {
            tvSaveInfo.setText("保存目录：" + baseDir);
        } else {
            tvSaveInfo.setText("最新文件：" + baseDir + zip);
        }

        String logText = sp.getString("log", "");
        tvLog.setText(logText.length() == 0 ? "暂无日志，打开微信后将实时显示。" : logText.trim());

        if (ts > 0) {
            tvTime.setText(new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(new Date(ts)));
        } else {
            tvTime.setText("");
        }
    }
}
