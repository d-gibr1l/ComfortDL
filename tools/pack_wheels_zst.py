"""Packs the bundled pure-Python wheels in app/src/main/assets/python_packages/*.whl
into zstd-compressed POSIX ustar tars (*.tar.zst) using tools/runtime_zst.py.

Each wheel is a ZIP that compresses every .py file independently (~4.08 MB total across
yt-dlp, gallery-dl, instaloader, yt-dlp-ejs and pysocks). One zstd stream per wheel finds
redundancy across the hundreds of extractor modules (~2.39 MB total, saving ~1.7 MB in
every APK) while unpacking faster on-device via the already-bundled zstd-jni and
PythonRuntime.untarTo.

Usage:
    py tools/pack_wheels_zst.py            # convert any .whl in assets/python_packages/
    py tools/pack_wheels_zst.py --verify   # also verify unpacked bytes match the source .whl
"""
import argparse
import glob
import io
import os
import tarfile
import zipfile

import runtime_zst

PKG_DIR = os.path.join(
    os.path.dirname(os.path.abspath(__file__)),
    "..", "app", "src", "main", "assets", "python_packages",
)


def pack_wheel(whl_path, verify=False):
    stem = os.path.splitext(whl_path)[0]
    out_path = stem + ".tar.zst"
    with open(whl_path, "rb") as f:
        whl_bytes = f.read()
    zst_bytes = runtime_zst.zip_to_zst(whl_bytes)
    if verify:
        import zstandard
        raw = zstandard.ZstdDecompressor().decompress(zst_bytes, max_output_size=1 << 31)
        with zipfile.ZipFile(io.BytesIO(whl_bytes)) as zin, tarfile.open(fileobj=io.BytesIO(raw), mode="r") as tf:
            zip_files = {i.filename: zin.read(i) for i in zin.infolist() if not i.is_dir()}
            tar_files = {m.name: tf.extractfile(m).read() for m in tf.getmembers() if m.isfile()}
            if zip_files != tar_files:
                raise RuntimeError(f"Verification mismatch for {os.path.basename(whl_path)}")
    with open(out_path, "wb") as f:
        f.write(zst_bytes)
    return len(whl_bytes), len(zst_bytes), out_path


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--verify", action="store_true")
    parser.add_argument("--remove-whl", action="store_true")
    args = parser.parse_args()

    whls = sorted(glob.glob(os.path.join(PKG_DIR, "*.whl")))
    if not whls:
        print("No .whl files found in", PKG_DIR)
        return
    total_before = 0
    total_after = 0
    for whl in whls:
        before, after, out_path = pack_wheel(whl, verify=args.verify)
        total_before += before
        total_after += after
        print(f"  {os.path.basename(whl):22} {before / 1024 / 1024:.2f} MB -> {os.path.basename(out_path):26} {after / 1024 / 1024:.2f} MB")
        if args.remove_whl:
            os.remove(whl)
    print(f"Total: {total_before / 1024 / 1024:.2f} MB -> {total_after / 1024 / 1024:.2f} MB (saved {(total_before - total_after) / 1024 / 1024:.2f} MB)")


if __name__ == "__main__":
    main()
