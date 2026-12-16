# K01: SSH key generation and import

The K01 API generates RSA 3072 keys and imports unencrypted PKCS#8 PEM RSA keys of 2048 to 8192 bits. Import reads at most 16 KiB. It returns an OpenSSH `authorized_keys` line and a copy of the unencrypted private PEM. OpenSSH private-key files, PKCS#1, encrypted keys, and password authentication are not supported. No storage or UI is included.

The pinned herdr-kt `SshCredentials.KeyFiles` accepts OpenSSH and PKCS#8 PEM files, but exposes no key generation or import API. The app uses JCA for RSA generation and an explicit Bouncy Castle 1.87 provider for PKCS#8 decoding. The decoder preserves the RSA CRT parameters that the app validates, even on API 26 where Android's default RSA factory does not expose them for a valid key. The package encodes the public RSA exponent and modulus in the SSH wire format and uses the standard Base64 encoder. Both the JVM and Android probes compile the app parser and use Bouncy Castle 1.87. The transport still requires a file path, so K02 must decide how to provide a private file safely without a durable plaintext copy. The fixture uses temporary files and does not establish that K02 requirement.

## Run the isolated host check

Use Linux with JDK 17, Python 3, OpenSSH server and `ssh-keygen`, OpenSSL, and Gradle dependency access. Provide a local herdr-kt Git repository containing commit `d1cf92ff2b9772fce7d30c1bd3422b0246be2e44`. The current OS account must be allowed by the local SSH server. The script builds the pinned SDK's JVM publication in a temporary directory. It starts `sshd` on loopback with public-key-only authentication and a temporary host key. It deletes the temporary files on exit.

```sh
export JAVA_HOME=/path/to/jdk-17
docs/evidence/k01/run.sh /path/to/herdr-kt
```

The probe creates the imported private key independently with OpenSSL. It installs one public key at a time and connects using the pinned SDK's `KeyFiles` transport. It checks that a different client key and a different host pin fail. The probe stops after the SSH transport opens. It does not claim that the remote command completed successfully. It does not connect to a device or a non-local host.

## Result

The original JVM run used the default RSA factory. On Linux x86-64 with JDK 17.0.21, the script exited 0. The SDK publication and probe builds passed. The probe reported generated and imported key authentication, wrong-key rejection, and wrong-host-pin rejection. An earlier attempt to check remote command completion returned status 1 on this NixOS host. The authentication check does not depend on that command's exit status.

This result is JVM and OpenSSH evidence. The [Android probe](android/README.md) separately tests generated and imported keys on API 36. `java.util.Base64` requires Android API 26, the minimum selected by A01. The app uses that minimum after the S01 toolchain integration. No key material is committed or printed by the probe.
