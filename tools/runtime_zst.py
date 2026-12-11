"""The Python runtime (jniLibs/<abi>/libpython.zip.so) as a zstd-compressed tar instead of a zip.

A zip compresses each of its ~1,200 files on its own; one zstd stream over all of them finds what
they share, and is about 3.7 MB smaller per ABI (15.1 -> 11.4 MB on arm64) while unpacking faster
on the phone (0.11 s against the zip's 0.18 s, measured 2026-12-11). PythonRuntime.unpackRuntime
reads either, by the file's first bytes.

Level 22 with a 16 MB window: a bigger window saved only 0.13 MB more and needs that much memory
to unpack. Entries keep the zip's order and bytes; a symlink (stored in the zip as a small file
naming its target) becomes a tar symlink, which the app writes back out the way it did from the
zip. Needs the zstandard package (pip install zstandard).
"""
import io
import tarfile
import zipfile

import zstandard

MAGIC = b"\x28\xb5\x2f\xfd"
LEVEL = 22
WINDOW_LOG = 24


def is_zst(path):
    with open(path, "rb") as f:
        return f.read(4) == MAGIC


def _is_symlink(info):
    return (info.external_attr >> 16) & 0o170000 == 0o120000


def zip_to_zst(zip_bytes):
    zin = zipfile.ZipFile(io.BytesIO(zip_bytes))
    buf = io.BytesIO()
    with tarfile.open(fileobj=buf, mode="w", format=tarfile.USTAR_FORMAT) as tar:
        for info in zin.infolist():
            ti = tarfile.TarInfo(info.filename.rstrip("/"))
            ti.mtime = 0
            ti.mode = (info.external_attr >> 16) & 0o7777 or (0o755 if info.is_dir() else 0o644)
            if info.is_dir():
                ti.type = tarfile.DIRTYPE
                tar.addfile(ti)
            elif _is_symlink(info):
                ti.type = tarfile.SYMTYPE
                ti.linkname = zin.read(info).decode()
                tar.addfile(ti)
            else:
                data = zin.read(info)
                ti.size = len(data)
                tar.addfile(ti, io.BytesIO(data))
    raw = buf.getvalue()
    params = zstandard.ZstdCompressionParameters.from_level(LEVEL, window_log=WINDOW_LOG, source_size=len(raw))
    return zstandard.ZstdCompressor(compression_params=params).compress(raw)


def zst_to_zip(zst_bytes):
    """The zip the runtime was packed from (same entries, bytes and modes), for trimming again."""
    raw = zstandard.ZstdDecompressor().decompress(zst_bytes, max_output_size=1 << 31)
    out = io.BytesIO()
    with tarfile.open(fileobj=io.BytesIO(raw), mode="r") as tar, zipfile.ZipFile(out, "w") as zout:
        for ti in tar.getmembers():
            if ti.isdir():
                info = zipfile.ZipInfo(ti.name + "/")
                info.external_attr = (0o040000 | ti.mode) << 16
                zout.writestr(info, b"")
            elif ti.issym():
                info = zipfile.ZipInfo(ti.name)
                info.create_system = 3
                info.external_attr = (0o120000 | 0o777) << 16
                zout.writestr(info, ti.linkname.encode(), compress_type=zipfile.ZIP_DEFLATED, compresslevel=9)
            else:
                info = zipfile.ZipInfo(ti.name)
                info.create_system = 3
                info.external_attr = (0o100000 | ti.mode) << 16
                zout.writestr(info, tar.extractfile(ti).read(), compress_type=zipfile.ZIP_DEFLATED, compresslevel=9)
    return out.getvalue()
