package io.github.x0wlx.wxexport;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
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
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 模块主界面（纯文字 + 语音转文字导出 · 卡片式 UI）
 */
public class MainActivity extends Activity {

    private static final String PREFS = "wxexport_status";

    private static final int C_BG = Color.parseColor("#F4F6F8");
    private static final int C_CARD = Color.parseColor("#FFFFFF");
    private static final int C_BORDER = Color.parseColor("#E5E9EF");
    private static final int C_GREEN = Color.parseColor("#07C160");
    private static final int C_GREEN_SOFT = Color.parseColor("#E8F8EF");
    private static final int C_RED = Color.parseColor("#D93025");
    private static final int C_RED_SOFT = Color.parseColor("#FDECEC");
    private static final int C_TEXT = Color.parseColor("#1A1D21");
    private static final int C_SUB = Color.parseColor("#6B7280");
    private static final int C_BTN_SEC = Color.parseColor("#EEF2F6");
    private static final int C_LOG_BG = Color.parseColor("#1D2228");
    private static final int C_LOG_FG = Color.parseColor("#D8E1EB");

    private TextView tvBadge, tvStage, tvDetail, tvScope, tvPath, tvTime, tvLog;
    private ProgressBar progressBar;
    private BroadcastReceiver rx;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private long lastSeen = 0;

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
    }

    private void saveSelection() {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putStringSet("selected_talkers", new HashSet<String>(selectedTalkers))
                .apply();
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

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(18), dp(16), dp(24));

        // 顶部标题栏
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(4), dp(4), dp(4), dp(14));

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
        tvSub.setText("纯文字 + 语音转文字 · v2.3");
        tvSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tvSub.setTextColor(C_SUB);
        tvSub.setPadding(0, dp(2), 0, 0);
        titleCol.addView(tvSub);
        header.addView(titleCol, tcLp);

        tvBadge = new TextView(this);
        tvBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tvBadge.setTypeface(Typeface.DEFAULT_BOLD);
        tvBadge.setPadding(dp(12), dp(6), dp(12), dp(6));
        header.addView(tvBadge);

        root.addView(header);

        // 卡片 1：状态与进度
        LinearLayout statusCard = makeCard();
        tvStage = new TextView(this);
        tvStage.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        tvStage.setTypeface(Typeface.DEFAULT_BOLD);
        tvStage.setTextColor(C_TEXT);
        statusCard.addView(tvStage);

        tvDetail = new TextView(this);
        tvDetail.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tvDetail.setTextColor(C_SUB);
        tvDetail.setPadding(0, dp(6), 0, dp(8));
        statusCard.addView(tvDetail);

        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.setVisibility(View.GONE);
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(6));
        pbLp.bottomMargin = dp(8);
        statusCard.addView(progressBar, pbLp);

        tvPath = new TextView(this);
        tvPath.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tvPath.setTextColor(C_SUB);
        statusCard.addView(tvPath);

        tvTime = new TextView(this);
        tvTime.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tvTime.setTextColor(Color.parseColor("#9CA3AF"));
        tvTime.setPadding(0, dp(4), 0, 0);
        statusCard.addView(tvTime);

        root.addView(statusCard, cardLp());

        // 卡片 2：导出范围与操作按钮
        LinearLayout actionCard = makeCard();
        TextView lblScope = new TextView(this);
        lblScope.setText("导出对象");
        lblScope.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        lblScope.setTextColor(C_SUB);
        actionCard.addView(lblScope);

        tvScope = new TextView(this);
        tvScope.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        tvScope.setTypeface(Typeface.DEFAULT_BOLD);
        tvScope.setTextColor(C_TEXT);
        tvScope.setPadding(0, dp(4), 0, dp(14));
        actionCard.addView(tvScope);

        // 主操作按钮：立即导出
        TextView btnExport = makePillButton("立即导出", C_GREEN, Color.WHITE);
        btnExport.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ArrayList<String> list = new ArrayList<String>(selectedTalkers);
                Status.requestExportNow(MainActivity.this, 0, list);
                String tip = list.isEmpty() ? "全部会话" : ("选定 " + list.size() + " 个会话");
                Toast.makeText(MainActivity.this, "已开始导出（" + tip + "）", Toast.LENGTH_SHORT).show();
            }
        });
        LinearLayout.LayoutParams mainBtnLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(46));
        mainBtnLp.bottomMargin = dp(10);
        actionCard.addView(btnExport, mainBtnLp);

        // 次级按钮排：选择联系人 / 打开目录 / 刷新
        LinearLayout subRow = new LinearLayout(this);
        subRow.setOrientation(LinearLayout.HORIZONTAL);

        TextView btnPick = makePillButton("选择联系人", C_BTN_SEC, C_TEXT);
        btnPick.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (contacts.isEmpty()) {
                    Status.requestContacts(MainActivity.this);
                    Toast.makeText(MainActivity.this, "正在从微信读取联系人，请稍候再点…", Toast.LENGTH_SHORT).show();
                } else {
                    showContactPicker();
                }
            }
        });
        LinearLayout.LayoutParams b1Lp = new LinearLayout.LayoutParams(0, dp(42), 1.2f);
        b1Lp.rightMargin = dp(8);
        subRow.addView(btnPick, b1Lp);

        TextView btnOpen = makePillButton("打开目录", C_BTN_SEC, C_TEXT);
        btnOpen.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openExportDir();
            }
        });
        LinearLayout.LayoutParams b2Lp = new LinearLayout.LayoutParams(0, dp(42), 1f);
        b2Lp.rightMargin = dp(8);
        subRow.addView(btnOpen, b2Lp);

        TextView btnRefresh = makePillButton("刷新", C_BTN_SEC, C_TEXT);
        btnRefresh.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Status.pingWeChat(MainActivity.this);
                Status.requestContacts(MainActivity.this);
                Toast.makeText(MainActivity.this, "正在刷新状态与联系人…", Toast.LENGTH_SHORT).show();
                render();
            }
        });
        LinearLayout.LayoutParams b3Lp = new LinearLayout.LayoutParams(0, dp(42), 0.8f);
        subRow.addView(btnRefresh, b3Lp);

        actionCard.addView(subRow);
        root.addView(actionCard, cardLp());

        // 卡片 3：运行日志终端
        LinearLayout logCard = makeCard();
        TextView logHeader = new TextView(this);
        logHeader.setText("实时运行日志");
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

    private LinearLayout makeCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(16), dp(16), dp(16));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(C_CARD);
        bg.setCornerRadius(dp(16));
        bg.setStroke(dp(1), C_BORDER);
        card.setBackground(bg);
        return card;
    }

    private LinearLayout.LayoutParams cardLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(12);
        return lp;
    }

    private TextView makePillButton(String text, int bgColor, int fgColor) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(fgColor);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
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

    private void showContactPicker() {
        final Set<String> tempSel = new LinkedHashSet<String>(selectedTalkers);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(10), dp(16), dp(4));

        final EditText etSearch = new EditText(this);
        etSearch.setHint("搜索备注 / 昵称 / wxid…");
        etSearch.setSingleLine(true);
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

        TextView bAll = makePillButton("全选当前", C_BTN_SEC, C_TEXT);
        LinearLayout.LayoutParams o1 = new LinearLayout.LayoutParams(0, dp(36), 1f);
        o1.rightMargin = dp(8);
        ops.addView(bAll, o1);

        TextView bClear = makePillButton("清空(导出全部)", C_BTN_SEC, C_TEXT);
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
                        Toast.makeText(MainActivity.this, "已请求微信刷新联系人列表…", Toast.LENGTH_SHORT).show();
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
        boolean live = lastSeen > 0 && System.currentTimeMillis() - lastSeen < 7000;

        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setCornerRadius(dp(99));
        if (live) {
            tvBadge.setText("● 已挂载微信");
            tvBadge.setTextColor(C_GREEN);
            badgeBg.setColor(C_GREEN_SOFT);
        } else {
            tvBadge.setText("● 未检测到");
            tvBadge.setTextColor(C_RED);
            badgeBg.setColor(C_RED_SOFT);
        }
        tvBadge.setBackground(badgeBg);

        if (selectedTalkers.isEmpty()) {
            tvScope.setText("全部会话" + (contacts.isEmpty() ? "（打开微信后自动加载）" : " · 共 " + contacts.size() + " 个"));
        } else {
            StringBuilder sb = new StringBuilder();
            int n = 0;
            for (String t : selectedTalkers) {
                if (n > 0) sb.append("、");
                sb.append(lookupContactName(t));
                n++;
                if (n >= 3) break;
            }
            if (selectedTalkers.size() > 3) sb.append(" 等");
            tvScope.setText("已选 " + selectedTalkers.size() + " 个（" + sb + "）");
        }

        String stage = sp.getString("stage", "");
        String detail = sp.getString("detail", "");
        int cur = sp.getInt("cur", 0);
        int total = sp.getInt("total", 0);

        if (stage.length() == 0) {
            tvStage.setText("等待微信启动");
            tvDetail.setText("在 LSPosed 启用模块并勾选微信，强停重开微信后即可自动连接。");
            progressBar.setVisibility(View.GONE);
        } else {
            String s = stage;
            if (total > 0 && "导出中".equals(stage)) {
                s += "  (" + cur + " / " + total + ")";
                progressBar.setVisibility(View.VISIBLE);
                progressBar.setProgress(Math.min(100, cur * 100 / Math.max(1, total)));
            } else {
                progressBar.setVisibility(View.GONE);
            }
            tvStage.setText(s);
            tvDetail.setText(detail);
        }

        String path = sp.getString("path", "");
        String zip = sp.getString("zip", "");
        if (path.length() == 0 && zip.length() == 0) {
            tvPath.setText("目录：内部存储/Documents/" + Out.DIR_NAME + "/");
        } else {
            String s = "目录：" + path;
            if (zip.length() > 0) s += "\n文件：" + zip;
            tvPath.setText(s);
        }

        String logText = sp.getString("log", "");
        tvLog.setText(logText.length() == 0 ? "暂无日志，打开微信后将实时显示。" : logText.trim());

        if (ts > 0) {
            tvTime.setText("更新于 " + new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date(ts)));
        } else {
            tvTime.setText("");
        }
    }

    private void openExportDir() {
        try {
            Uri uri = Uri.parse("content://com.android.externalstorage.documents/document/"
                    + Uri.encode("primary:Documents/" + Out.DIR_NAME));
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(uri, "vnd.android.document/directory");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(i);
        } catch (Throwable e) {
            Toast.makeText(this, "请到文件管理查看：" + Out.displayPath(), Toast.LENGTH_LONG).show();
        }
    }
}
