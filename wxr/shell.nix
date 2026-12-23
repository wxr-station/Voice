# Everything needed to build and test this fork on NixOS:
#   nix-shell wxr/shell.nix --run './gradlew voiceUnitTest'
let
  pkgs = import <nixpkgs> {
    config = {
      allowUnfree = true;
      android_sdk.accept_license = true;
    };
  };

  buildToolsVersion = "37.0.0";

  androidSdk =
    (pkgs.androidenv.composeAndroidPackages {
      # The Android Gradle plugin asks for 36.0.0.
      buildToolsVersions = [ buildToolsVersion "36.0.0" ];
      # Must match sdk-compile in gradle/libs.versions.toml.
      platformVersions = [ "37.2" ];
      includeEmulator = false;
      includeSystemImages = false;
      includeNDK = false;
      includeCmake = false;
      includeSources = false;
    }).androidsdk;
  sdkRoot = "${androidSdk}/libexec/android-sdk";
in
pkgs.mkShell {
  packages = [
    androidSdk
    pkgs.jdk25
    pkgs.nodejs
  ];

  ANDROID_HOME = sdkRoot;
  JAVA_HOME = pkgs.jdk25.home;

  # NixOS can't run the aapt2 that the Android Gradle plugin downloads.
  GRADLE_OPTS = "-Dorg.gradle.project.android.aapt2FromMavenOverride=${sdkRoot}/build-tools/${buildToolsVersion}/aapt2";

  shellHook = ''
    export PATH="${sdkRoot}/build-tools/${buildToolsVersion}:$PATH"
  '';
}
