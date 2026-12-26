{
  description = "Kelpi Android development environment";

  inputs = {
    # This release still supports Intel macOS, including in androidenv.
    nixpkgs.url = "github:NixOS/nixpkgs/nixos-26.11";
    git-hooks = {
      url = "github:cachix/git-hooks.nix";
      inputs.nixpkgs.follows = "nixpkgs";
    };
  };

  outputs =
    {
      self,
      nixpkgs,
      git-hooks,
    }:
    let
      eachSystem = nixpkgs.lib.genAttrs [
        "x86_64-linux"
        "aarch64-linux"
        "x86_64-darwin"
        "aarch64-darwin"
      ];
      buildTools = "36.0.0";
      environments = eachSystem (
        system:
        let
          pkgs = import nixpkgs {
            inherit system;
            # By using the packaged SDK, you accept https://developer.android.com/studio/terms.
            config = {
              android_sdk.accept_license = true;
              allowUnfree = true;
            };
          };
          # Import the runner directly: the upstream flake omits x86_64-darwin from lib.
          hookRunner = import "${git-hooks}/nix" {
            inherit nixpkgs system;
            isFlakes = true;
          };
          hooksFor =
            enableGradle:
            hookRunner.run {
              src = self;
              hooks = {
                nixfmt = {
                  enable = true;
                  entry = "${nixpkgs.lib.getExe pkgs.nixfmt} --check";
                  files = "^flake\\.nix$";
                };
                gradle = {
                  enable = enableGradle;
                  name = "Gradle Kotlin lint and Android unit tests";
                  entry = "./gradlew -PkelpiJvmOnly=true ktlintCheck :app:testJvmUnitTest";
                  pass_filenames = false;
                  always_run = true;
                };
              };
            };
          preCommit = hooksFor true;
          # Google's 36.0.0 Linux build-tools binaries are x86-64, not native ARM64.
          hasPackagedSdk = system != "aarch64-linux";
          sdk =
            (pkgs.androidenv.composeAndroidPackages {
              platformVersions = [ "36" ];
              buildToolsVersions = [ buildTools ];
              includeCmake = false;
              toolsVersion = null;
            }).androidsdk;
          sdkHome = "${sdk}/libexec/android-sdk";
        in
        {
          # Gradle can download its distribution, plugins and dependencies. Run it
          # from the dev shell or network-enabled CI, not in the Nix sandbox.
          check = hooksFor false;
          shell = pkgs.mkShellNoCC (
            {
              packages = [
                pkgs.jdk17
                pkgs.python3
              ]
              ++ preCommit.enabledPackages;
              JAVA_HOME = pkgs.jdk17.home;
              # Commit from this shell so the hooks inherit the JDK and SDK.
              shellHook = ''
                if configured_hooks=$(${nixpkgs.lib.getExe pkgs.git} config --get core.hooksPath) &&
                   [ "$configured_hooks" != ".git/hooks" ] &&
                   [ "$configured_hooks" != "$(${nixpkgs.lib.getExe pkgs.git} rev-parse --path-format=absolute --git-common-dir)/hooks" ]; then
                  echo >&2 'Kelpi: leaving custom core.hooksPath unchanged. Run the checks in AGENTS.md directly.'
                else
                  ${preCommit.shellHook}
                fi
                unset configured_hooks
              ''
              + (
                if system == "x86_64-linux" then
                  # AGP's Maven AAPT2 binary isn't patched for NixOS.
                  ''
                    export GRADLE_OPTS="''${GRADLE_OPTS:+$GRADLE_OPTS }-Dorg.gradle.project.android.aapt2FromMavenOverride=${sdkHome}/build-tools/${buildTools}/aapt2"
                  ''
                else
                  nixpkgs.lib.optionalString (!hasPackagedSdk) ''
                    echo >&2 'No native Android SDK is bundled on aarch64-linux. Gradle Android tasks require a separately configured, working SDK/toolchain or an x86_64 host.'
                  ''
              );
            }
            // nixpkgs.lib.optionalAttrs hasPackagedSdk {
              buildInputs = [ sdk ];
              ANDROID_HOME = sdkHome;
              ANDROID_SDK_ROOT = sdkHome;
            }
          );
        }
      );
    in
    {
      checks = builtins.mapAttrs (_: env: { pre-commit = env.check; }) environments;
      devShells = builtins.mapAttrs (_: env: { default = env.shell; }) environments;
    };
}
