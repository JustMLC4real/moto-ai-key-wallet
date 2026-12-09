"""Build the LSPosed module APK into dist/ and check the result.

Usage: python build.py

Needs a JDK 17+ (JAVA_HOME, or Temurin in its default place) and the Android SDK
with build-tools and a platform installed (ANDROID_HOME, or %LOCALAPPDATA%/Android/Sdk).
The Xposed API jar is compile-only: it is downloaded once into libs/, checked
against a fixed SHA-256 and never packed into the APK.

The signing key is created in keys/ on the first run. Keep it: LSPosed and
Android only accept an update signed with the same key.

Release flow: bump VERSION_NAME/VERSION_CODE below, add a CHANGELOG entry,
run this script, then publish dist/MotoAiKeyWallet-v<version>.apk.
"""
import os
import secrets
import shutil
import subprocess
import sys
import urllib.request
import zipfile
from hashlib import sha256
from pathlib import Path

VERSION_NAME = "1.0"
VERSION_CODE = 1
PACKAGE = "com.justmlc.aikeywallet"
ENTRY_CLASS = "com.justmlc.aikeywallet.Hook"
MIN_SDK = 34
TARGET_SDK = 37
PLATFORM = "android-37.0"

XPOSED_API_URL = "https://api.xposed.info/de/robv/android/xposed/api/82/api-82.jar"
XPOSED_API_SHA256 = "f48c635f1c7469fdec0e00ad2ea0b7a6b2f5b55065784a35b7ca3a84615e8e25"

ROOT = Path(__file__).resolve().parent
BUILD = ROOT / "build"
DIST = ROOT / "dist"
KEYS = ROOT / "keys"
XPOSED_API = ROOT / "libs" / "xposed-api-82.jar"
EXE = ".exe" if os.name == "nt" else ""
BAT = ".bat" if os.name == "nt" else ""


def fail(message: str) -> None:
    print(f"FAIL: {message}")
    sys.exit(1)


def run(*args, capture=False) -> str:
    result = subprocess.run([str(a) for a in args], capture_output=True, text=True)
    if result.returncode != 0:
        fail(f"{Path(str(args[0])).name} failed:\n{result.stdout}{result.stderr}")
    return result.stdout if capture else ""


def find_java_bin() -> Path:
    candidates = []
    if os.environ.get("JAVA_HOME"):
        candidates.append(Path(os.environ["JAVA_HOME"]))
    adoptium = Path(os.environ.get("ProgramFiles", r"C:\Program Files")) / "Eclipse Adoptium"
    if adoptium.is_dir():
        candidates += sorted(adoptium.glob("jdk-*"), reverse=True)
    for home in candidates:
        if (home / "bin" / f"javac{EXE}").is_file():
            return home / "bin"
    fail("no JDK found; set JAVA_HOME")


def find_sdk() -> tuple[Path, Path]:
    roots = [os.environ.get("ANDROID_HOME"), os.environ.get("ANDROID_SDK_ROOT")]
    roots.append(str(Path(os.environ.get("LOCALAPPDATA", "")) / "Android" / "Sdk"))
    for root in filter(None, roots):
        sdk = Path(root)
        tools = sorted((sdk / "build-tools").glob("*"), key=lambda p: [int(x) for x in p.name.split(".")])
        if tools and (sdk / "platforms" / PLATFORM / "android.jar").is_file():
            return tools[-1], sdk / "platforms" / PLATFORM / "android.jar"
    fail(f"no Android SDK with build-tools and platforms;{PLATFORM}; set ANDROID_HOME")


def ensure_xposed_api() -> None:
    if not XPOSED_API.is_file():
        XPOSED_API.parent.mkdir(exist_ok=True)
        print(f"Downloading {XPOSED_API_URL}")
        urllib.request.urlretrieve(XPOSED_API_URL, XPOSED_API)
    digest = sha256(XPOSED_API.read_bytes()).hexdigest()
    if digest != XPOSED_API_SHA256:
        fail(f"{XPOSED_API.name} has SHA-256 {digest}, expected {XPOSED_API_SHA256}")


def ensure_key(java_bin: Path) -> tuple[Path, Path]:
    keystore = KEYS / "release.p12"
    password = KEYS / "password.txt"
    if keystore.is_file() and password.is_file():
        return keystore, password
    KEYS.mkdir(exist_ok=True)
    password.write_text(secrets.token_urlsafe(24), encoding="ascii")
    print("Creating signing key in keys/ (keep this folder private and backed up)")
    run(java_bin / f"keytool{EXE}", "-genkeypair", "-keystore", keystore, "-storetype", "PKCS12",
        "-storepass:file", password, "-alias", "release", "-keyalg", "RSA", "-keysize", "4096",
        "-validity", "36500", "-dname", "CN=JustMLC, O=Moto AI Key Wallet")
    return keystore, password


def check_sources() -> None:
    changelog = (ROOT / "CHANGELOG.md").read_text(encoding="utf-8")
    if f"## {VERSION_NAME}\n" not in changelog:
        fail(f"CHANGELOG.md has no '## {VERSION_NAME}' entry")
    init = (ROOT / "assets" / "xposed_init").read_text(encoding="utf-8").strip()
    if init != ENTRY_CLASS:
        fail(f"assets/xposed_init names {init!r}, expected {ENTRY_CLASS!r}")
    for path in [*ROOT.glob("src/**/*.java"), *ROOT.glob("tests/*.java"), ROOT / "AndroidManifest.xml"]:
        if b"\r" in path.read_bytes():
            fail(f"{path.relative_to(ROOT)} contains CR line endings")


