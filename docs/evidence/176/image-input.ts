// Disposable Pi 1.10.0 probe. Never install this extension on a Kelpi host.
import type { ExtensionAPI } from "@earendil-works/pi-coding-agent";
import { readFileSync } from "node:fs";

export default function (pi: ExtensionAPI) {
  pi.on("session_start", (_event, ctx) => {
    ctx.ui.setStatus("image-probe", "IMAGE_PROBE_READY");
  });

  pi.registerShortcut("alt+i", {
    description: "Send one synthetic PNG",
    handler: async (ctx) => {
      if (!ctx.isIdle() || !ctx.model?.input.includes("image")) return;
      pi.sendUserMessage([
        { type: "text", text: "Synthetic image probe" },
        { type: "image", mimeType: "image/png", data: readFileSync("pixel.png").toString("base64") },
      ]);
    },
  });

  pi.on("agent_settled", (event, ctx) => {
    ctx.ui.setStatus("image-probe", event.aborted ? "IMAGE_PROBE_ABORTED" : "IMAGE_PROBE_SETTLED");
  });
}
