import { appendFileSync } from "node:fs";
import { createServer, type Server } from "node:net";
import type { ExtensionAPI } from "@earendil-works/pi-coding-agent";

export default function (pi: ExtensionAPI) {
  const root = process.cwd();
  const log = (event: object) => appendFileSync(`${root}/events.jsonl`, JSON.stringify(event) + "\n");
  let server: Server | undefined;
  pi.on("session_start", async (event, ctx) => {
    const identity = { pid: process.pid, session: ctx.sessionManager.getSessionId() };
    log({ type: "start", reason: event.reason, ...identity });
    const bridge = createServer((socket) => socket.end(JSON.stringify(identity) + "\n"));
    await new Promise<void>((resolve, reject) => {
      bridge.once("error", reject);
      bridge.listen(`${root}/bridge.sock`, resolve);
    });
    server = bridge;
  });
  pi.on("session_shutdown", async (event) => {
    const bridge = server;
    if (bridge) {
      await new Promise<void>((resolve, reject) => {
        bridge.close((error) => error ? reject(error) : resolve());
      });
      server = undefined;
    }
    log({ type: "shutdown", reason: event.reason, pid: process.pid });
  });
}
