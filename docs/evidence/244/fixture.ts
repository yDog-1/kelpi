import type { ExtensionAPI } from "@earendil-works/pi-coding-agent";
import { registerBridge } from "../../../host/pi/kelpi-bridge.ts";

// The synthetic 1x1 PNG used by the #243 Pi image-input probe.
const png = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGP4z8AAAAMBAQDJ/pLvAAAAAElFTkSuQmCC";

export default function fixture(pi: ExtensionAPI) {
  registerBridge(pi, { kind: "fixture", png });
}
