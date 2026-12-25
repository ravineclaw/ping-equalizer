"""Tests the built mod in a real Fabric client on a real Paper server. See README.md in this folder."""
import argparse
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import time
import urllib.request
import zipfile
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

TESTS = Path(__file__).resolve().parent
REPO = TESTS.parent
WORK = TESTS / "work"
CACHE = Path(os.environ.get("PETEST_CACHE", TESTS / "cache"))
VERSIONS = json.loads((REPO / "tools" / "versions.json").read_text(encoding="utf-8"))
WINDOWS = os.name == "nt"

LOADER = "0.20.1"
PORT = 25871
PLAYER = "PETest"
# Paper has no builds for these, but the next version speaks the same protocol
PAPER_FOR = {"1.21.2": "1.21.3", "26.1": "26.1.1"}

SUITES = {
    "full": "delay accuracy, server packets, switching servers, leaving",
    "switch": "12 server switches with 400 ms of delay",
    "no-support": "a server that doesn't know the mod",
    "commands-only": "changes refused when chat is set to commands only",
    "hidden-chat": "changes refused when chat is hidden",
    "singleplayer": "delay in a singleplayer world",
    "paper-bug": "shows that Paper before 26.1.2 kicks players with a high ping even with the mod off",
}
# The other suites don't depend on the Minecraft version much, so a release only runs them on the oldest and newest
RELEASE_EXTRAS = ["switch", "no-support", "commands-only", "hidden-chat", "singleplayer"]


def family(version):
    return next((name for name, versions in VERSIONS.items() if version in versions), None)


# Downloads

def get(url):
    for attempt in range(4):
        try:
            request = urllib.request.Request(url, headers={"User-Agent": "mod-compat-test"})
            return urllib.request.urlopen(request, timeout=120).read()
        except OSError:
            if attempt == 3:
                raise
            time.sleep(2 + 3 * attempt)


def get_json(url):
    return json.loads(get(url))


def download(url, file, sha1=None):
    if file.exists() and file.stat().st_size:
        return file
    data = get(url)
    if sha1 and hashlib.sha1(data).hexdigest() != sha1:
        raise RuntimeError(f"wrong checksum for {url}")
    file.parent.mkdir(parents=True, exist_ok=True)
    part = file.with_name(file.name + ".part")
    part.write_bytes(data)
    part.replace(file)
    return file


def rule_os():
    return {"win32": "windows", "darwin": "osx"}.get(sys.platform, "linux")


def allowed(rules):
    result = not rules
    for rule in rules or []:
        wanted = rule.get("os", {})
        if "features" not in rule and wanted.get("name", rule_os()) == rule_os() and wanted.get("arch", "x86_64") in ("x86_64", "x64", "amd64"):
            result = rule["action"] == "allow"
    return result


class Client:
    """The files needed to start one Minecraft version with Fabric."""

    def __init__(self, version):
        manifest = get_json("https://piston-meta.mojang.com/mc/game/version_manifest_v2.json")
        meta = get_json(next(v["url"] for v in manifest["versions"] if v["id"] == version))
        profile = get_json(f"https://meta.fabricmc.net/v2/versions/loader/{version}/{LOADER}/profile/json")
        self.main_class = profile["mainClass"]
        self.asset_index = meta["assetIndex"]["id"]
        self.server = meta["downloads"]["server"]
        self.jvm_arguments = meta["arguments"]["jvm"]

        libraries, jobs = {}, []
        for library in meta["libraries"]:
            artifact = library.get("downloads", {}).get("artifact")
            if artifact and allowed(library.get("rules")):
                parts = library["name"].split(":")
                path = CACHE / "libraries" / artifact["path"]
                libraries[":".join(parts[:2] + parts[3:])] = path
                jobs.append((artifact["url"], path, artifact["sha1"]))
        for library in profile["libraries"]:
            group, name, number = library["name"].split(":")[:3]
            relative = f"{group.replace('.', '/')}/{name}/{number}/{name}-{number}.jar"
            libraries[f"{group}:{name}"] = CACHE / "libraries" / relative
            jobs.append((f"{library['url'].rstrip('/')}/{relative}", CACHE / "libraries" / relative))
        jar = CACHE / "clients" / f"{version}.jar"
        jobs.append((meta["downloads"]["client"]["url"], jar, meta["downloads"]["client"]["sha1"]))

        index = download(meta["assetIndex"]["url"], CACHE / "assets" / "indexes" / f"{self.asset_index}.json", meta["assetIndex"]["sha1"])
        for asset in {entry["hash"] for entry in json.loads(index.read_text(encoding="utf-8"))["objects"].values()}:
            path = CACHE / "assets" / "objects" / asset[:2] / asset
            jobs.append((f"https://resources.download.minecraft.net/{asset[:2]}/{asset}", path, asset))
        with ThreadPoolExecutor(24) as pool:
            list(pool.map(lambda job: download(*job), jobs))
        self.classpath = os.pathsep.join(map(str, [*libraries.values(), jar]))

    def java_flags(self, natives):
        """The same ones the official launcher uses. Some versions crash at startup without them."""
        natives.mkdir(exist_ok=True)
        values = {"natives_directory": natives, "launcher_name": "petest", "launcher_version": "1", "classpath": self.classpath}
        flags = []
        for argument in self.jvm_arguments:
            if isinstance(argument, dict):
                if not allowed(argument["rules"]):
                    continue
                argument = argument["value"]
            for flag in [argument] if isinstance(argument, str) else argument:
                flags.append(re.sub(r"\$\{(\w+)}", lambda match: str(values[match.group(1)]), flag))
        return flags


