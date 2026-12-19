package com.volcano.smarthub;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.URL;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.Map;

/**
 * 直连 Home Assistant 的轻量客户端：
 * - REST 代理（状态/配置/服务调用），注入长期令牌
 * - WebSocket 拉取注册表（区域/设备/实体）
 * - 长连接订阅 state_changed，推送给网页
 * 完全在设备本地运行，不依赖电脑上的中控服务。
 */
class HaClient {

    static final String PREFS = "hub_prefs";
    static final String KEY_URL = "ha_url";
    static final String KEY_TOKEN = "ha_token";

    private final Context ctx;
    private final SharedPreferences prefs;
    private volatile String url = "";
    private volatile String token = "";
    private volatile String registryJson = "{\"areas\":[],\"devices\":[],\"entities\":[]}";
    private volatile boolean running = false;
    private Thread bridgeThread;
    private final Object bridgeLock = new Object();

    HaClient(Context ctx){
        this.ctx = ctx;
        this.prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        this.url = norm(prefs.getString(KEY_URL, ""));
        this.token = prefs.getString(KEY_TOKEN, "").trim();
    }

    static String norm(String s){
        if (s == null) return "";
        String v = s.trim();
        while (v.endsWith("/")) v = v.substring(0, v.length() - 1);
        return v;
    }

    String getUrl(){ return url; }
    String getToken(){ return token; }
    boolean ready(){ return !url.isEmpty() && !token.isEmpty(); }
    boolean hasUrl(){ return !url.isEmpty(); }

    void save(String newUrl, String newToken){
        url = norm(newUrl);
        if (newToken != null && !newToken.trim().isEmpty()) token = newToken.trim();
        prefs.edit().putString(KEY_URL, url).putString(KEY_TOKEN, token).apply();
        registryJson = "{\"areas\":[],\"devices\":[],\"entities\":[]}";
    }

    /** 校验 HA 地址与令牌是否可用，返回 null 表示成功，否则返回错误信息 */
    String validate(String candidateUrl, String candidateToken){
        HttpURLConnection c = null;
        try{
            String u = norm(candidateUrl) + "/api/";
            c = (HttpURLConnection)new URL(u).openConnection();
            c.setRequestMethod("GET");
            c.setConnectTimeout(7000);
            c.setReadTimeout(7000);
            c.setRequestProperty("Authorization", "Bearer " + candidateToken);
            int st = c.getResponseCode();
            if (st == 200) return null;
            return "连接失败：HTTP " + st;
        }catch(Exception e){
            return "无法连接：" + (e.getMessage() == null ? e.toString() : e.getMessage());
        }finally{
            if (c != null) c.disconnect();
        }
    }

    /** JS 桥统一入口：返回 {"status":N,"body":"..."} */
    String apiCall(String method, String path, String body){
        try{
            if ("/api/settings".equals(path)){
                if ("GET".equals(method)) return settingsGet();
                return settingsPost(body);
            }
            if (!ready()) return result(401, "{\"error\":\"未配置 HA 地址或令牌\"}");
            if ("/api/states".equals(path)) return proxy("GET", "/api/states", null);
            if ("/api/config".equals(path)) return proxy("GET", "/api/config", null);
            if ("/api/registry".equals(path)){
                if (!registryJson.contains("\"areas\":[]") || registryJson.contains("\"devices\":[") && registryJson.length() > 60){
                    // 已有缓存则直接用；否则拉取
                }
                if (registryJson.length() < 50) registryJson = fetchRegistry();
                return result(200, registryJson);
            }
            if (path != null && path.startsWith("/api/services/")) return proxy("POST", path, body);
            return result(404, "{\"error\":\"not found\"}");
        }catch(Exception e){
            return result(502, "{\"error\":" + quote(e.getMessage() == null ? e.toString() : e.getMessage()) + "}");
        }
    }

    private String settingsGet(){
        JSONObject o = new JSONObject();
        try{
            o.put("ha_url", url);
            String masked = token.length() > 12 ? token.substring(0, 6) + "…" + token.substring(token.length() - 4) : (token.isEmpty() ? "" : "…");
            o.put("token_masked", masked);
            o.put("has_token", !token.isEmpty());
        }catch(Exception ignored){}
        return result(200, o.toString());
    }

