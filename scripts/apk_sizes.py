"""Writes the latest release's APK sizes into README.md, docs/index.html and docs/llms.txt.

GitHub loads a release page's list of files after the page itself, and the site fills its sizes
in with JavaScript, so whatever reads a page as it's sent (AI tools, search engines) never saw
them. Here they're written into the pages themselves. Run by .github/workflows/apk-sizes.yml when
a release is published; by hand: python scripts/apk_sizes.py [--check].

Standard library only. GITHUB_TOKEN, if set, is sent with the request (a higher rate limit).
"""
import json
import os
import re
import sys
import urllib.request

REPO = "d-gibr1l/ComfortDL"
ABIS = ["arm64-v8a", "armeabi-v7a", "universal", "x86_64"]
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def latest_release():
    req = urllib.request.Request(
        f"https://api.github.com/repos/{REPO}/releases/latest",
        headers={"Accept": "application/vnd.github+json", "User-Agent": "comfort-apk-sizes"},
    )
    token = os.environ.get("GITHUB_TOKEN")
    if token:
        req.add_header("Authorization", f"Bearer {token}")
    with urllib.request.urlopen(req, timeout=30) as r:
        return json.load(r)


def mb(size):
    # As the site's own script shows them (Math.round of MiB).
    return f"{round(size / 1048576)} MB"


def assets_by_abi(release):
    out = {}
    for abi in ABIS:
        for a in release.get("assets", []):
            if a["name"].endswith(f"-{abi}.apk"):
                out[abi] = a
    return out


def sub(pattern, repl, text, flags=0, name=""):
    new, n = re.subn(pattern, repl, text, flags=flags)
    if n == 0:
        raise SystemExit(f"apk_sizes: '{name}' not found; the page changed, update this script")
    return new


def update_readme(text, apks):
    for abi, a in apks.items():
        # The APK's name links to its file (the link changes each release); its size beside it.
        text = sub(
            rf"^\| (?:\[`{re.escape(abi)}`\]\([^)\n]*\)|`{re.escape(abi)}`) \|([^|\n]*)\| \d+ MB \|$",
            lambda m: f"| [`{abi}`]({a['browser_download_url']}) |{m.group(1)}| {mb(a['size'])} |",
            text, re.M, f"README {abi} row",
        )
    if "arm64-v8a" in apks:
        text = sub(r"In the \d+ MB arm64-v8a APK", f"In the {mb(apks['arm64-v8a']['size'])} arm64-v8a APK", text, name="README arm64 line")
    return text


def update_llms(text, apks, version):
    text = sub(r"sizes as of v[\w.\-]+:", f"sizes as of v{version}:", text, name="llms version")
    for abi, a in apks.items():
        text = sub(rf"^(  - {re.escape(abi)}, [^:\n]+: )\d+ MB$", rf"\g<1>{mb(a['size'])}", text, re.M, f"llms {abi} line")
    if "arm64-v8a" in apks:
        text = sub(r"of the \d+ MB arm64-v8a APK", f"of the {mb(apks['arm64-v8a']['size'])} arm64-v8a APK", text, name="llms arm64 line")
    return text


def update_site(text, apks):
    for abi, a in apks.items():
        text = sub(
            rf'(<a class="apk[^"]*" data-abi="{re.escape(abi)}" href=")[^"]*(">.*?<span class="size">)[^<]*(</span>)',
            lambda m: m.group(1) + a["browser_download_url"] + m.group(2) + mb(a["size"]) + m.group(3),
            text, re.S, f"site {abi} link",
        )
    # The big Download button: arm64-v8a (most phones; the page's script swaps in armeabi-v7a on
    # a 32-bit phone).
    if "arm64-v8a" in apks:
        u = apks["arm64-v8a"]
        text = sub(r'(id="hero-download" href=")[^"]*(")', lambda m: m.group(1) + u["browser_download_url"] + m.group(2), text, name="site hero link")
        text = sub(r'(<span class="hero-size" id="hero-size">)[^<]*(</span>)', lambda m: m.group(1) + " · " + mb(u["size"]) + m.group(2), text, name="site hero size")
    return text


def main():
    check = "--check" in sys.argv
    release = latest_release()
    version = release["tag_name"].lstrip("v")
    apks = assets_by_abi(release)
    if not apks:
        raise SystemExit(f"apk_sizes: no APKs in {release['tag_name']}")
    changed = []
    for rel, fn in [
        ("README.md", lambda t: update_readme(t, apks)),
        ("docs/llms.txt", lambda t: update_llms(t, apks, version)),
        ("docs/index.html", lambda t: update_site(t, apks)),
    ]:
        path = os.path.join(ROOT, rel)
        with open(path, encoding="utf-8", newline="") as f:
            old = f.read()
        crlf = "\r\n" in old
        new = fn(old.replace("\r\n", "\n"))
        if crlf:
            new = new.replace("\n", "\r\n")
        if new != old:
            changed.append(rel)
            if not check:
                with open(path, "w", encoding="utf-8", newline="") as f:
                    f.write(new)
    print(f"v{version}: " + (", ".join(f"{abi} {mb(a['size'])}" for abi, a in apks.items())))
    print(("would change: " if check else "changed: ") + (", ".join(changed) or "nothing"))


if __name__ == "__main__":
    main()
