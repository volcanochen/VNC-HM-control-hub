import asyncio, json, sys
from aiohttp import ClientSession, WSMsgType

REFRESH = open("ha-refresh-token.txt").read().strip()
BASE = "http://127.0.0.1:8123"

async def main():
    async with ClientSession() as s:
        # 用 refresh token 换 access token
        async with s.post(f"{BASE}/auth/token",
                          data={"grant_type": "refresh_token",
                                "refresh_token": REFRESH,
                                "client_id": f"{BASE}/"}) as r:
            at = (await r.json())["access_token"]

        async with s.ws_connect(f"{BASE}/api/websocket") as ws:
            await ws.receive()  # auth_required
            await ws.send_json({"type": "auth", "access_token": at})
            while True:
                msg = json.loads((await ws.receive()).data)
                if msg["type"] == "auth_ok":
                    break
                if msg["type"] == "auth_invalid":
                    print("AUTH_FAILED"); return

            await ws.send_json({"id": 1, "type": "auth/long_lived_access_token",
                                "client_name": "jdread-control",
                                "lifespan": 3650})
            while True:
                msg = json.loads((await ws.receive()).data)
                if msg.get("id") == 1:
                    if msg.get("success"):
                        open("jdread-token.txt", "w").write(msg["result"])
                        print("LLAT_OK:", msg["result"][:12] + "...")
                    else:
                        print("LLAT_FAIL:", msg)
                    return

asyncio.run(main())