    private String settingsPost(String body){
        try{
            JSONObject in = new JSONObject(body == null ? "{}" : body);
            String newUrl = norm(in.optString("ha_url", ""));
            String newToken = in.optString("token", "").trim();
            boolean keep = in.optBoolean("keep_token", false);
            if (newToken.isEmpty() && keep) newToken = token;
            if (!newUrl.startsWith("http://") && !newUrl.startsWith("https://"))
                return result(400, "{\"error\":\"地址必须以 http:// 或 https:// 开头\"}");
            if (newToken.isEmpty()) return result(400, "{\"error\":\"令牌不能为空\"}");
            String err = validate(newUrl, newToken);
            if (err != null) return result(400, "{\"error\":" + quote(err) + "}");
            save(newUrl, newToken);
            restartBridge();
            JSONObject ok = new JSONObject();
            ok.put("ok", true); ok.put("ha_url", url); ok.put("entities", 0);
            return result(200, ok.toString());
        }catch(Exception e){
            return result(400, "{\"error\":" + quote(e.getMessage() == null ? e.toString() : e.getMessage()) + "}");
        }
    }

    private String proxy(String method, String path, String body){
        HttpURLConnection c = null;
        try{
            c = (HttpURLConnection)new URL(url + path).openConnection();
            c.setRequestMethod(method);
            c.setConnectTimeout(12000);
            c.setReadTimeout(15000);
            c.setRequestProperty("Authorization", "Bearer " + token);
            c.setRequestProperty("Content-Type", "application/json");
            if ("POST".equals(method)){
                c.setDoOutput(true);
                OutputStream os = c.getOutputStream();
                os.write((body == null ? "{}" : body).getBytes("UTF-8"));
                os.flush(); os.close();
            }
            int st = c.getResponseCode();
            InputStream is = st < 400 ? c.getInputStream() : c.getErrorStream();
            String text = is == null ? "" : readAll(is);
            return result(st, text);
        }catch(Exception e){
            return result(502, "{\"error\":" + quote(e.getMessage() == null ? e.toString() : e.getMessage()) + "}");
        }finally{
            if (c != null) c.disconnect();
        }
    }

    /** 通过 HA WebSocket 拉取区域/设备/实体注册表 */
    private String fetchRegistry(){
        Ws ws = null;
        try{
            ws = new Ws(url, token);
            ws.connect();
            ws.send("{\"type\":\"auth\",\"access_token\":" + quote(token) + "}");
            boolean authed = false;
            for (int i = 0; i < 12 && !authed; i++){
                String m = ws.read();
                if (m == null) break;
                if (m.contains("\"auth_ok\"")) authed = true;
                if (m.contains("\"auth_invalid\"")) break;
            }
            if (!authed) return "{\"areas\":[],\"devices\":[],\"entities\":[]}";
            ws.send("{\"id\":1,\"type\":\"config/area_registry/list\"}");
            ws.send("{\"id\":2,\"type\":\"config/device_registry/list\"}");
            ws.send("{\"id\":3,\"type\":\"config/entity_registry/list\"}");
            JSONArray areas = null, devices = null, entities = null;
            int got = 0;
            for (int i = 0; i < 30 && got < 3; i++){
                String m = ws.read();
                if (m == null) break;
                JSONObject o = new JSONObject(m);
                int id = o.optInt("id", -1);
                if (o.optBoolean("success") && id >= 1 && id <= 3){
                    JSONArray r = o.optJSONArray("result");
                    if (id == 1) areas = r;
                    else if (id == 2) devices = r;
                    else entities = r;
                    got++;
                }
            }
            JSONObject reg = new JSONObject();
            reg.put("areas", areas == null ? new JSONArray() : areas);
            reg.put("devices", devices == null ? new JSONArray() : devices);
            reg.put("entities", entities == null ? new JSONArray() : entities);
            registryJson = reg.toString();
            return registryJson;
        }catch(Exception e){
            return "{\"areas\":[],\"devices\":[],\"entities\":[]}";
        }finally{
            if (ws != null) ws.close();
        }
    }

