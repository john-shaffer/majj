{
  description = "majj: a Magit-style interface for Jujutsu (jj) in VS Code";

  inputs = {
    clj-nix = {
      inputs.nixpkgs.follows = "nixpkgs";
      url = "github:jlesquembre/clj-nix";
    };
    # Latest stable nixpkgs
    nixpkgs.url = "https://flakehub.com/f/NixOS/nixpkgs/0";
    tact = {
      inputs.clj-nix.follows = "clj-nix";
      inputs.nixpkgs.follows = "nixpkgs";
      url = "github:john-shaffer/tact";
    };
  };

  outputs =
    {
      self,
      clj-nix,
      nixpkgs,
      tact,
    }:
    let
      inherit (nixpkgs) lib;
      forAllSystems =
        f:
        lib.genAttrs [ "aarch64-darwin" "aarch64-linux" "x86_64-linux" ] (
          system:
          f (
            import nixpkgs {
              inherit system;
              # VS Code is only used to run the integration tests.
              config.allowUnfreePredicate = pkg: lib.getName pkg == "vscode";
            }
          )
        );
      manifest = lib.importJSON ./package.json;

      outputsFor =
        pkgs:
        let
          inherit (pkgs) stdenv;
          # The overlay's own packages, which pkgs lacks when it's a user's
          # nixpkgs extended with overlays.default.
          cljPkgs = pkgs.extend clj-nix.overlays.default;

          # The Maven repository that deps-lock.json pins, for the Clojure CLI.
          depsCache = cljPkgs.mk-deps-cache { lockfile = ./deps-lock.json; };

          # Points the Clojure CLI at depsCache.
          cljEnv = ''
            export HOME=${depsCache}
            export JAVA_TOOL_OPTIONS=-Duser.home=${depsCache}
            export CLJ_CACHE=$TMPDIR/cp-cache
            export CLJ_CONFIG=${depsCache}/.clojure
            export GITLIBS=${depsCache}/.gitlibs
          '';

          # The extension's files, besides its compiled code.
          extensionFiles = [
            ./LICENSE
            ./README.md
            ./languages
            ./package.json
            ./syntaxes
          ];

          # The shadow-cljs `builds`, compiled from src and `paths` into $out.
          cljsRelease =
            name: builds: paths:
            stdenv.mkDerivation {
              pname = "majj-${name}";
              inherit (manifest) version;
              src = lib.fileset.toSource {
                root = ./.;
                fileset = lib.fileset.unions (
                  [
                    ./deps.edn
                    ./shadow-cljs.edn
                    ./src
                  ]
                  ++ paths
                );
              };
              nativeBuildInputs = [ pkgs.clojure ];
              buildPhase = ''
                runHook preBuild
                ${cljEnv}
                clojure -M:shadow-cljs release ${lib.escapeShellArgs builds}
                runHook postBuild
              '';
              installPhase = ''
                runHook preInstall
                cp -r out $out
                runHook postInstall
              '';
            };

          # The terminal UI, compiled with GraalVM native-image.
          cliModule = {
            jdk = pkgs.graalvmPackages.graalvm-ce;
            lockfile = ./deps-lock.json;
            main-ns = "majj.cli";
            name = "majj";
            projectSrc = lib.fileset.toSource {
              root = ./.;
              fileset = lib.fileset.unions [
                ./deps.edn
                ./src
              ];
            };
            inherit (manifest) version;
          };
          cliJar = clj-nix.lib.mkCljApp {
            inherit pkgs;
            modules = [ cliModule ];
          };
          cli = clj-nix.lib.mkCljApp {
            inherit pkgs;
            modules = [
              cliModule
              { nativeImage.enable = true; }
            ];
          };

          # The helpers in test/bin that the CLI scenarios run majj with.
          cliTestHelpers = pkgs.symlinkJoin {
            name = "majj-cli-test-helpers";
            paths = [
              (pkgs.writeShellApplication {
                name = "in-terminal";
                runtimeInputs = [
                  pkgs.coreutils
                  pkgs.gnugrep
                  pkgs.util-linux
                ];
                text = builtins.readFile ./test/bin/in-terminal;
              })
              (pkgs.writeShellApplication {
                name = "keys";
                text = builtins.readFile ./test/bin/keys;
              })
            ];
          };

          extensionJs = cljsRelease "extension-js" [ "editor-helper" "extension" ] [ ];

          testJs =
            cljsRelease "test-js"
              [
                "editor-helper"
                "extension"
                "integration-runner"
                "integration-suite"
                "unit-tests"
              ]
              [ ./test ];

          # The extension and its tests, with the npm packages they use.
          testTree = pkgs.buildNpmPackage {
            pname = "majj-test-tree";
            inherit (manifest) version;
            src = lib.fileset.toSource {
              root = ./.;
              fileset = lib.fileset.unions (extensionFiles ++ [ ./package-lock.json ]);
            };
            npmDepsHash = "sha256-b8TytR2fedplgckRCE9t4z2Eake0oGz8pHudr7qgM2o=";
            dontNpmBuild = true;
            installPhase = ''
              cp -r . $out
              cp -r ${testJs} $out/out
            '';
          };

          # Runs a test command in testTree. It succeeds even when the tests
          # fail, so that Nix caches the result, and records the log and exit
          # status for the matching check to judge.
          testReport =
            name: nativeBuildInputs: command:
            pkgs.runCommand "majj-${name}-report" { inherit nativeBuildInputs; } ''
              cp -r ${testTree} majj
              chmod -R u+w majj
              cd majj
              export HOME=$TMPDIR
              mkdir $out
              set +e
              {
                ${command}
              } > $out/log 2>&1
              echo $? > $out/status
            '';

          checkReport =
            name: report:
            pkgs.runCommand "majj-${name}" { } ''
              if [ "$(cat ${report}/status)" != 0 ]; then
                cat ${report}/log >&2
                exit 1
              fi
              touch $out
            '';

          # JaCoCo's line coverage of the Clojure code by the CLI scenarios,
          # which run majj on the JVM for it. It isn't a check: it's for
          # finding what the scenarios miss. JAVA_TOOL_OPTIONS reaches the
          # JVMs that majj starts itself, as jj's editor.
          cliCoverage =
            pkgs.runCommand "majj-cli-coverage"
              {
                nativeBuildInputs = [
                  cliJar
                  cliModule.jdk
                  cliTestHelpers
                  pkgs.jujutsu
                  pkgs.python3
                  pkgs.unzip
                  tact.packages.${stdenv.hostPlatform.system}.default
                ];
              }
              ''
                jacoco=${pkgs.jacoco}/share/java
                # Without a locale in the sandbox, System.out would be ASCII.
                export JAVA_TOOL_OPTIONS="-Dstdout.encoding=UTF-8 -javaagent:$jacoco/jacocoagent.jar=destfile=$TMPDIR/jacoco.exec,includes=majj.*"
                set +e
                tact --jobs "''${NIX_BUILD_CORES:-1}" ${./test/cli} > tact.log 2>&1
                tact_status=$?
                set -e
                unset JAVA_TOOL_OPTIONS
                unzip -q "$(cat ${cliJar}/nix-support/jar-path)" 'majj/*' -d classes
                mkdir -p $out
                cp tact.log $out/tact.log
                echo $tact_status > $out/tact-status
                java -jar $jacoco/jacococli.jar report $TMPDIR/jacoco.exec \
                  --classfiles classes --sourcefiles ${./src} \
                  --csv $out/coverage.csv --html $out/html --xml $out/coverage.xml
                python3 -I ${./test/coverage-summary.py} $out/coverage.xml > $out/summary.txt
              '';

          reports = {
            # The CLI's tact scenarios, run against the native binary.
            cli-scenarios =
              pkgs.runCommand "majj-cli-scenarios-report"
                {
                  nativeBuildInputs = [
                    cli
                    cliTestHelpers
                    pkgs.jujutsu
                    tact.packages.${stdenv.hostPlatform.system}.default
                  ];
                }
                ''
                  mkdir $out
                  set +e
                  tact --jobs "''${NIX_BUILD_CORES:-1}" ${./test/cli} > $out/log 2>&1
                  echo $? > $out/status
                '';
            # The .cljc tests on the JVM, for code shared with a future
            # Clojure CLI.
            jvm-unit-tests = testReport "jvm-unit-tests" [ pkgs.clojure ] ''
              ${cljEnv}
              cp -r ${testJs.src}/{deps.edn,src,test} .
              clojure -M:jvm-test
            '';
            unit-tests = testReport "unit-tests" [ pkgs.nodejs ] "node out/test/unit.js";
          }
          // lib.optionalAttrs stdenv.hostPlatform.isLinux {
            vscode-tests =
              # MAJJ_TEST_VSCODE is the Electron binary: bin/code is the CLI
              # launcher, which detaches.
              testReport "vscode-tests"
                [
                  pkgs.jujutsu
                  pkgs.nodejs
                  pkgs.xvfb-run
                ]
                ''
                  MAJJ_TEST_VSCODE=${pkgs.vscode}/lib/vscode/code \
                    xvfb-run -a node out/test/integration/runTest.js
                '';
          };
        in
        {
          packages = {
            inherit cli;
            cli-coverage = cliCoverage;
            # The CLI on the JVM, which builds much faster than cli.
            cli-jar = cliJar;
            # An unpacked VS Code extension, usable with vscode-with-extensions
            # or home-manager's programs.vscode.extensions.
            default = self.packages.${stdenv.hostPlatform.system}.majj;
            majj = stdenv.mkDerivation rec {
              pname = "vscode-extension-${manifest.publisher}-${manifest.name}";
              inherit (manifest) version;
              src = lib.fileset.toSource {
                root = ./.;
                fileset = lib.fileset.unions extensionFiles;
              };
              dontBuild = true;
              installPhase = ''
                runHook preInstall
                dir=$out/share/vscode/extensions/${passthru.vscodeExtUniqueId}
                mkdir -p $dir/out
                cp -r LICENSE README.md languages package.json syntaxes $dir/
                cp ${extensionJs}/{editorHelper,extension}.js $dir/out/
                runHook postInstall
              '';
              passthru = {
                vscodeExtName = manifest.name;
                vscodeExtPublisher = manifest.publisher;
                vscodeExtUniqueId = "${manifest.publisher}.${manifest.name}";
              };
              meta = {
                inherit (manifest) description;
                license = lib.licenses.mit;
              };
            };
          }
          // lib.mapAttrs' (name: lib.nameValuePair "${name}-report") reports;

          checks = lib.mapAttrs checkReport reports;

          devShells.default = pkgs.mkShell {
            packages = [
              cljPkgs.deps-lock
              pkgs.clojure
              pkgs.jujutsu
              pkgs.just
              pkgs.nodejs
              pkgs.prefetch-npm-deps
            ];
          };
        };

      perSystem = forAllSystems outputsFor;
    in
    {
      checks = lib.mapAttrs (_: o: o.checks) perSystem;
      devShells = lib.mapAttrs (_: o: o.devShells) perSystem;
      # Adds the CLI as pkgs.majj, and the extension to
      # pkgs.vscode-extensions.<publisher>.<name>, alongside the extensions
      # nixpkgs packages.
      overlays.default =
        final: prev:
        let
          inherit (outputsFor final) packages;
        in
        {
          majj = packages.cli;
          vscode-extensions = prev.vscode-extensions // {
            ${manifest.publisher} = prev.vscode-extensions.${manifest.publisher} or { } // {
              ${manifest.name} = packages.majj;
            };
          };
        };
      packages = lib.mapAttrs (_: o: o.packages) perSystem;
    };
}
