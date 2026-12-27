import asyncio
import os
from pathlib import Path

live = set()

async def pipe(src, dst):
    while data := await src.read(65536):
        dst.write(data)
        await dst.drain()


async def relay(r, w):
    if os.environ.get("RELAY_HOLD_AFTER_CUT") == "1" and Path("cut").exists():
        while not Path("allow-reconnect").exists():
            await asyncio.sleep(.05)
    gr, gw = await asyncio.open_connection("127.0.0.1", 22222)
    live.add((w, gw))
    with Path("relay-events").open("a") as events:
        print("open", flush=True, file=events)
    try:
        jobs = [asyncio.create_task(pipe(r, gw)), asyncio.create_task(pipe(gr, w))]
        done, pending = await asyncio.wait(jobs, return_when=asyncio.FIRST_COMPLETED)
        for job in pending:
            job.cancel()
        await asyncio.gather(*jobs, return_exceptions=True)
    finally:
        live.remove((w, gw))
        with Path("relay-events").open("a") as events:
            print("close", flush=True, file=events)
        w.close()
        gw.close()


async def main():
    async with await asyncio.start_server(relay, "127.0.0.1", 22223):
        Path("listening").touch()
        while not Path("cut").exists():
            await asyncio.sleep(.05)
        pairs = list(live)
        if not pairs:
            raise RuntimeError("No Android SSH transport to cut")
        if os.environ.get("RELAY_HOLD_AFTER_CUT") != "1" and len(pairs) != 1:
            raise RuntimeError("Expected one Android SSH transport")
        for pair in pairs:
            for w in pair:
                w.transport.abort()
        print(f"Closed {len(pairs)} Android SSH transport(s); provisioning bypasses relay", flush=True)
        Path("cut-ok").touch()
        await asyncio.Event().wait()


asyncio.run(main())