    void startBridge(){
        synchronized(bridgeLock){
            if (running) return;
            running = true;
        }
        bridgeThread = new Thread(new Runnable(){
            @Override public void run(){ bridgeLoop(); }
        }, "ha-event-bridge");
        bridgeThread.setDaemon(true);
        bridgeThread.start();
    }

    private void stopBridge(){
        synchronized(bridgeLock){ running = false; }
        if (bridgeThread != null){ bridgeThread.interrupt(); bridgeThread = null; }
    }

    void restartBridge(){
        stopBridge();
        startBridge();
    }

    private void bridgeLoop(){
        while (running){
            Ws ws = null;
            try{
                if (!ready()){ Thread.sleep(2000); continue; }
                ws = new Ws(url, token);
                ws.connect();
                ws.send("{\"type\":\"auth\",\"access_token\":" + quote(token) + "}");
                boolean authed = false;
                for (int i = 0; i < 12 && !authed; i++){
                    String m = ws.read();
                    if (m == null) break;
                    if (m.contains("\"auth_ok\"")) authed = true;
                    if (m.contains("\"auth_invalid\"")) break;
                }
                if (!authed){ ws.close(); Thread.sleep(5000); continue; }
                // 初次连接推送完整快照
                String states = proxy("GET", "/api/states", null);
                String body = new JSONObject(states).optString("body", "[]");
                push("{\"type\":\"snapshot\",\"data\":" + body + "}");
                ws.send("{\"id\":1,\"type\":\"subscribe_events\",\"event_type\":\"state_changed\"}");
                while (running){
                    String m = ws.read();
                    if (m == null) break;
                    try{
                        JSONObject msg = new JSONObject(m);
                        if (!"event".equals(msg.optString("type"))) continue;
                        JSONObject ev = msg.optJSONObject("event");
                        if (ev == null || !"state_changed".equals(ev.optString("event_type"))) continue;
                        JSONObject data = ev.optJSONObject("data");
                        if (data == null) continue;
                        String eid = data.optString("entity_id", "");
                        Object ns = data.opt("new_state");
                        JSONObject out = new JSONObject();
                        out.put("type", "state_changed");
                        out.put("entity_id", eid);
                        out.put("data", ns == null ? JSONObject.NULL : ns);
                        push(out.toString());
                   }catch(Exception ignored){}
                }
            }catch(Exception e){
                // 断线重试
            }finally{
                if (ws != null) ws.close();
            }
            if (running){
                try{ Thread.sleep(3000); }catch(InterruptedException ie){ break; }
            }
        }
    }

    private void push(final String json){
        MainActivity.postToWeb(json);
    }

    private static String result(int status, String body){
        try{
            JSONObject o = new JSONObject();
            o.put("status", status);
            o.put("body", body == null ? "" : body);
            return o.toString();
        }catch(Exception e){ return "{\"status\":502,\"body\":\"{}\"}"; }
    }

    private static String quote(String s){ return JSONObject.quote(s); }