def fabric_api(version):
    query = f"loaders=%5B%22fabric%22%5D&game_versions=%5B%22{version}%22%5D"
    newest = get_json(f"https://api.modrinth.com/v2/project/fabric-api/version?{query}")[0]
    file = next(f for f in newest["files"] if f["primary"])
    return download(file["url"], CACHE / "fabric-api" / file["filename"], file["hashes"]["sha1"])


def paper(version):
    build = get_json(f"https://fill.papermc.io/v3/projects/paper/versions/{PAPER_FOR.get(version, version)}/builds")[0]
    file = build["downloads"]["server:default"]
    return download(file["url"], CACHE / "paper" / file["name"])


# Building

def java_home(major):
    configured = os.environ.get(f"JAVA_HOME_{major}")
    roots = [Path("C:/Program Files/Java"), Path("C:/Program Files/Eclipse Adoptium"), Path("/usr/lib/jvm"), Path.home() / ".sdkman/candidates/java"]
    found = [Path(configured)] if configured else [p for root in roots if root.exists() for p in sorted(root.iterdir()) if re.search(rf"(^|\D){major}(\D|$)", p.name)]
    for home in found:
        if (home / "bin" / ("java.exe" if WINDOWS else "java")).exists():
            return home
    raise SystemExit(f"Java {major} not found. Set JAVA_HOME_{major}.")


def java(version):
    return str(java_home(21 if family(version) == "1.21.x" else 25) / "bin" / "java")


def gradle(folder, *arguments, major=25):
    wrapper = folder / ("gradlew.bat" if WINDOWS else "gradlew")
    if not wrapper.exists():
        wrapper = REPO / wrapper.name
    environment = {**os.environ, "JAVA_HOME": str(java_home(major))}
    subprocess.run([str(wrapper), "-p", str(folder), "-q", *arguments], env=environment, check=True)


def branch_folder(name):
    """Where the branch with the same name as the version family is checked out."""
    output = subprocess.run(["git", "-C", str(REPO), "worktree", "list", "--porcelain"], capture_output=True, text=True, check=True).stdout
    for block in output.split("\n\n"):
        if f"branch refs/heads/{name}" in block.splitlines():
            return Path(block.splitlines()[0].removeprefix("worktree "))
    raise SystemExit(f"Branch {name} isn't checked out. Run: git worktree add ../{name} {name}")


def mod_jar(name, build=False):
    folder = branch_folder(name)
    if build:
        gradle(folder, "build", major=21 if name == "1.21.x" else 25)
    number = re.search(r"^mod_version=(.+)$", (folder / "gradle.properties").read_text(encoding="utf-8"), re.M).group(1).strip()
    jar = folder / "build" / "libs" / f"ravenclawspingequalizer-{number}+{name}.jar"
    if not jar.exists():
        raise SystemExit(f"{jar} doesn't exist. Build it first or leave out --no-build.")
    return jar


def helper_jar(project):
    return TESTS / project / "build" / "libs" / f"{project}.jar"


# Running

def start(command, folder, log, **options):
    options.setdefault("stdin", subprocess.DEVNULL)
    with open(log, "wb") as output:
        return subprocess.Popen(command, cwd=folder, stdout=output, stderr=subprocess.STDOUT, **options)


def kill(process):
    if process and process.poll() is None:
        if WINDOWS:
            subprocess.run(["taskkill", "/T", "/F", "/PID", str(process.pid)], capture_output=True)
        else:
            process.kill()
        process.wait(30)


