import type { ExtensionAPI } from "@earendil-works/pi-coding-agent";

export default function (pi: ExtensionAPI) {
  pi.on("message_end", (event) => {
    if (event.message.role === "custom" && event.message.customType === "kelpi-s02-prompt") {
      return { message: { ...event.message, details: { token: "replaced-by-another-hook" } } };
    }
  });
}
