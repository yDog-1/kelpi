import { appendFileSync } from "node:fs";
import type { ExtensionAPI } from "@earendil-works/pi-coding-agent";

export default function (pi: ExtensionAPI) {
  const record = (type: string, reason: string) => {
    appendFileSync(`${process.cwd()}/sentinel.jsonl`, JSON.stringify({ type, reason, pid: process.pid }) + "\n");
  };
  pi.on("session_start", async (event) => record("start", event.reason));
  pi.on("session_shutdown", async (event) => record("shutdown", event.reason));
}
