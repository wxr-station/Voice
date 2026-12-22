#!/usr/bin/env node
import { mkdirSync, readFileSync } from "node:fs";
import { homedir } from "node:os";
import { join } from "node:path";
import { fail, guard, run } from "./lib/cli.ts";

const SIGNING = process.env.VOICE_WXR_SIGNING ?? join(homedir(), ".config/voice-wxr/keystore.properties");
const UNSIGNED = "app/build/outputs/apk/foss/release/app-foss-release-unsigned.apk";
const OUTPUT_DIR = "app/build/wxr";

const HELP = `Builds and signs the release APK of this fork, see wxr/README.md.

Usage: nix-shell wxr/shell.nix --run 'scripts/build_wxr.ts <version>'
The version looks like 26.12.5-wxr.1. The key is the one in ${SIGNING},
or in the file that VOICE_WXR_SIGNING names. The APK ends up in ${OUTPUT_DIR}.`;

function build(version: string) {
  if (!/^\d+\.\d+\.\d+-wxr\.\d+$/.test(version)) fail(HELP);
  const signing = Object.fromEntries(
    readFileSync(SIGNING, "utf8")
      .split("\n")
      .filter((line) => line.includes("="))
      .map((line) => [line.slice(0, line.indexOf("=")), line.slice(line.indexOf("=") + 1)]),
  );
  run("./gradlew", ["--no-scan", ":app:assembleFossRelease", `-Pvoice.versionName=${version}`], {
    inherit: true,
    check: true,
  });
  mkdirSync(OUTPUT_DIR, { recursive: true });
  const apk = join(OUTPUT_DIR, `voice-${version}.apk`);
  run(
    "apksigner",
    [
      ...["sign", "--ks", signing.storeFile, "--ks-key-alias", signing.keyAlias],
      ...["--ks-pass", "env:STORE_PASSWORD", "--key-pass", "env:KEY_PASSWORD"],
      ...["--out", apk, UNSIGNED],
    ],
    {
      check: true,
      env: { ...process.env, STORE_PASSWORD: signing.storePassword, KEY_PASSWORD: signing.keyPassword },
    },
  );
  console.log(run("apksigner", ["verify", "--print-certs", apk], { check: true }).stdout + apk);
}

const args = process.argv.slice(2);
if (args.length !== 1 || args[0].startsWith("-")) {
  console.log(HELP);
} else {
  await guard(() => build(args[0]));
}
