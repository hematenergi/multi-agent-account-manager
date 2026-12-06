import { chmodSync, existsSync, mkdirSync, rmSync } from "node:fs";
import { createHash } from "node:crypto";
import { execFileSync } from "node:child_process";
import { join, resolve } from "node:path";

const SING_BOX_VERSION = "1.11.4";
const TARGET_ASSETS = {
  "aarch64-apple-darwin": {
    archive: `sing-box-${SING_BOX_VERSION}-darwin-arm64.tar.gz`,
    sha256: "f4349633befd75c972a5a958cbfb6236a1e20b585425ae7c3ec73e5fa29217c5",
    binName: "sing-box",
    outName: "sing-box-aarch64-apple-darwin",
    isZip: false,
  },
  "x86_64-apple-darwin": {
    archive: `sing-box-${SING_BOX_VERSION}-darwin-amd64.tar.gz`,
    sha256: "ba5ee4d4630b6cb36c24f0f33d7f9b790b185eceebc74818ca6ff1283bd5e94b",
    binName: "sing-box",
    outName: "sing-box-x86_64-apple-darwin",
    isZip: false,
  },
  "x86_64-pc-windows-msvc": {
    archive: `sing-box-${SING_BOX_VERSION}-windows-amd64.zip`,
    sha256: "8a681dbd6fa84f03d41e9e8637a8ff4df3d1d209556585ebf004b48325f9d70e",
    binName: "sing-box.exe",
    outName: "sing-box-x86_64-pc-windows-msvc.exe",
    isZip: true,
  },
  "x86_64-unknown-linux-gnu": {
    archive: `sing-box-${SING_BOX_VERSION}-linux-amd64.tar.gz`,
    sha256: "0bb762ef286b36c2016d9107fc1f089be7a75f6d579b33f067d31e696c05927e",
    binName: "sing-box",
    outName: "sing-box-x86_64-unknown-linux-gnu",
    isZip: false,
  },
  "aarch64-linux-android": {
    archive: `sing-box-${SING_BOX_VERSION}-android-arm64.tar.gz`,
    sha256: "fb6c05a3647eb4dbcb18763133cddb3090a786f40be8dab9eecc00920bb1f37f",
    binName: "sing-box",
    outName: "sing-box-aarch64-linux-android",
    isZip: false,
  },
  "armv7-linux-androideabi": {
    archive: `sing-box-${SING_BOX_VERSION}-android-armv7.tar.gz`,
    sha256: "1a39b9b0fa4c32772292370122b2829ea2709af5c4d4c584a07fcfe8f67443fe",
    binName: "sing-box",
    outName: "sing-box-armv7-linux-androideabi",
    isZip: false,
  },
  "x86_64-linux-android": {
    archive: `sing-box-${SING_BOX_VERSION}-android-amd64.tar.gz`,
    sha256: "aca697d62524910ab0683f0adf10fbf9a3bdefd71a4a83e6fed520d6b3796d7f",
    binName: "sing-box",
    outName: "sing-box-x86_64-linux-android",
    isZip: false,
  },
  "i686-linux-android": {
    archive: `sing-box-${SING_BOX_VERSION}-android-386.tar.gz`,
    sha256: "92dbff9cec491da689d6768e46cd1259270a81fdd8942d91bfbe10cc1b5b63ce",
    binName: "sing-box",
    outName: "sing-box-i686-linux-android",
    isZip: false,
  },
};

function defaultHostTargets() {
  if (process.platform === "darwin") {
    return process.arch === "arm64" ? ["aarch64-apple-darwin"] : ["x86_64-apple-darwin"];
  }
  if (process.platform === "win32") {
    return ["x86_64-pc-windows-msvc"];
  }
  return [];
}

function parseTargetsArg(argv) {
  const idx = argv.indexOf("--targets");
  if (idx >= 0 && argv[idx + 1]) {
    return argv[idx + 1]
      .split(",")
      .map((s) => s.trim())
      .filter(Boolean);
  }
  return defaultHostTargets();
}

