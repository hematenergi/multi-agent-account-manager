import {
  copyFileSync,
  cpSync,
  mkdirSync,
  readFileSync,
  rmSync,
  writeFileSync,
} from "node:fs";
import { execFileSync } from "node:child_process";
import { fileURLToPath } from "node:url";
import { dirname, join } from "node:path";

const repoRoot = dirname(dirname(fileURLToPath(import.meta.url)));

const source = new URL("../src-tauri/icons/android/", import.meta.url);
const destination = new URL("../src-tauri/gen/android/app/src/main/res/", import.meta.url);
const configPath = new URL("../src-tauri/tauri.conf.json", import.meta.url);
const { productName } = JSON.parse(readFileSync(configPath, "utf8"));
const appLabel = productName.replaceAll("&", "&amp;").replaceAll("<", "&lt;").replaceAll(">", "&gt;");

cpSync(source, destination, { recursive: true });

const stringsPath = new URL("values/strings.xml", destination);
const strings = readFileSync(stringsPath, "utf8");
const updatedStrings = strings.replace(
  /(<string name="(?:app_name|main_activity_title)">)[^<]*(<\/string>)/g,
  (_match, openingTag, closingTag) => `${openingTag}"${appLabel}"${closingTag}`,
);

if (updatedStrings !== strings) {
  writeFileSync(stringsPath, updatedStrings);
}

// Android extracts native APK entries into the executable nativeLibraryDir.
const abiByTarget = {
  "aarch64-linux-android": "arm64-v8a",
  "armv7-linux-androideabi": "armeabi-v7a",
  "x86_64-linux-android": "x86_64",
  "i686-linux-android": "x86",
};
const selectedTargets = process.env.APK_TARGET === "aarch64"
  ? ["aarch64-linux-android"]
  : Object.keys(abiByTarget);
execFileSync("node", ["scripts/fetch-sing-box.mjs", "--targets", selectedTargets.join(",")], {
  cwd: repoRoot,
  stdio: "inherit",
});

const appDir = join(repoRoot, "src-tauri", "gen", "android", "app");
const gradlePath = join(appDir, "build.gradle.kts");
const nativePackaging = `    sourceSets.getByName("main").jniLibs.srcDir("src/main/singbox")
    packaging {
        jniLibs.useLegacyPackaging = true
        jniLibs.keepDebugSymbols.add("**/libsing-box.so")
    }`;
const gradle = readFileSync(gradlePath, "utf8");
if (!gradle.includes(nativePackaging)) {
  const updated = gradle.replace(/^android \{\r?\n/m, `$&${nativePackaging}\n`);
  if (updated === gradle) {
    throw new Error("[sing-box] could not configure native packaging in the Android app");
  }
  writeFileSync(gradlePath, updated);
}

for (const oldAsset of ["arm64", "armv7", "amd64", "386"]) {
  rmSync(join(appDir, "src", "main", "assets", `sing-box-${oldAsset}`), { force: true });
}
for (const [target, abi] of Object.entries(abiByTarget)) {
  const abiDir = join(appDir, "src", "main", "singbox", abi);
  const dest = join(abiDir, "libsing-box.so");
  if (!selectedTargets.includes(target)) {
    rmSync(dest, { force: true });
    continue;
  }
  const src = join(repoRoot, "src-tauri", "binaries", `sing-box-${target}`);
  mkdirSync(abiDir, { recursive: true });
  copyFileSync(src, dest);
  console.log(`[sing-box] packaged: ${dest}`);
}
