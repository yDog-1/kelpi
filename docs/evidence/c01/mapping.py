"""Read-only projection of Pi's best-effort prompt lifecycle notifications."""


def map_event(event):
    if event.get("reason") != "ui_prompt":
        return None
    if event.get("type") == "ui_prompt_end":
        return {"state": "closed"}
    if event.get("type") == "ui_prompt_start" and event.get("kind") in {"select", "input", "confirm"}:
        return {"state": "open", "kind": event["kind"], "title": event.get("title")}
    return None
