import { appendFileSync } from "node:fs";
import type { ExtensionAPI } from "@earendil-works/pi-coding-agent";

export default function (pi: ExtensionAPI) {
  pi.on("session_start", async (_event, ctx) => {
    appendFileSync(`${process.cwd()}/ready`, JSON.stringify({ pid: process.pid, session: ctx.sessionManager.getSessionId() }) + "\n");
  });
  pi.registerCommand("c03", {
    handler: async (_args, ctx) => {
      const result = await ctx.ui.custom<string>((_tui, _theme, _kb, done) => ({
        render: () => ["C03 custom: press x to complete"],
        invalidate: () => {},
        handleInput: (data: string) => { if (data === "x") done("completed-x"); },
      }));
      appendFileSync(`${process.cwd()}/results.jsonl`, JSON.stringify({ result, pid: process.pid, session: ctx.sessionManager.getSessionId() }) + "\n");
    },
  });
}
