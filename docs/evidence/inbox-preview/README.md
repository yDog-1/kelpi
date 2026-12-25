# Synthetic Inbox layout study

Open `index.html` in a desktop browser. The three alternatives appear side by side. On a narrow window, scroll horizontally. Select any fictional agent and type in its draft. Selection and draft text are shared across the alternatives so you can compare the same state. Drafts are held in memory and disappear on reload. There is no send action.

Run the host-side checks with Node.js:

```sh
node --test docs/evidence/inbox-preview/test.cjs
node docs/evidence/inbox-preview/browser-test.cjs
```

The browser regression requires Firefox on `PATH` (or set `FIREFOX` to its executable). It starts a loopback-only server and a headless Firefox with a temporary profile configured to proxy external HTTP traffic to a closed local port. It checks the real textarea values after inserting a leading newline and text, switching agents, and editing again, as well as synchronization and selection focus. Input is inserted through DOM APIs and input events, not physical keyboard events. It does not provide OS-level network isolation.

The Node checks execute the preview script with a simulated document and inspect its rendered markup and event responses. They include a simulated focus-restoration check for pointer and keyboard activation. They are not browser, accessibility, visual, or Android tests. A separate headless Firefox capture at 1440 × 1150 confirmed that all three initial layouts render side by side and that the stale row shows both `Unknown` and `Stale snapshot`. The Firefox regression also uses a 320 CSS-pixel iframe. The strip measured 320 px wide with 930 px of scrollable content. At scroll positions 0, 305, and 610 px, each alternative filled the visible area between the strip's 15 px side insets. All status and stale badges stayed within their rows, within a 1 px tolerance. This checks desktop Firefox layout at a narrow width, not a mobile device.

## Layout comparison

| Alternative | Design | Untested hypothesis |
| --- | --- | --- |
| A. Priority groups | Agents are grouped under status headings. | Group headings may make an agent needing attention easier to find, but may consume vertical space. |
| B. Compact list | All agents appear in a single list with status badges. | A stable list may make known agents easier to locate, but may make attention states less prominent. |
| C. Status board | Status groups share a two-column grid. | A board may expose the distribution of states at a glance, but narrow cards may be harder to scan. |

Choose **A. Priority groups** provisionally. Its status headings provide clear grouping, with a full-width row for each agent. It uses more vertical space than B, while C groups statuses into narrower cards. This is a design judgment, not a measured usability result. The initial desktop render was inspected; no user comparison has been performed. The automated checks cover the synthetic labels, stale presentation, switching, and in-memory drafts; they do not establish which layout works best.

## Scope and limits

All agents, tasks, states, and details are local fictional fixtures. `Done` appears only because that fixture explicitly supplies it. An idle agent or a selection change is not treated as completion. A stale fixture is displayed as `Unknown` even though its old fixture value is `Working`. This presentation rule is part of the prototype, not a validated live status mapping.

This is a standalone HTML study, not a Compose preview or an Android test fixture. The preview has no connection to Core, Pi, SSH, the Android app, the launcher, or the build. Its selection and in-memory drafts use a fictional `fixture-host` ID paired with a fictional agent ID. The host-qualified keys are part of the mock only. They do not exercise an existing host-qualified agent, the app's selection path, or its draft store.

Live inventory and freshness depend on [#163](https://github.com/yDog-1/kelpi/issues/163). Of these labels, only **Working** has existing app evidence from [#157](https://github.com/yDog-1/kelpi/pull/157), which covers a Core-reported Pi working marker within its documented limits. This HTML study supplies no live mapping. **Needs you**, **Done**, **Idle**, and **Unknown** as a live freshness or status policy each need their own evidence before production use. Do not infer completion from disappearance or a temporary error.

The preview cannot establish whether real events distinguish input waits, completion, work, or idle states. It does not validate live status mapping, persistent drafts, Android rendering, or the roadmap's integration acceptance checks. A later Android fixture and live integration checks are needed before treating the study as evidence for those behaviors.