def read(log):
    return log.read_text(encoding="utf-8", errors="replace") if log.exists() else ""


def wait_for(text, log, process, seconds):
    end = time.time() + seconds
    while text not in read(log):
        if process.poll() is not None or time.time() > end:
            return text in read(log)
        time.sleep(1)
    return True


class Run:
    def __init__(self, version, suite, jar):
        self.version, self.suite, self.jar = version, suite, jar
        self.folder = WORK / f"{version}-{suite}"
        self.server, self.game = self.folder / "server", self.folder / "client"
        self.server_log, self.client_log = self.folder / "server.log", self.folder / "client.log"

    def prepare(self):
        shutil.rmtree(self.folder, ignore_errors=True)
        (self.server / "plugins").mkdir(parents=True)
        (self.game / "mods").mkdir(parents=True)
        self.client = Client(self.version)
        for source in (self.jar, fabric_api(self.version), helper_jar(f"client-{family(self.version)}")):
            shutil.copy(source, self.game / "mods")
        shutil.copy(helper_jar("server-plugin"), self.server / "plugins")

        chat = {"commands-only": 1, "hidden-chat": 2}.get(self.suite, 0)
        self.write(self.game / "options.txt", pauseOnLostFocus="false", onboardAccessibility="false", skipMultiplayerWarning="true",
                   joinedFirstServer="true", tutorialStep="none", soundCategory_master="0.0", renderDistance=4, maxFps=120, narrator=0, chatVisibility=chat, separator=":")
        (self.server / "eula.txt").write_text("eula=true\n", encoding="utf-8")
        (self.server / "bukkit.yml").write_text("settings:\n  connection-throttle: -1\n", encoding="utf-8")
        self.write(self.server / "server.properties", **{
            "server-ip": "127.0.0.1", "server-port": PORT, "online-mode": "false", "accepts-transfers": "true", "white-list": "false",
            "enforce-whitelist": "false", "enforce-secure-profile": "false", "level-type": "minecraft\\:flat", "generate-structures": "false",
            "view-distance": 4, "simulation-distance": 4, "spawn-protection": 0, "max-players": 2})

    @staticmethod
    def write(file, separator="=", **settings):
        file.write_text("".join(f"{key}{separator}{value}\n" for key, value in settings.items()), encoding="utf-8")

    def start_client(self, *arguments):
        port = PORT + 1 if self.suite == "paper-bug" else PORT
        return start([java(self.version), "-Xmx3G", f"-Dpetest.suite={self.suite}", f"-Dpetest.server=127.0.0.1:{port}",
                      "-DFabricMcEmu=net.minecraft.client.main.Main", *self.client.java_flags(self.folder / "natives"), self.client.main_class,
                      "--username", PLAYER, "--uuid", hashlib.md5(f"OfflinePlayer:{PLAYER}".encode()).hexdigest(), "--accessToken", "0",
                      "--version", self.version, "--versionType", "release", "--gameDir", str(self.game),
                      "--assetsDir", str(CACHE / "assets"), "--assetIndex", self.client.asset_index,
                      "--width", "640", "--height", "360", *arguments], self.game, self.client_log)

    def run(self):
        self.prepare()
        results = self.singleplayer() if self.suite == "singleplayer" else self.multiplayer()
        log = read(self.client_log)
        errors = [line for line in log.splitlines() if re.search(r"(?i)ping_?equalizer", line) and re.search(r"WARN|ERROR|Exception|\bat net\.ravenclaw", line)
                  and "file:/" not in line and "Reference map" not in line]
        results.append(f"{'FAIL' if errors else 'PASS'} no errors from the mod in the client log :: {errors[:3]}")
        if any(self.game.glob("crash-reports/*")):
            results.append("FAIL client crashed")
        resets = sum(bool(re.match(r"PASS (switch \d+|transfer) resets", line)) for line in results)
        told = log.count("disabled after switching servers.")
        if resets or told:
            results.append(f"{'PASS' if resets == told else 'FAIL'} player told about each reset :: {told} messages for {resets} resets")
        (self.folder / "result.txt").write_text("\n".join(results) + "\n", encoding="utf-8")
        return results

    def multiplayer(self):
        server = client = proxy = None
        try:
            server = start([java(self.version), "-Xmx2G", f"-Dpetest.suite={self.suite}", "-jar", str(paper(self.version)), "--nogui"], self.server, self.server_log)
            if not wait_for("Done (", self.server_log, server, 420):
                return ["FAIL server didn't start"]
            port = PORT
            if self.suite == "paper-bug":
                port = PORT + 1
                proxy = subprocess.Popen([sys.executable, str(TESTS / "lagproxy.py"), str(port), str(PORT), "200"])
            client = self.start_client("--quickPlayMultiplayer", f"127.0.0.1:{port}")
            finished = wait_for("[PETEST] DONE", self.server_log, client, 600)
            results = [line.strip() for line in re.findall(r"\[PETEST\] ((?:PASS|FAIL).*)", read(self.server_log))]
            if not finished:
                results.append(f"FAIL the test didn't finish :: client exit code {client.poll()}")
            for process in (client, server):
                try:
                    process.wait(25)
                except subprocess.TimeoutExpired:
                    pass
            return results
        finally:
            for process in (client, server, proxy):
                kill(process)

    def singleplayer(self):
        # Worlds made by Paper can't be opened in singleplayer, so a vanilla server makes one
        shutil.rmtree(self.server / "plugins")
        jar = download(self.client.server["url"], CACHE / "vanilla" / f"{self.version}.jar", self.client.server["sha1"])
        server = start([java(self.version), "-Xmx2G", "-jar", str(jar), "--nogui"], self.server, self.server_log, stdin=subprocess.PIPE)
        try:
            if not wait_for("Done (", self.server_log, server, 180):
                return ["FAIL vanilla server didn't start"]
            server.communicate(b"stop\n", 60)
        finally:
            kill(server)
        shutil.copytree(self.server / "world", self.game / "saves" / "petest", ignore=shutil.ignore_patterns("session.lock"))
        client = self.start_client("--quickPlaySingleplayer", "petest")
        try:
            finished = wait_for("[PETEST-CLIENT] DONE", self.client_log, client, 180)
            results = [line.strip() for line in re.findall(r"\[PETEST-CLIENT\] ((?:PASS|FAIL).*)", read(self.client_log))]
            return results if finished else results + ["FAIL the test didn't finish"]
        finally:
            kill(client)


