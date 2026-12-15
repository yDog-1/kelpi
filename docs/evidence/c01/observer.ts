import { appendFileSync } from "node:fs";
import type { ExtensionAPI } from "@earendil-works/pi-coding-agent";

export default function (pi: ExtensionAPI) {
  pi.on("session_start", async (_event, ctx) => {
    appendFileSync(`${process.cwd()}/ready`, JSON.stringify({ pid: process.pid, session: ctx.sessionManager.getSessionId() }) + "\n");
  });
  pi.on("ui_prompt_start", async (event) => {
    appendFileSync(`${process.cwd()}/events.jsonl`, JSON.stringify({ event, pid: process.pid }) + "\n");
  });
  pi.on("ui_prompt_end", async (event) => {
    appendFileSync(`${process.cwd()}/events.jsonl`, JSON.stringify({ event, pid: process.pid }) + "\n");
  });
}
