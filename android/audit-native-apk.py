"""Static ELF and direct-map checks. Reads APK members; never extracts or loads code."""
from pathlib import Path
from zipfile import ZipFile, ZIP_STORED
import hashlib
import json
import struct
import sys

PAGE = 16384


def loads(data):
    if data[:6] != b"\x7fELF\x02\x01" or len(data) < 64:
        raise ValueError("Expected ELF64 little endian")
    offset, = struct.unpack_from("<Q", data, 32)
    stride, count = struct.unpack_from("<HH", data, 54)
    if stride < 56 or not count or offset + count * stride > len(data):
        raise ValueError("Bad program header table")
    found = 0
    for i in range(count):
        kind, _, pos, addr, _, size, memory, align = struct.unpack_from("<II6Q", data, offset + i * stride)
        if kind != 1:
            continue
        if size > memory or pos + size > len(data):
            raise ValueError("Bad PT_LOAD bounds")
        if align < PAGE or align & (align - 1) or (addr - pos) % align:
            raise ValueError("Unaligned PT_LOAD")
        found += 1
    if not found:
        raise ValueError("No PT_LOAD segment")
    return found


def audit(path):
    libraries, failed = {}, {}
    with path.open("rb") as raw, ZipFile(path) as archive:
        digest = hashlib.file_digest(raw, "sha256").hexdigest()
        for item in archive.infolist():
            name = item.filename
            if not name.startswith("lib/") or not name.endswith(".so"):
                continue
            if name in libraries:
                raise ValueError("Duplicate library: " + name)
            try:
                if item.compress_type == ZIP_STORED:
                    raw.seek(item.header_offset)
                    header = raw.read(30)
                    if header[:4] != b"PK\x03\x04" or len(header) != 30:
                        raise ValueError("Bad local entry")
                    data_offset = item.header_offset + 30 + sum(struct.unpack_from("<HH", header, 26))
                    if data_offset % PAGE:
                        raise ValueError("Direct-map offset not aligned")
                libraries[name] = loads(archive.read(item))
            except (ValueError, struct.error) as e:
                failed[name] = str(e)
    if not libraries and not failed:
        raise ValueError("No native libraries")
    return dict(sha256=digest, failed=failed, libraries=libraries)


if __name__ == "__main__":
    result = audit(Path(sys.argv[1]))
    print(json.dumps(result, indent=2))
    sys.exit(bool(result["failed"]))
