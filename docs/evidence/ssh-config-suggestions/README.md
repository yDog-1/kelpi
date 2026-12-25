# SSH config suggestions: offline UX prototype

This is a standalone browser mockup, not an Android feature or an OpenSSH parser. It does not change the launcher, build, profiles, credentials, or networking. Open `index.html` directly in a modern browser. No server or network access is needed. Run `node --test docs/evidence/ssh-config-suggestions/test.cjs` from the repository root.

Use synthetic data only. For example, create a temporary file outside the repository containing:

```text
Host demo
  HostName demo.example.test
  Port 2222
  User testuser
```

Open the page, choose the file, select **demo**, and review or edit the populated fields. Try manual entry without choosing a file, clearing suggestions, and selecting a file with no supported entries. No selection connects or saves. The browser reads only the file explicitly selected; it does not display the filename, paths, unvalidated source text, unsupported directives, or diagnostics derived from them. Suggestions display only validated literal aliases; selecting one copies only validated host, port, and username values into the editable form. The page does not use storage or make network requests. Closing the page discards its state. Clearing suggestions does not clear host details already copied into the form; use **Clear host details** for those.

The deliberately narrow parser accepts one literal alias per `Host` and at most one literal `HostName`, `Port`, and `User` per block. Missing hostname means the alias; missing port becomes 22, and a missing user remains empty for manual entry. It rejects an entire file for global directives, `Include`, `Match`, wildcard/multiple host patterns, excessive size or block count, and rejects ambiguous duplicate aliases. A block with any other directive, repeated field, invalid value, or unsupported syntax is omitted. This conservative policy is not OpenSSH resolution: even a seemingly simple real configuration may be unavailable. It does not follow includes, expand tokens, process keys, or infer defaults from the environment. IPv6 literals, quoted values, equals-sign syntax, and host patterns are intentionally unsupported.

The automated tests exercise the parser and a simulated UI. A separate scratch check in headless Firefox 162 used a fresh profile and a synthetic File/DataTransfer to verify two aliases, no copy before selection, selection of the second endpoint, and editing afterward. Firefox offline mode was enabled, but OS-level network isolation was unavailable, so browser startup network attempts were not independently ruled out. The check used DOM-driven interaction, not a file chooser, pointer, keyboard, or Android device. This mockup is for reviewing interaction and privacy boundaries, not evidence that the eventual app implements them.