async function fetchBinaryForTarget(target, binDir) {
  const spec = TARGET_ASSETS[target];
  if (!spec) {
    throw new Error(`Unsupported sing-box target triple: ${target}`);
  }
  const destPath = join(binDir, spec.outName);
  const url = `https://github.com/SagerNet/sing-box/releases/download/v${SING_BOX_VERSION}/${spec.archive}`;
  console.log(`[sing-box] downloading ${url}`);
  const resp = await fetch(url, { redirect: "follow" });
  if (!resp.ok) {
    throw new Error(`Failed to download ${url}: HTTP ${resp.status}`);
  }
  const bytes = Buffer.from(await resp.arrayBuffer());
  const sha256 = createHash("sha256").update(bytes).digest("hex");
  if (sha256 !== spec.sha256) {
    throw new Error(`SHA-256 mismatch for ${spec.archive}: expected ${spec.sha256}, got ${sha256}`);
  }
  const tmpDir = join(binDir, `.tmp-${target}`);
  rmSync(tmpDir, { recursive: true, force: true });
  mkdirSync(tmpDir, { recursive: true });

  const archivePath = join(tmpDir, spec.archive);
  const { writeFileSync, copyFileSync } = await import("node:fs");
  writeFileSync(archivePath, bytes);

  try {
    if (spec.isZip) {
      if (process.platform === "win32") {
        try {
          execFileSync("tar", ["-xf", archivePath, "-C", tmpDir], { stdio: "inherit" });
        } catch {
          execFileSync(
            "powershell",
            [
              "-NoProfile",
              "-Command",
              `Add-Type -AssemblyName System.IO.Compression.FileSystem; [System.IO.Compression.ZipFile]::ExtractToDirectory('${archivePath.replaceAll("'", "''")}', '${tmpDir.replaceAll("'", "''")}')`,
            ],
            { stdio: "inherit" }
          );
        }
      } else {
        execFileSync("unzip", ["-oq", archivePath, "-d", tmpDir], { stdio: "inherit" });
      }
    } else {
      execFileSync("tar", ["-xzf", archivePath, "-C", tmpDir], { stdio: "inherit" });
    }
    const innerFolder = spec.archive.replace(/(\.tar\.gz|\.zip)$/, "");
    const extracted = join(tmpDir, innerFolder, spec.binName);
    if (!existsSync(extracted)) {
      throw new Error(`Expected binary not found in archive: ${extracted}`);
    }
    copyFileSync(extracted, destPath);
    if (!spec.isZip) {
      chmodSync(destPath, 0o755);
    }
    console.log(`[sing-box] ready: ${destPath}`);
  } finally {
    rmSync(tmpDir, { recursive: true, force: true });
  }
}

async function main() {
  const targets = parseTargetsArg(process.argv.slice(2));
  if (targets.length === 0) {
    console.log("[sing-box] no targets to fetch on this platform");
    return;
  }
  const binDir = resolve(process.cwd(), "src-tauri", "binaries");
  mkdirSync(binDir, { recursive: true });
  for (const target of targets) {
    await fetchBinaryForTarget(target, binDir);
  }
  if (process.platform === "darwin") {
    const arm64Bin = join(binDir, "sing-box-aarch64-apple-darwin");
    const x64Bin = join(binDir, "sing-box-x86_64-apple-darwin");
    const universalBin = join(binDir, "sing-box-universal-apple-darwin");
    if (targets.includes("aarch64-apple-darwin") && targets.includes("x86_64-apple-darwin")) {
      execFileSync("lipo", ["-create", "-output", universalBin, arm64Bin, x64Bin], {
        stdio: "inherit",
      });
      chmodSync(universalBin, 0o755);
      console.log(`[sing-box] ready: ${universalBin}`);
    }
  }
}

main().catch((err) => {
  console.error(err);
  process.exit(1);
});
