{ nixpkgs, core, herdr, pi, python, xvfb, mesa, fixture, bridge, clientKey }:
let
  system = import (nixpkgs + "/nixos/lib/eval-config.nix") {
    system = "x86_64-linux";
    modules = [ (nixpkgs + "/nixos/modules/virtualisation/qemu-vm.nix") ({ pkgs, ... }: {
      system.stateVersion = "25.11";
      networking.hostName = "w01-disposable";
      users.users.w01 = {
        isNormalUser = true;
        initialPassword = "throwaway-not-for-authentication";
        openssh.authorizedKeys.keys = [ (builtins.readFile (/. + clientKey)) ];
      };
      environment.systemPackages = [
        (/. + core) (/. + herdr) (/. + pi) (/. + python) (/. + xvfb)
        (pkgs.writeShellScriptBin "stale-send" ''
          export STALE_FIXTURE=${/. + fixture}
          export STALE_BRIDGE=${/. + bridge}
          export VK_DRIVER_FILES=${/. + mesa}/share/vulkan/icd.d/lvp_icd.x86_64.json
          exec ${/. + python}/bin/python3 "$STALE_FIXTURE/fixture.py" "$@"
        '')
      ];
      systemd.tmpfiles.rules = [ "d /run/w01-core 0700 w01 users -" ];
      services.openssh = {
        enable = true;
        settings = {
          PasswordAuthentication = false;
          KbdInteractiveAuthentication = false;
          PermitRootLogin = "no";
          SetEnv = "XDG_RUNTIME_DIR=/run/w01-core";
          LogLevel = "VERBOSE";
        };
      };
      systemd.services.w01-host-key = {
        wantedBy = [ "multi-user.target" ];
        after = [ "sshd.service" ];
        serviceConfig.Type = "oneshot";
        script = ''
          echo "W01_HOST_KEY $(cat /etc/ssh/ssh_host_rsa_key.pub)" > /dev/ttyS0
        '';
      };
      virtualisation.memorySize = 2048;
      virtualisation.cores = 2;
      virtualisation.forwardPorts = [{ from = "host"; host.address = "127.0.0.1"; host.port = 22222; guest.port = 22; }];
      virtualisation.restrictNetwork = true;
    }) ];
  };
in system.config.system.build.vm
