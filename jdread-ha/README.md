# JDRead → Home Assistant 极简控制端

一个为 JDRead（Android 4.4.2 / API 19 / armeabi-v7a / 墨水屏）定制的极简 App：
**纯原生 Java，不依赖 WebView、不依赖 Google 服务、不依赖 AppCompat**，
通过 Home Assistant 的 REST API 直接控制你家里的灯、开关、插座、窗帘、锁、场景等。

安装包 `output/jdread-ha-control.apk` 仅 21 KB。

---

## 一、它做什么 / 不做什么

- 拉取 HA 里所有**可控**实体（light / switch / fan / input_boolean / media_player / cover / lock / scene / script / automation / climate），显示成大按钮。
- 点一下 → 调 HA 的 `toggle` / `open_cover` / `lock` / `turn_on` 等服务。
- 按钮状态：开=灰底黑字加粗，关=白底灰字；点击后本地即时反馈，**点『刷新设备』以 HA 实际状态为准**。
- 过滤掉只读实体（sensor、person 等），减少墨水屏刷新次数。
- 设置页可填地址、令牌并做连接测试。

不做：配网、发现设备、语音、推送。这些交给 HA 和米家集成去做。

---

## 二、前置条件（HA 侧）—— 已在本机部署完成 ✅

本机已通过 **Docker（Docker Desktop + WSL2 后端）** 部署好 HA，并完成初始化：

| 项目 | 值 |
|---|---|
| 部署方式 | `docker run` 容器（镜像 `homeassistant/home-assistant:stable`，国内源 docker.m.daocloud.io） |
| 配置目录 | `ha-config/`（含已解压的 `custom_components/xiaomi_miot`，即 Xiaomi Miot Auto v1.1.6） |
| 本机访问 | http://127.0.0.1:8123 |
| 局域网访问 | **http://192.168.50.111:8123**（唯一可用地址；50.3 不通，勿用） |

> **⚠️ 本机浏览器打不开 192.168.50.111 的原因**：机器上有系统代理（127.0.0.1:7765），代理只豁免 localhost，
> 访问局域网 IP 的请求被代理接管后失败（502）。HA 本身没问题——绕过代理直连实测 200/5ms。
> 解决：把 `192.168.50.0/24` 加进代理客户端的「局域网绕过/直连」规则，或临时关掉系统代理再访问。
> JDRead 阅读器直连不受代理影响，但需要下面的防火墙规则。
| 管理员账号 | `volcano` / `Ha@jdread2026`（建议登录后修改） |
| 长期令牌 | 已创建，明文存于工作区 `jdread-token.txt`（给 JDRead App 用） |

容器命令速查：

```bash
docker start homeassistant      # 开机后若未自启，手动启动
docker logs -f homeassistant    # 看日志
docker restart homeassistant    # 改配置后重启
```

> `--restart unless-stopped` 已设置，Docker Desktop 运行时容器会自动拉起。

**剩余两步需要你手动完成：**

1. **防火墙放行**（需要管理员 PowerShell，实测未放行）：
   ```powershell
   New-NetFirewallRule -DisplayName "Home Assistant 8123" -Direction Inbound -Protocol TCP -LocalPort 8123 -Action Allow -RemoteAddress 192.168.50.0/24
   ```
2. **米家账号接入**：浏览器打开 http://127.0.0.1:8123 登录 → 设置 → 设备与服务 → 添加集成 → 搜索「Xiaomi Miot Auto」→ 选「账号集成」→ 填米家账号密码（服务器选中国大陆）。成功后米家设备会变成 HA 实体，JDRead App 里就能看到并控制。

---

## 三、安装到 JDRead（关键：先解锁安装限制）

JDRead 出厂固件在 `services.jar` 里禁用了第三方 APK 安装，
直接 `adb install` 会报 `INSTALL_FAILED_USER_RESTRICTED`。
**必须先解锁**（社区成熟方案，约 20 分钟，有变砖风险，请自行评估）：

1. 打开 JDRead 的 WiFi 并连接（2.4G）。
2. 设置 → 设备名称 → 密码设置 → 密码填 `0423`，手机号填自己的。
3. 设置 → 设备信息 → 连续点击『系统版本』约 10 次，直到提示已开启开发者权限。
4. 电脑装 KingRoot，USB 连接阅读器（建议原装数据线），点 root，等待约 10–15 分钟。
5. 成功后运行 `jdread1助手.bat`，依次执行：
   - `0` 检测 adb 设备
   - `1` 破解安装限制（替换 `services.jar`）
   - `2` 安装基础 App（桌面、文件管理器、悬浮球）
   - `9` 重启
6. 首次进系统先打开悬浮球（EasyTouch），否则进应用后回不了桌面。

> 参考教程（什么值得买 / 博客园搜索「JDRead1 刷机 root jdread1助手」）。
> 若你不想 root，可把 APK 装到任意一台 Android 4.4+ 的旧手机/平板先验证功能。

---

## 四、ADB 安装命令（解锁后）

```bash
adb devices
adb install -r jdread-ha-control.apk
```

启动桌面上的「HA 控制」→ 点『设置』→ 填 HA 地址和令牌 → 『测试』→ 保存返回 → 『刷新设备』。

---

## 五、验证状态

| 检查项 | 结果 |
|---|---|
| DEX 版本 | `035`（Android 4.4 原生支持）✅ |
| minSdk / targetSdk | 19 / 19 ✅ |
| abi | 纯 Java，兼容 armeabi-v7a ✅ |
| 签名 | v1 + v2 + v3 均通过 ✅ |
| aapt badging | 包名、权限、启动 Activity 正常 ✅ |
| 真机安装 | ❌ 被出厂安装策略拦截（未 root），非 APK 问题 |

---

## 六、目录结构

```
jdread-ha/
├── AndroidManifest.xml
├── res/values/{strings,styles}.xml
├── src/com/jdread/hacontrol/
│   ├── MainActivity.java     主界面 + 设备列表
│   ├── SettingsActivity.java 设置 + 连接测试
│   ├── HaClient.java         HA REST API 客户端
│   └── HaEntity.java         实体解析与状态映射
├── build.sh                  一键离线编译脚本
└── output/jdread-ha-control.apk
```

重新编译：`bash build.sh`（依赖本机 Android SDK 30 + build-tools 30.0.3 + Android Studio JBR）。

---

## 七、安全提醒

- 长期令牌等同于 HA 全权限密码，不要截图外传。
- 只在你自己可信的局域网用 http。
- 令牌明文存在 App 的 SharedPreferences 里（设备未加密时风险自负）。
