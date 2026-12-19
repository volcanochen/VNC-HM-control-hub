package com.volcano.smarthub;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Toast;

/** 智能家居控制中心 —— 完全独立运行的 WebView 应用 */
public class MainActivity extends Activity {

    private WebView web;
    private HaClient ha;
    private static WebView webRef;

    @Override
    protected void onCreate(Bundle savedInstanceState){
        super.onCreate(savedInstanceState);

        // 全面屏 / 刘海屏适配：内容延伸到状态栏下方，由网页自身处理安全区
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P){
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            getWindow().setAttributes(lp);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP){
            getWindow().setStatusBarColor(Color.parseColor("#0B1020"));
            getWindow().setNavigationBarColor(Color.parseColor("#0B1020"));
        }

        ha = new HaClient(this);
        webRef = web = new WebView(this);
        web.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        web.setBackgroundColor(Color.parseColor("#0B1020"));
        setContentView(web);

        configureWebView();

        // 页面来自 APK 内置 assets，不依赖电脑服务
        web.loadUrl("file:///android_asset/www/index.html");
        ha.startBridge();

        if (!ha.ready()) showSettingsDialog();
    }

    private void configureWebView(){
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(false);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setDisplayZoomControls(false);
        s.setCacheMode(WebSettings.LOAD_NO_CACHE);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(true);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP){
            s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        }
        web.setWebChromeClient(new WebChromeClient());
        web.addJavascriptInterface(new JsBridge(), "AndroidHub");
        web.setWebViewClient(new WebViewClient(){
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, String url){
                if (url.startsWith("file:///android_asset/")){ v.loadUrl(url); return true; }
                return true; // 应用内不打开外部链接
            }
        });
    }

    /** 由 HaClient 推送 HA 事件到网页 */
    static void postToWeb(final String json){
        final WebView w = webRef;
        if (w == null) return;
        w.post(new Runnable(){
            @Override public void run(){
                w.evaluateJavascript("if(window.__haPush)window.__haPush(" + org.json.JSONObject.quote(json) + ");", null);
            }
        });
    }

    private void showSettingsDialog(){
        final EditText urlInput = new EditText(this);
        urlInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        urlInput.setHint("http://192.168.50.2:8123");
        urlInput.setText(ha.getUrl().isEmpty() ? "http://192.168.50.2:8123" : ha.getUrl());
        urlInput.setSelection(urlInput.getText().length());

        final EditText tokenInput = new EditText(this);
        tokenInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        tokenInput.setHint("长期访问令牌");

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = (int)(12 * getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad, pad, pad);
        box.addView(urlInput);
        box.addView(tokenInput);

        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("连接 Home Assistant")
                .setMessage("输入 HA 地址与长期访问令牌（令牌可留空，之后在网页「系统信息」中配置）")
                .setView(box)
                .setPositiveButton("保存", null)
                .setNegativeButton("稍后", null)
                .setCancelable(ha.hasUrl())
                .create();
        dialog.setOnShowListener(new android.content.DialogInterface.OnShowListener(){
            @Override public void onShow(android.content.DialogInterface d){
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(new android.view.View.OnClickListener(){
                    @Override public void onClick(android.view.View v){
                        String u = HaClient.norm(urlInput.getText().toString());
                        String t = tokenInput.getText().toString().trim();
                        if (!u.startsWith("http://") && !u.startsWith("https://")) u = "http://" + u;
                        if (t.isEmpty()){
                            ha.save(u, "");
                            dialog.dismiss();
                            web.reload();
                            return;
                        }
                        final String fu = u, ft = t;
                        Toast.makeText(MainActivity.this, "正在连接…", Toast.LENGTH_SHORT).show();
                        new Thread(new Runnable(){
                            @Override public void run(){
                                final String err = ha.validate(fu, ft);
                                runOnUiThread(new Runnable(){
                                    @Override public void run(){
                                        if (err == null){
                                            ha.save(fu, ft);
                                            ha.restartBridge();
                                            dialog.dismiss();
                                            Toast.makeText(MainActivity.this, "已连接 Home Assistant", Toast.LENGTH_SHORT).show();
                                            web.reload();
                                        } else {
                                            Toast.makeText(MainActivity.this, err, Toast.LENGTH_LONG).show();
                                        }
                                    }
                                });
                            }
                        }).start();
                    }
                });
            }
        });
        dialog.show();
    }

    @Override public void onBackPressed(){
        if (web != null && web.canGoBack()) web.goBack();
        else super.onBackPressed();
    }
    @Override protected void onResume(){ super.onResume(); if (web != null) web.onResume(); }
    @Override protected void onPause(){ if (web != null) web.onPause(); super.onPause(); }
    @Override protected void onDestroy(){ webRef = null; if (web != null) web.destroy(); super.onDestroy(); }

    /** 供网页调用的 JS 桥 */
    private class JsBridge {
        @JavascriptInterface public boolean isStandalone(){ return true; }
        @JavascriptInterface public boolean haReady(){ return ha.ready(); }
        @JavascriptInterface public String getHubUrl(){ return ha.getUrl(); }
        @JavascriptInterface public String apiCall(String method, String path, String body){
            return ha.apiCall(method, path, body == null ? "" : body);
        }
        @JavascriptInterface public void openSettings(){
            runOnUiThread(new Runnable(){
                @Override public void run(){ showSettingsDialog(); }
            });
        }
        @JavascriptInterface public void reload(){
            runOnUiThread(new Runnable(){
                @Override public void run(){ web.reload(); }
            });
        }
    }
}
