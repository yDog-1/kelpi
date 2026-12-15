import type { ExtensionAPI } from "@earendil-works/pi-coding-agent";

export default function (pi: ExtensionAPI) {
  pi.registerCommand("s02-branch", {
    description: "Move the disposable fixture to a session entry without submitting a prompt",
    handler: async (entryId, ctx) => {
      await ctx.navigateTree(entryId.trim(), { summarize: false });
    },
  });
}