def arguments():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter,
                                     epilog="suites:\n" + "\n".join(f"  {name:<14} {text}" for name, text in SUITES.items()))
    parser.add_argument("versions", nargs="*", help="Minecraft versions, or 26.x and 1.21.x for all of them")
    parser.add_argument("--suite", action="append", choices=SUITES, help="what to test, can be repeated (default: full)")
    parser.add_argument("--release", action="store_true", help="everything a release needs: full on every version and the other suites on the oldest and newest")
    parser.add_argument("--jar", type=Path, help="test this jar instead of building one")
    parser.add_argument("--no-build", action="store_true", help="use the jars that are already built")
    parser.add_argument("-v", "--verbose", action="store_true", help="show every check, not only the failed ones")
    options = parser.parse_args()
    if not options.versions and not options.release:
        parser.error("give at least one version, or --release")
    options.versions = [v for name in options.versions or VERSIONS for v in VERSIONS.get(name, [name])]
    unknown = [v for v in options.versions if not family(v)]
    if unknown:
        parser.error(f"unsupported versions: {', '.join(unknown)}")
    return options


def main():
    options = arguments()
    if options.release:
        ends = [v for name in VERSIONS for v in (VERSIONS[name][0], VERSIONS[name][-1]) if v in options.versions]
        runs = [(v, suite) for suite in RELEASE_EXTRAS for v in ends] + [(v, "full") for v in options.versions]
    else:
        runs = [(v, suite) for suite in options.suite or ["full"] for v in options.versions]

    if not options.no_build:
        gradle(TESTS, "build")
    jars = {name: options.jar or mod_jar(name, not options.no_build) for name in {family(v) for v, _ in runs}}

    failed = []
    for version, suite in runs:
        jar = jars[family(version)]
        started = time.time()
        try:
            results = Run(version, suite, jar.resolve()).run()
        except (OSError, RuntimeError, subprocess.SubprocessError, StopIteration, zipfile.BadZipFile) as error:
            results = [f"FAIL couldn't run the test :: {error!r}"]
        failures = [line for line in results if line.startswith("FAIL")]
        if failures:
            failed.append(f"{version} {suite}")
        digest = hashlib.sha1(jar.read_bytes()).hexdigest()[:10]
        print(f"{'FAILED' if failures else 'OK':<6} {version} {suite}, {len(results) - len(failures)} of {len(results)} checks passed, {time.time() - started:.0f} s, jar {digest}", flush=True)
        for line in results if options.verbose else failures:
            print("       " + line[:600], flush=True)
    print(f"{len(runs) - len(failed)} of {len(runs)} runs passed" + (f". Failed: {', '.join(failed)}" if failed else ""))
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
