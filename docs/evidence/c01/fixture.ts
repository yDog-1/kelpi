import { appendFileSync } from "node:fs";
import type { ExtensionAPI } from "@earendil-works/pi-coding-agent";

export default function (pi: ExtensionAPI) {
  pi.registerCommand("p06", {
    handler: async (args, ctx) => {
      let result: string | boolean | undefined;
      if (args === "select") result = await ctx.ui.select("P06 select", ["Alpha", "Beta"]);
      else if (args === "input") result = await ctx.ui.input("P06 input", "Type here");
      else if (args === "confirm") result = await ctx.ui.confirm("P06 confirm", "Proceed?");
      else return;
      appendFileSync(`${process.cwd()}/results.jsonl`, JSON.stringify({ kind: args, result: result ?? null, pid: process.pid }) + "\n");
    },
  });
}