def check_apk(apk: Path, build_tools: Path) -> None:
    """Re-read the signed APK and check what LSPosed and Android will see."""
    badging = run(build_tools / f"aapt2{EXE}", "dump", "badging", apk, capture=True)
    for needed in (f"package: name='{PACKAGE}' versionCode='{VERSION_CODE}' versionName='{VERSION_NAME}'",
                   f"minSdkVersion:'{MIN_SDK}'", f"targetSdkVersion:'{TARGET_SDK}'"):
        if needed not in badging:
            fail(f"APK badging lacks {needed}")
    tree = run(build_tools / f"aapt2{EXE}", "dump", "xmltree", "--file", "AndroidManifest.xml", apk, capture=True)
    for meta in ("xposedmodule", "xposeddescription", "xposedminversion", "xposedscope"):
        if f'"{meta}"' not in tree:
            fail(f"manifest lacks meta-data {meta}")
    with zipfile.ZipFile(apk) as z:
        names = set(z.namelist())
        for needed in ("classes.dex", "assets/xposed_init", "resources.arsc"):
            if needed not in names:
                fail(f"APK is missing {needed}")
        dex = z.read("classes.dex")
    if b"Lcom/justmlc/aikeywallet/Hook;" not in dex:
        fail("classes.dex does not contain the hook class")
    run(build_tools / f"apksigner{BAT}", "verify", "--min-sdk-version", MIN_SDK, apk)


def main() -> None:
    check_sources()
    java_bin = find_java_bin()
    # d8 and apksigner are scripts that look for Java through JAVA_HOME.
    os.environ["JAVA_HOME"] = str(java_bin.parent)
    build_tools, android_jar = find_sdk()
    ensure_xposed_api()
    keystore, password = ensure_key(java_bin)
    print(f"JDK: {java_bin.parent}\nbuild-tools: {build_tools.name}, platform: {PLATFORM}")

    shutil.rmtree(BUILD, ignore_errors=True)
    classes, test_classes, res = BUILD / "classes", BUILD / "test-classes", BUILD / "res.zip"
    classes.mkdir(parents=True)
    test_classes.mkdir()

    sources = sorted(ROOT.glob("src/**/*.java"))
    run(java_bin / f"javac{EXE}", "-source", "8", "-target", "8", "-Xlint:-options", "-Werror",
        "-encoding", "UTF-8", "-bootclasspath", android_jar, "-classpath", XPOSED_API,
        "-d", classes, *sources)

    # Plain JVM checks of the pure logic; android.jar only satisfies the class references.
    run(java_bin / f"javac{EXE}", "-encoding", "UTF-8", "-d", test_classes,
        "-classpath", os.pathsep.join(map(str, [classes, android_jar, XPOSED_API])),
        *sorted(ROOT.glob("tests/*.java")))
    print(run(java_bin / f"java{EXE}", "-cp",
              os.pathsep.join(map(str, [test_classes, classes, android_jar, XPOSED_API])),
              "com.justmlc.aikeywallet.ChooseTargetTest", capture=True).strip())

    # Only our classes go into the dex; the Xposed API is provided by LSPosed at runtime.
    class_files = sorted(classes.rglob("*.class"))
    run(build_tools / f"d8{BAT}", "--release", "--min-api", MIN_SDK, "--lib", android_jar,
        "--classpath", XPOSED_API, "--output", BUILD, *class_files)

    run(build_tools / f"aapt2{EXE}", "compile", "--dir", ROOT / "res", "-o", res)
    unsigned = BUILD / "unsigned.apk"
    run(build_tools / f"aapt2{EXE}", "link", "-o", unsigned, "-I", android_jar,
        "--manifest", ROOT / "AndroidManifest.xml", "-A", ROOT / "assets",
        "--min-sdk-version", MIN_SDK, "--target-sdk-version", TARGET_SDK,
        "--version-code", VERSION_CODE, "--version-name", VERSION_NAME, res)
    with zipfile.ZipFile(unsigned, "a", zipfile.ZIP_DEFLATED) as z:
        z.write(BUILD / "classes.dex", "classes.dex")

    aligned = BUILD / "aligned.apk"
    run(build_tools / f"zipalign{EXE}", "-P", "16", "-f", "4", unsigned, aligned)
    DIST.mkdir(exist_ok=True)
    apk = DIST / f"MotoAiKeyWallet-v{VERSION_NAME}.apk"
    run(build_tools / f"apksigner{BAT}", "sign", "--ks", keystore, "--ks-pass", f"file:{password}",
        "--ks-key-alias", "release", "--min-sdk-version", MIN_SDK, "--out", apk, aligned)
    apk.with_suffix(".apk.idsig").unlink(missing_ok=True)

    check_apk(apk, build_tools)
    print(f"OK: {apk.relative_to(ROOT)} ({apk.stat().st_size} bytes), "
          f"SHA-256 {sha256(apk.read_bytes()).hexdigest()}")


if __name__ == "__main__":
    main()
