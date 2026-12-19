package com.jdread.hacontrol;

import android.app.Activity;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Handler;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/** 设置地址与长期令牌。UI 代码构建，字体放大适配墨水屏。 */
public class SettingsActivity extends Activity {

    private static final String PREF = "ha_cfg";
    private SharedPreferences sp;
    private Handler handler;
    private EditText urlEdit;
    private EditText tokenEdit;
    private TextView hint;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        sp = getSharedPreferences(PREF, MODE_PRIVATE);
        handler = new Handler();

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFFFFFFFF);

        TextView title = new TextView(this);
        title.setText("连接设置");
        title.setTextSize(24);
        title.setTextColor(0xFF000000);
        title.setPadding(24, 20, 24, 12);
        root.addView(title);

        TextView l1 = new TextView(this);
        l1.setText("HA 地址（仅支持 http，如 http://192.168.1.10:8123）");
        l1.setTextSize(15);
        l1.setTextColor(0xFF333333);
        l1.setPadding(24, 8, 24, 4);
        root.addView(l1);

        urlEdit = new EditText(this);
        urlEdit.setTextSize(18);
        urlEdit.setSingleLine(true);
        urlEdit.setHint("http://192.168.1.10:8123");
        urlEdit.setText(sp.getString("url", ""));
        urlEdit.setPadding(20, 14, 20, 14);
        root.addView(urlEdit, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        TextView l2 = new TextView(this);
        l2.setText("长期访问令牌（HA 个人资料 → 安全 → 创建令牌）");
        l2.setTextSize(15);
        l2.setTextColor(0xFF333333);
        l2.setPadding(24, 16, 24, 4);
        root.addView(l2);

        tokenEdit = new EditText(this);
        tokenEdit.setTextSize(16);
        tokenEdit.setHint("粘贴 token");
        tokenEdit.setText(sp.getString("token", ""));
        tokenEdit.setPadding(20, 14, 20, 14);
        root.addView(tokenEdit, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        hint = new TextView(this);
        hint.setText("提示：阅读器只支持 2.4G WiFi，HA 请与阅读器在同一局域网且用 http。");
        hint.setTextSize(14);
        hint.setTextColor(0xFF555555);
        hint.setPadding(24, 12, 24, 12);
        root.addView(hint);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setPadding(16, 8, 16, 8);

        Button test = new Button(this);
        test.setText("测试");
        test.setTextSize(18);
        LinearLayout.LayoutParams p1 = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        p1.setMargins(4, 0, 4, 0);
        test.setLayoutParams(p1);
        test.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { testConnection(); }
        });
        bar.addView(test);

        Button save = new Button(this);
        save.setText("保存并返回");
        save.setTextSize(18);
        LinearLayout.LayoutParams p2 = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        p2.setMargins(4, 0, 4, 0);
        save.setLayoutParams(p2);
        save.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { saveAndFinish(); }
        });
        bar.addView(save);
        root.addView(bar);

        setContentView(root);
    }

    private void saveAndFinish() {
        sp.edit()
                .putString("url", urlEdit.getText().toString().trim())
                .putString("token", tokenEdit.getText().toString().trim())
                .commit();
        Toast.makeText(this, "已保存", Toast.LENGTH_SHORT).show();
        finish();
    }

    private void testConnection() {
        final String url = urlEdit.getText().toString().trim();
        final String token = tokenEdit.getText().toString().trim();
        if (url.length() == 0 || token.length() == 0) {
            hint.setText("请先填写地址和令牌。");
            return;
        }
        if (!url.startsWith("http://")) {
            hint.setText("地址必须以 http:// 开头（Android 4.4 对 https 支持很差）。");
            return;
        }
        hint.setText("正在连接…");
        new Thread(new Runnable() {
            public void run() {
                try {
                    new HaClient(url, token).test();
                    handler.post(new Runnable() {
                        public void run() { hint.setText("连接成功 ✓ 可保存返回。"); }
                    });
                } catch (final Exception e) {
                    handler.post(new Runnable() {
                        public void run() {
                            String m = e.getMessage();
                            hint.setText("连接失败：" + (m == null ? e.getClass().getSimpleName() : m));
                        }
                    });
                }
            }
        }).start();
    }
}
