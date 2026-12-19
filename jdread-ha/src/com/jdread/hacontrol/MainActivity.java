package com.jdread.hacontrol;

import java.util.ArrayList;
import java.util.List;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Handler;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

/** 主界面：一个 PREF 配置入口 + 一个可控设备列表。全部代码构建 UI，避免布局资源兼容问题。 */
public class MainActivity extends Activity {

    private static final String PREF = "ha_cfg";
    private SharedPreferences sp;
    private Handler handler;
    private TextView status;
    private EntityAdapter adapter;
    private volatile boolean busy = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        sp = getSharedPreferences(PREF, MODE_PRIVATE);
        handler = new Handler();

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFFFFFFFF);

        TextView title = new TextView(this);
        title.setText("智能家居");
        title.setTextSize(24);
        title.setTextColor(0xFF000000);
        title.setPadding(24, 20, 24, 8);
        root.addView(title);

        status = new TextView(this);
        status.setTextSize(14);
        status.setTextColor(0xFF444444);
        status.setPadding(24, 0, 24, 12);
        root.addView(status);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setPadding(16, 4, 16, 12);

        Button refresh = new Button(this);
        refresh.setText("刷新设备");
        refresh.setTextSize(18);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        bp.setMargins(4, 0, 4, 0);
        refresh.setLayoutParams(bp);
        refresh.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { load(); }
        });
        bar.addView(refresh);

        Button settings = new Button(this);
        settings.setText("设置");
        settings.setTextSize(18);
        LinearLayout.LayoutParams bp2 = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        bp2.setMargins(4, 0, 4, 0);
        settings.setLayoutParams(bp2);
        settings.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, SettingsActivity.class));
            }
        });
        bar.addView(settings);
        root.addView(bar);

        ListView list = new ListView(this);
        list.setDividerHeight(2);
        list.setCacheColorHint(0xFFFFFFFF);
        adapter = new EntityAdapter(this);
        list.setAdapter(adapter);
        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            public void onItemClick(AdapterView<?> parent, View view, int pos, long id) {
                toggle(pos);
            }
        });
        root.addView(list, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
        showConfigHintIfNeeded();
        load();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 从设置页返回时自动重载，方便改完地址立刻生效
        showConfigHintIfNeeded();
        load();
    }

    private boolean configured() {
        String url = sp.getString("url", "");
        String token = sp.getString("token", "");
        return url.length() > 0 && token.length() > 0;
    }

    private void showConfigHintIfNeeded() {
        if (!configured()) {
            status.setText("尚未配置。请先点『设置』填入 HA 地址与长期令牌。");
        }
    }

    private void load() {
        if (!configured()) return;
        if (busy) return;
        busy = true;
        status.setText("正在读取设备…");
        final String url = sp.getString("url", "");
        final String token = sp.getString("token", "");
        new Thread(new Runnable() {
            public void run() {
                try {
                    final List<HaEntity> items = new HaClient(url, token).fetchStates();
                    handler.post(new Runnable() {
                        public void run() {
                            adapter.setItems(items);
                            status.setText("共 " + items.size() + " 个可控设备 · 点击开关");
                            busy = false;
                        }
                    });
                } catch (final Exception e) {
                    handler.post(new Runnable() {
                        public void run() {
                            status.setText("读取失败：" + friendly(e));
                            busy = false;
                        }
                    });
                }
            }
        }).start();
    }

    private void toggle(final int position) {
        if (busy) return;
        final HaEntity e = adapter.getItem(position);
        if (e == null) return;
        busy = true;
        status.setText("正在操作 " + e.name + " …");
        final String url = sp.getString("url", "");
        final String token = sp.getString("token", "");
        new Thread(new Runnable() {
            public void run() {
                try {
                    new HaClient(url, token).callService(e);
                    handler.post(new Runnable() {
                        public void run() {
                            // 只更新被点击的那一行，避免整屏重绘造成墨水屏闪烁
                            e.state = guessNextState(e);
                            adapter.notifyDataSetChanged();
                            status.setText("已操作：" + e.name);
                            busy = false;
                        }
                    });
                } catch (final Exception ex) {
                    handler.post(new Runnable() {
                        public void run() {
                            status.setText("操作失败：" + friendly(ex));
                            Toast.makeText(MainActivity.this, friendly(ex), Toast.LENGTH_SHORT).show();
                            busy = false;
                        }
                    });
                }
            }
        }).start();
    }

    /** 本地预测状态，仅用于即时反馈；下次『刷新设备』会以 HA 实际值为准。 */
    private static String guessNextState(HaEntity e) {
        String s = e.state == null ? "" : e.state.toLowerCase();
        if ("cover".equals(e.domain)) return "open".equals(s) ? "closed" : "open";
        if ("lock".equals(e.domain)) return "locked".equals(s) ? "unlocked" : "locked";
        if ("on".equals(s)) return "off";
        if ("off".equals(s)) return "on";
        // scene/script 执行后保持原值即可
        return e.state;
    }

    private static String friendly(Exception e) {
        String m = e.getMessage();
        if (m == null || m.length() == 0) return e.getClass().getSimpleName();
        if (m.length() > 160) m = m.substring(0, 160);
        return m;
    }

    private static class ViewHolder {
        TextView name;
        TextView state;
    }

    private class EntityAdapter extends BaseAdapter {
        private final List<HaEntity> items = new ArrayList<HaEntity>();
        private final Context ctx;

        EntityAdapter(Context c) { ctx = c; }

        void setItems(List<HaEntity> list) {
            items.clear();
            items.addAll(list);
            notifyDataSetChanged();
        }

        public int getCount() { return items.size(); }
        public HaEntity getItem(int i) { return items.get(i); }
        public long getItemId(int i) { return i; }

        public View getView(int position, View convertView, ViewGroup parent) {
            ViewHolder h;
            View v = convertView;
            if (v == null) {
                LinearLayout row = new LinearLayout(ctx);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setPadding(24, 20, 24, 20);
                row.setMinimumHeight(110);
                h = new ViewHolder();
                h.name = new TextView(ctx);
                h.name.setTextSize(21);
                h.name.setTextColor(0xFF000000);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                        LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                h.name.setLayoutParams(lp);
                row.addView(h.name);
                h.state = new TextView(ctx);
                h.state.setTextSize(19);
                h.state.setPadding(16, 0, 0, 0);
                row.addView(h.state);
                row.setTag(h);
                v = row;
            } else {
                h = (ViewHolder) v.getTag();
            }
            HaEntity e = items.get(position);
            h.name.setText(e.name);
            h.state.setText(e.stateLabel());
            if (e.isOn()) {
                v.setBackgroundColor(0xFFE8E8E8);
                h.state.setTextColor(0xFF000000);
                h.state.getPaint().setFakeBoldText(true);
            } else {
                v.setBackgroundColor(0xFFFFFFFF);
                h.state.setTextColor(0xFF666666);
                h.state.getPaint().setFakeBoldText(false);
            }
            return v;
        }
    }
}
