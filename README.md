# VNC-HM-control-hub

智能家居中控系统 —— 基于 [Home Assistant](https://www.home-assistant.io/) 的 Web 控制中心 + 独立运行的 Android 应用。

项目包含两个可独立使用的交付物：

| 目录 | 说明 |
|---|---|
| `smart-home-hub/` | Web 版控制中心：aiohttp 后端 + 单页前端，可在任意局域网设备上通过浏览器访问 |
| `android-hub/` | Android 版：把 Web 前端与 HA 通信层一起打包进 APK，**完全独立运行**，不需要电脑上跑任何服务 |

---

## 一、核心能力

- **实时状态**：WebSocket 长连接订阅 HA `state_changed`，传感器读数毫秒级刷新
- **按房间分组**：依据 HA 区域/设备注册表自动归类设备
- **设备控制**：开关、亮度、空调温度/模式/风速、插座、媒体播放与音量、窗帘、数字/选择项
- **统计下钻**：可控设备数 / 运行中 / 平均温度 / 实时功率 四个统计卡片可点击，弹出明细列出具体设备与数值
- **环境面板**：温湿度、功率、电量、照明、门窗与人体感应等传感器实时读数
- **中英文混排**：属性参数与状态值统一翻译为中文，设备名称保留原样
- **多比例适配**：手机、平板、折叠屏（展开/折叠）布局均已验证无横向溢出

---

## 二、Android 版（独立运行）

**安装包**：`android-hub/output/smart-home-hub.apk`（约 45 KB）

- 包名 `com.volcano.smarthub`，minSdk 21 / targetSdk 34
- Web UI 打包在 `assets/www/`，从 `file:///android_asset/www/index.html` 本地加载
- `HaClient.java` 在设备端直接与 HA 通信：REST 代理状态/配置/服务调用，WebSocket 拉取区域/设备/实体注册表并订阅 `state_changed`
- 首次启动弹出「HA 连接设置」，填写 Home Assistant 地址与长期访问令牌；之后可在侧栏「HA 连接设置」中修改
- **不需要电脑上的 Web 服务**，手机装好即可独立使用

### 构建

```bash
cd android-hub
bash build.sh
```

依赖 Android SDK（build-tools 34.0.0 + platform android-34）与 Android Studio 自带 JBR。
注意源码使用 Java 8 语法，**不能使用 lambda 表达式**（需改用匿名类）。

`build.sh` 会自动从 `../smart-home-hub/static/` 同步前端资源到 `assets/www/`，并把 `index.html` 中的
`/static/...` 绝对路径改写为相对路径，因此修改前端后重新构建即可。

---

## 三、Web 版

### 运行

```bash
pip install aiohttp
python smart-home-hub/server.py
```

默认监听 `0.0.0.0:8088`，浏览器访问 `http://<本机IP>:8088/`。

### 配置

复制 `smart-home-hub/config.example.json` 为 `smart-home-hub/config.json`，填写：

```json
{
  "ha_url": "http://192.168.50.2:8123",
  "token": "<你的 HA 长期访问令牌>"
}
```

也可以在网页左下角「系统信息」中直接编辑，保存后会自动重连并刷新全站（令牌在界面上脱敏显示，留空表示保持原值）。

> ⚠️ `config.json` 含访问令牌，已在 `.gitignore` 中排除，不会提交到仓库。

### 为什么需要后端

Home Assistant 默认未开启 CORS，静态页面无法直接跨域调用 `/api/*`。
后端负责注入令牌并转发请求，同时也承担 WebSocket 事件桥接。

---

## 四、获取 Home Assistant 长期访问令牌

在 HA 左侧栏「我的个人资料」页面底部「长期访问令牌」中创建。
Web 版也可通过 `create_llat.py` 用 refresh token 自动换取（需要先准备 `ha-refresh-token.txt`）。

---

## 五、安全说明

- 仓库中不包含任何访问令牌、令牌文件或 HA 私有配置（见 `.gitignore`）
- APK 使用 Android 调试签名（debug keystore），适用于个人分发；如需上架应用商店请改用正式签名
- Web 版依赖 HTTP 明文通信，若在公网暴露请自行配置 HTTPS 与访问控制

---

## 六、许可

仅供个人与家庭场景使用。
