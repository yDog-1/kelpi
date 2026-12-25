import asyncio
from pathlib import Path

live = set()

async def pipe(src, dst):
    while data := await src.read(65536):
        dst.write(data)
        await dst.drain()


async def relay(r, w):
    gr, gw = await asyncio.open_connection("127.0.0.1", 22222)
    live.add((w, gw))
    try:
        jobs = [asyncio.create_task(pipe(r, gw)), asyncio.create_task(pipe(gr, w))]
        done, pending = await asyncio.wait(jobs, return_when=asyncio.FIRST_COMPLETED)
        for job in pending:
            job.cancel()
        await asyncio.gather(*jobs, return_exceptions=True)
    finally:
        live.remove((w, gw))
        w.close()
        gw.close()


async def main():
    async with await asyncio.start_server(relay, "127.0.0.1", 22223):
        Path("listening").touch()
        while not Path("cut").exists():
            await asyncio.sleep(.05)
        pair, = live
        for w in pair:
            w.transport.abort()
        print("Closed sole Android SSH transport; provisioning bypasses relay", flush=True)
        Path("cut-ok").touch()
        await asyncio.Event().wait()


asyncio.run(main())
