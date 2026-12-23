# Run the persistent R01 host fixture

Use a disposable x86-64 Linux host with the [standalone host check's dependencies](README.md#run) and `openssl` on `PATH`. The driver starts that check's Core, two interactive Pi terminals, and key-only OpenSSH server with the [historical relay](kelpi-relay). SSH and the synthetic model listen on loopback only. The driver does not start Android or contact a real provider.

## Start a run

1. Start the fixture in a private terminal:

   ```sh
	python3 -B docs/evidence/r01/serve.py run --seconds 1800
   ```

2. Set `ROOT` to the `/tmp/kelpi-r01-*` path printed when the fixture is ready. Each run gets a new mode-0700 directory. Do not copy it into the repository.
3. Read `$ROOT/endpoint.json` for the loopback address, SSH port, user, OpenSSH host public key, and SHA-256 fingerprint. `wrongHostKey` is a different synthetic public key. Use it for the rejection check. For a standard Android emulator, use `10.0.2.2` with the same port. If that cannot reach the listener, use the acceptance recipe's private ADB reverse mapping instead.
4. Import `$ROOT/client.pkcs8.pem` through the app's normal key import. This unencrypted RSA PKCS#8 PEM is the private key authorized for this run. Treat it and any staging copy as private. Do not print the key or add it to evidence. `$ROOT/client` is the same key in OpenSSH format for host checks.
5. In a second terminal, attach to the structured Pi session:

   ```sh
	python3 -B docs/evidence/r01/serve.py attach "$ROOT"
   ```

   `attach` checks the private Core socket's path, ownership, type, and peer PID before starting a separate interactive client with that explicit `HC_SOCKET`. `$ROOT/core.json` records both Core terminal addresses and the original structured terminal's PID, start ticks, and Pi session ID. Do not run `hc` against a default socket.

## Use the controls

- **Release each model response.** The model writes `fragment-N` after flushing `synthetic `. Release every barrier, including those for terminal and second-client prompts. For the partial-stream check, wait for the client to display the fragment before you release it. Run `touch "$ROOT/release-N"` within 20 seconds and replace `N` with the call number in the filename. The rest of the response includes `N`. Call numbers belong to the model, not to UI actions. Any entry in `model-timeouts` fails acceptance, even if the client later shows the complete response.
- **Drop one forwarded acknowledgement.** Run `touch "$ROOT/drop-next-ack"` before sending the next distinct prompt. The forced-command wrapper consumes the marker when it reads that prompt's `accepted` record from the real relay. It records the original request and the relay's acknowledgement in `dropped-acks`, then closes that SSH command without writing `accepted` to its output. This does not stop Pi or release the model barrier. Release the model and reconnect without resubmitting the prompt. Require a drop receipt with the original request ID and token. A remaining marker or missing receipt means the control did not fire.
- **Check for replay.** `bridge-requests` records complete JSON requests submitted to the relay. The wrapper passes the original bytes and sends no probe requests of its own. Compare the `prompt-v4` and `status` bindings with `dropped-acks`. `model-calls` records the prompt messages independently. Compare the entries for the distinct prompt before and after recovery. These files contain private prompt text and request tokens.
- **Check command lifecycle.** `connections` records opens and closes, with the wrapper PID, exact fixed command, and SSH connection tuple. A wrong pin must add no opens. An unsupported command goes directly to the real relay for rejection and gets no lifecycle entry. Command closes do not prove TCP closure. Check the TCP connections to the disposable port separately when testing app disconnect.

Missing log files mean no events of that kind have been recorded yet. Keep the original logs private and record observations before stopping the fixture.

## Stop the fixture

Detach the second Core client. Press Ctrl+C in the fixture terminal or send SIGTERM to that fixture's process. The driver also stops when the lease expires. The lease starts when the run path is printed. Cleanup stops the fixture's Core and SSH listener, closes any leftover fixture SSH transports, and removes the private directory. Remove any staging copy of the client key and any private ADB reverse mapping.

## Verify the host controls without Android

```sh
	timeout 100 python3 -B docs/evidence/r01/check-host.py
	timeout 100 python3 -B docs/evidence/r01/test-serve.py
```

The smoke check uses real OpenSSH, Core, Pi, and the unchanged relay on disposable loopback. It checks wrong-pin rejection, PKCS#8 authentication, separate Core attachment, the first-fragment barrier, and one suppressed `accepted` record. It checks that `status` recovers the original response without another submission or model call. It also checks command lifecycle and cleanup with an idle SSH command. This is host-only evidence. It does not pass any Android acceptance item.
