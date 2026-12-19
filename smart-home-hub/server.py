"""
智能中控中心 - 本地后端
- 静态托管前端页面
- 代理 HA REST API（注入长期令牌，前端不接触令牌）
- WebSocket 桥接 HA state_changed 事件，实时推送到浏览器
- HA 地址与令牌可通过 /api/settings 配置，持久化到 config.json
"""
import asyncio
import json
import os
from pathlib import Path

from aiohttp import web, WSMsgType, ClientSession

HERE = Path(__file__).resolve().parent
WORKSPACE = HERE.parent
CONFIG_FILE = HERE / "config.json"
DEFAULT_TOKEN_FILE = WORKSPACE / "jdread-token.txt"

DEFAULT_CONFIG = {
    "ha_url": "http://192.168.50.111:8123",
    "token": "",
}

state_cache: dict = {}
registry: dict = {"areas": [], "devices": [], "entities": []}
browser_clients: set = set()
ha_ws_task = None
config: dict = dict(DEFAULT_CONFIG)


def log(*a):
    print("[hub]", *a, flush=True)


def load_config():
    global config
    if CONFIG_FILE.exists():
        try:
            data = json.loads(CONFIG_FILE.read_text(encoding="utf-8"))
            config = {**DEFAULT_CONFIG, **data}
        except Exception as e:
            log("config load error:", e)
    if not config.get("token") and DEFAULT_TOKEN_FILE.exists():
        config["token"] = DEFAULT_TOKEN_FILE.read_text().strip()
    log("config loaded, ha_url:", config.get("ha_url"))


def save_config(new: dict):
    global config
    config = {**config, **new}
    CONFIG_FILE.write_text(json.dumps(config, ensure_ascii=False, indent=2), encoding="utf-8")
    log("config saved, ha_url:", config.get("ha_url"))


def headers() -> dict:
    return {"Authorization": f"Bearer {config.get('token','')}", "Content-Type": "application/json"}


def ha_base() -> str:
    return config.get("ha_url", "").rstrip("/")


def ws_url() -> str:
    return ha_base().replace("http://", "ws://").replace("https://", "wss://") + "/api/websocket"


async def fetch_states(session: ClientSession):
    global state_cache
    try:
        async with session.get(f"{ha_base()}/api/states", headers=headers(), timeout=10) as r:
            if r.status != 200:
                log("fetch_states status:", r.status)
                return
            data = await r.json()
            state_cache = {e["entity_id"]: e for e in data}
            log("states loaded:", len(state_cache))
    except Exception as e:
        log("fetch_states error:", e)


async def fetch_registry(session: ClientSession):
    """通过 HA WebSocket 拉取区域/设备/实体注册表"""
    global registry
    try:
        async with session.ws_connect(ws_url(), timeout=10) as ws:
            await ws.receive()  # auth_required
            await ws.send_json({"type": "auth", "access_token": config.get("token", "")})
            msg = json.loads((await ws.receive()).data)
            if msg.get("type") != "auth_ok":
                log("registry auth failed:", msg)
                return
            cmds = {1: "config/area_registry/list", 2: "config/device_registry/list", 3: "config/entity_registry/list"}
            for i, t in cmds.items():
                await ws.send_json({"id": i, "type": t})
            got = {}
            while len(got) < 3:
                m = json.loads((await ws.receive()).data)
                if m.get("success") and m.get("id") in cmds:
                    got[m["id"]] = m.get("result", [])
            registry = {
                "areas": got.get(1, []),
                "devices": got.get(2, []),
                "entities": got.get(3, []),
            }
            log("registry:", len(registry["areas"]), "areas /",
                len(registry["devices"]), "devices /",
                len(registry["entities"]), "entities")
    except Exception as e:
        log("fetch_registry error:", e)


async def broadcast(payload: dict):
    if not browser_clients:
        return
    dead = []
    for ws in list(browser_clients):
        try:
            await ws.send_json(payload)
        except Exception:
            dead.append(ws)
    for ws in dead:
        browser_clients.discard(ws)


async def ha_event_bridge(session: ClientSession):
    """长连接 HA WebSocket，订阅 state_changed 并转发给浏览器"""
    while True:
        try:
            async with session.ws_connect(ws_url(), heartbeat=30) as ws:
                await ws.receive()
                await ws.send_json({"type": "auth", "access_token": config.get("token", "")})
                msg = json.loads((await ws.receive()).data)
                if msg.get("type") != "auth_ok":
                    log("bridge auth failed, retry in 5s")
                    await asyncio.sleep(5)
                    continue
                await ws.send_json({"id": 1, "type": "subscribe_events", "event_type": "state_changed"})
                log("HA event bridge connected:", ha_base())
                async for raw in ws:
                    if raw.type in (WSMsgType.CLOSED, WSMsgType.ERROR):
                        break
                    try:
                        m = json.loads(raw.data)
                    except Exception:
                        continue
                    if m.get("type") == "event" and m.get("event", {}).get("event_type") == "state_changed":
                        d = m["event"]["data"]
                        new = d.get("new_state")
                        eid = d.get("entity_id")
                        if new is None:
                            if eid in state_cache:
                                state_cache[eid]["state"] = "removed"
                        else:
                            state_cache[eid] = new
                        await broadcast({"type": "state_changed", "data": new, "entity_id": eid})
        except asyncio.CancelledError:
            raise
        except Exception as e:
            log("bridge error:", e, "- retry in 5s")
            await asyncio.sleep(5)