    private static String readAll(InputStream is) throws Exception{
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = is.read(buf)) != -1) bos.write(buf, 0, n);
        return new String(bos.toByteArray(), "UTF-8");
    }

    /** 最小 WebSocket 客户端：支持文本帧、掩码、ping/pong、close */
    static class Ws {
        private final String base;
        private final String token;
        private Socket socket;
        private InputStream in;
        private OutputStream out;

        Ws(String baseUrl, String token){
            this.base = norm(baseUrl);
            this.token = token;
        }

        void connect() throws Exception{
            String wsUrl = base.replace("http://", "ws://").replace("https://", "wss://") + "/api/websocket";
            URI uri = new URI(wsUrl);
            String scheme = uri.getScheme();
            int port = uri.getPort() >= 0 ? uri.getPort() : ("wss".equals(scheme) ? 443 : 80);
            socket = new Socket();
            socket.connect(new InetSocketAddress(uri.getHost(), port), 10000);
            socket.setSoTimeout(20000);
            in = socket.getInputStream();
            out = socket.getOutputStream();
            byte[] keyBytes = new byte[16];
            new SecureRandom().nextBytes(keyBytes);
            String key = Base64.encodeToString(keyBytes, Base64.NO_WRAP);
            String path = uri.getPath() == null || uri.getPath().isEmpty() ? "/" : uri.getPath();
            String req = "GET " + path + " HTTP/1.1\r\n"
                    + "Host: " + uri.getHost() + ":" + port + "\r\n"
                    + "Upgrade: websocket\r\n"
                    + "Connection: Upgrade\r\n"
                    + "Sec-WebSocket-Key: " + key + "\r\n"
                    + "Sec-WebSocket-Version: 13\r\n\r\n";
            out.write(req.getBytes("UTF-8"));
            out.flush();
            // 读到响应头结束
            ByteArrayOutputStream hdr = new ByteArrayOutputStream();
            int b;
            int crlf = 0;
            while ((b = in.read()) != -1){
                hdr.write(b);
                if (b == '\n') crlf++;
                else if (b == '\r'){ /* count on next \n */ }
                else crlf = 0;
                if (crlf >= 2) break;
            }
            String head = new String(hdr.toByteArray(), "ISO-8859-1");
            if (!head.contains("101")) throw new Exception("WebSocket handshake failed");
        }

        void send(String text) throws Exception{
            byte[] payload = text.getBytes("UTF-8");
            ByteArrayOutputStream f = new ByteArrayOutputStream();
            f.write(0x81); // FIN + text
            int len = payload.length;
            byte[] mask = new byte[4];
            new SecureRandom().nextBytes(mask);
            if (len < 126){ f.write(0x80 | len); }
            else if (len < 65536){ f.write(0x80 | 126); f.write((len >> 8) & 0xff); f.write(len & 0xff); }
            else { f.write(0x80 | 127); for (int i = 7; i >= 0; i--) f.write((len >> (i * 8)) & 0xff); }
            f.write(mask, 0, 4);
            for (int i = 0; i < len; i++) f.write(payload[i] ^ mask[i % 4]);
            out.write(f.toByteArray());
            out.flush();
        }

        String read() throws Exception{
            while (true){
                int b0 = in.read();
                if (b0 < 0) return null;
                int b1 = in.read();
                if (b1 < 0) return null;
                int opcode = b0 & 0x0f;
                boolean masked = (b1 & 0x80) != 0;
                long len = b1 & 0x7f;
                if (len == 126){ len = (in.read() << 8) | in.read(); }
                else if (len == 127){ long v = 0; for (int i = 0; i < 8; i++) v = (v << 8) | in.read(); len = v; }
                byte[] mask = null;
                if (masked){ mask = new byte[4]; readFully(mask); }
                byte[] data = new byte[(int)len];
                readFully(data);
                if (masked){ for (int i = 0; i < data.length; i++) data[i] ^= mask[i % 4]; }
                if (opcode == 0x8) return null;               // close
                if (opcode == 0x9){ sendPong(data); continue; } // ping
                if (opcode == 0xA) continue;                   // pong
                if (opcode == 0x1) return new String(data, "UTF-8");
                // 其他帧类型（continuation/binary）忽略
            }
        }

        private void readFully(byte[] b) throws Exception{
            int off = 0;
            while (off < b.length){
                int n = in.read(b, off, b.length - off);
                if (n < 0) throw new Exception("socket closed");
                off += n;
            }
        }

        private void sendPong(byte[] data) throws Exception{
            ByteArrayOutputStream f = new ByteArrayOutputStream();
            f.write(0x8A);
            int len = data.length;
            byte[] mask = new byte[4];
            new SecureRandom().nextBytes(mask);
            if (len < 126) f.write(0x80 | len);
            else { f.write(0x80 | 126); f.write((len >> 8) & 0xff); f.write(len & 0xff); }
            f.write(mask, 0, 4);
            for (int i = 0; i < len; i++) f.write(data[i] ^ mask[i % 4]);
            out.write(f.toByteArray());
            out.flush();
        }

        void close(){
            try{ if (socket != null) socket.close(); }catch(Exception ignored){}
        }
    }
}
