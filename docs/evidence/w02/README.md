# Verify a stale target before enabling existing-Space launch

The [L01 placement probe](../l01/README.md) verified adoption into an existing Space. This follow-up checks what happens when the target is deleted before the launch. Use L01's isolated runtime and `rpc` helper. Keep the disposable Herdr App window open.

1. Use `herdr-app do space.new` to create `W02-Survivor` and `W02-Deleted`, each with a shell. Record the second Space's ID as `space`.
2. Run `herdr-app do space.close --id "$space" --confirmed true`. Before launching a terminal, use `doc` and `herdr-app ls` to verify that only `W02-Survivor` remains.
3. Run these commands. Wait for the desktop to adopt the terminal. Compare the new `doc` output against the document from step 2.

   ```bash
	mkdir /tmp/cwd-a
	hc run --bg --no-parent --name w02-stale --cwd /tmp/cwd-a \
	  --label "herdr.space=$space" /bin/sh
	rpc terminal.get '{"terminal":"w02-stale"}'
	herdr-app ls
   ```

## Result

The probe used Core 0.1.23 and Herdr App 0.1.21. Closing the Space removed it in document version `3`. Core then started `t3` with the stale ID. Herdr App adopted `t3` into a new Space with the **same ID** in version `4`. The stored name was empty. The surviving Space and its terminal were unchanged. This was an ordered delete followed by a launch, not a race. Seeing the expected ID after launch does not prove the original Space survived.

The live `rpc.discover` result and the [Core 0.1.23 schema](https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/schema/hc.openrpc.json) expose no Space-existence or expected-layout-version condition for `terminal.run`. A fresh read can catch a Space that is already missing. It cannot guard against deletion after the read or before adoption. `doc.set` guards only its own document write. Keep existing-Space launch out of Kelpi until a supported placement path can reject a missing target without recreating it.

Separately, unlabeled `terminal.run` calls with explicit `cwd` started shells in `/tmp/cwd-a` and `/tmp/cwd-b`. `terminal.get`, `/proc/<pid>/cwd`, and each shell's `pwd -P` agreed. An explicit missing directory returned `spawn_failed`. This checks local Core shell launches, not Pi or Android. The probe stopped the private Core, desktop, and Xvfb and removed the scratch runtime.