async def restart_bridge(app):
    global ha_ws_task
    if ha_ws_task:
        ha_ws_task.cancel()
        try:
            await ha_ws_task
        except asyncio.CancelledError:
            pass
    ha_ws_task = asyncio.create_task(ha_event_bridge(app["session"]))


# ---------- HTTP handlers ----------

async def index(request):
    return web.FileResponse(HERE / "static" / "index.html")


async def api_states(request):
    return web.json_response(list(state_cache.values()))


async def api_registry(request):
    return web.json_response(registry)


async def api_config(request):
    try:
        async with ClientSession() as s:
            async with s.get(f"{ha_base()}/api/config", headers=headers(), timeout=8) as r:
                return web.json_response(await r.json())
    except Exception as e:
        return web.json_response({"error": str(e)}, status=502)


async def api_get_settings(request):
    token = config.get("token", "")
    masked = (token[:6] + "…" + token[-4:]) if len(token) > 12 else ("…" if token else "")
    return web.json_response({"ha_url": config.get("ha_url", ""), "token_masked": masked, "has_token": bool(token)})


async def api_set_settings(request):
    global state_cache
    try:
        body = await request.json()
    except Exception:
        return web.json_response({"error": "invalid json"}, status=400)
    url = str(body.get("ha_url", "")).strip().rstrip("/")
    token = str(body.get("token", "")).strip()
    if not url.startswith(("http://", "https://")):
        return web.json_response({"error": "地址必须以 http:// 或 https:// 开头"}, status=400)
    # 未改令牌时保留旧令牌
    if not token and body.get("keep_token"):
        token = config.get("token", "")
    if not token:
        return web.json_response({"error": "令牌不能为空"}, status=400)

    # 验证连通性
    test_headers = {"Authorization": f"Bearer {token}", "Content-Type": "application/json"}
    try:
        async with ClientSession() as s:
            async with s.get(f"{url}/api/", headers=test_headers, timeout=6) as r:
                if r.status != 200:
                    return web.json_response({"error": f"连接失败：HTTP {r.status}"}, status=400)
    except Exception as e:
        return web.json_response({"error": f"无法连接：{e}"}, status=400)

    save_config({"ha_url": url, "token": token})
    async with ClientSession() as s:
        await fetch_states(s)
        await fetch_registry(s)
    await restart_bridge(request.app)
    await broadcast({"type": "reload"})
    log("HA endpoint updated:", url)
    return web.json_response({"ok": True, "ha_url": url, "entities": len(state_cache)})


async def api_service(request):
    domain = request.match_info["domain"]
    service = request.match_info["service"]
    try:
        body = await request.json()
    except Exception:
        body = {}
    try:
        async with ClientSession() as s:
            url = f"{ha_base()}/api/services/{domain}/{service}"
            async with s.post(url, headers=headers(), json=body, timeout=10) as r:
                text = await r.text()
                log("service", domain + "/" + service, body.get("entity_id", ""), r.status)
                if r.status >= 400:
                    return web.Response(text=text, status=r.status)
                return web.json_response(json.loads(text) if text else {"ok": True})
    except Exception as e:
        log("service error:", e)
        return web.json_response({"error": str(e)}, status=502)


async def ws_browser(request):
    ws = web.WebSocketResponse(heartbeat=30)
    await ws.prepare(request)
    browser_clients.add(ws)
    log("browser connected, total:", len(browser_clients))
    try:
        await ws.send_json({"type": "snapshot", "data": list(state_cache.values())})
        async for msg in ws:
            if msg.type in (WSMsgType.CLOSED, WSMsgType.ERROR):
                break
    finally:
        browser_clients.discard(ws)
        log("browser disconnected, total:", len(browser_clients))
    return ws


async def on_startup(app):
    app["session"] = ClientSession()
    async with ClientSession() as s:
        await fetch_states(s)
        await fetch_registry(s)
    await restart_bridge(app)


async def on_cleanup(app):
    global ha_ws_task
    if ha_ws_task:
        ha_ws_task.cancel()
        try:
            await ha_ws_task
        except asyncio.CancelledError:
            pass
    await app["session"].close()


def make_app():
    app = web.Application()
    app.router.add_get("/", index)
    app.router.add_get("/api/states", api_states)
    app.router.add_get("/api/registry", api_registry)
    app.router.add_get("/api/config", api_config)
    app.router.add_get("/api/settings", api_get_settings)
    app.router.add_post("/api/settings", api_set_settings)
    app.router.add_post("/api/services/{domain}/{service}", api_service)
    app.router.add_get("/ws", ws_browser)
    app.router.add_static("/static", HERE / "static", show_index=False)
    app.on_startup.append(on_startup)
    app.on_cleanup.append(on_cleanup)
    return app


if __name__ == "__main__":
    load_config()
    port = int(os.environ.get("HUB_PORT", "8088"))
    log("starting on port", port)
    web.run_app(make_app(), host="0.0.0.0", port=port, print=None)
