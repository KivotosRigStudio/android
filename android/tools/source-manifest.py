#!/usr/bin/env python3
"""Check or update hashes from the Git index. No build/cache files or working-tree CRLF conversion."""
from pathlib import Path
import argparse
import hashlib
import subprocess

ROOT = Path(__file__).resolve().parents[2]
NAME = "SOURCE-SHA256SUMS.txt"


def git(*args, data=None):
    return subprocess.run(["git", *args], input=data, stdout=subprocess.PIPE,
                          check=True, cwd=ROOT).stdout


def index_files():
    for entry in git("ls-files", "-s", "-z").split(b"\0"):
        if not entry:
            continue
        header, path = entry.split(b"\t", 1)
        mode, oid, stage = header.split()
        if mode not in (b"100644", b"100755") or stage != b"0" or b"\n" in path or b"\r" in path:
            raise ValueError(f"Unsupported or unresolved Git entry: {path!r}")
        yield path.decode(), oid


def contents(files):
    buf = git("cat-file", "--batch", data=b"".join(oid + b"\n" for _, oid in files))
    result = {}
    cursor = 0
    for name, oid in files:
        end = buf.index(b"\n", cursor)
        actual, kind, size = buf[cursor:end].split()
        if kind != b"blob" or oid != actual:
            raise ValueError(f"Invalid Git blob: {name}")
        first = end + 1
        cursor = first + int(size) + 1
        result[name] = buf[first:cursor - 1]
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--write", action="store_true", help="Regenerate from staged version; stage manifest separately")
    args = parser.parse_args()
    blobs = contents(list(index_files()))
    prior = blobs.pop(NAME, None)
    result = "".join(hashlib.sha256(data).hexdigest() + "  " + name + "\n"
                     for name, data in sorted(blobs.items())).encode()
    if args.write:
        (ROOT / NAME).write_bytes(result)
    elif prior != result:
        raise SystemExit("Staged SOURCE-SHA256SUMS.txt is not an exact index manifest")
    print(f"{len(blobs)} Git blobs; manifest SHA-256 {hashlib.sha256(result).hexdigest()}")


if __name__ == "__main__":
    main()
