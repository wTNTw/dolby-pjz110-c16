"""Repackage one unencrypted fragmented AC-4 audio track for Android. Requires ffprobe."""
import argparse
import json
import struct
import subprocess
from pathlib import Path


def require(ok, message):
    if not ok:
        raise ValueError(message)


def pack(*values):
    return struct.pack(f">{len(values)}I", *values)


def box(tag, data):
    return pack(len(data) + 8) + tag + data


def boxes(data):
    pos = 0
    while pos < len(data):
        size, tag = struct.unpack_from(">I4s", data, pos)
        require(8 <= size <= len(data) - pos, "Invalid or extended box size")
        yield tag, data[pos+8:pos+size]
        pos += size


def one(data, tag):
    items = [payload for key, payload in boxes(data) if tag == key]
    require(len(items) == 1, f"Expected one {tag!r}")
    return items[0]


def scale(header):
    offset = 20 if header[0] else 12
    return struct.unpack_from(">I", header, offset)[0]


def flatten(source):
    require(source.stat().st_size <= 256 * 1024**2, "Input exceeds 256 MiB")
    data = source.read_bytes()
    ftyp = box(b"ftyp", one(data, b"ftyp"))
    moov = one(data, b"moov")
    one(moov, b"mvex")
    trak = one(moov, b"trak")
    require(not any(t == b"edts" for t, _ in boxes(trak)), "Edit lists unsupported")
    mdia = one(trak, b"mdia")
    stsd = one(one(one(mdia, b"minf"), b"stbl"), b"stsd")
    require(stsd[:8] == pack(0, 1), "Expected a single sample description")
    entry = one(stsd[8:], b"ac-4")
    one(entry[28:], b"dac4")
    require(not any(k == b"sinf" for k, _ in boxes(entry[28:])), "Encrypted track")
    clock = scale(one(mdia, b"mdhd"))
    movie = scale(one(moov, b"mvhd"))
    require(clock and movie, "Invalid timescale")
    info = json.loads(subprocess.check_output([
        "ffprobe", "-v", "error", "-protocol_whitelist", "file", "-f", "mov",
        "-show_entries", "stream=time_base,codec_tag_string:packet=pts,duration,pos,size",
        "-of", "json", str(source.resolve())]))
    require(info["streams"] == [dict(codec_tag_string="ac-4", time_base=f"1/{clock}")],
            "Expected one AC-4 audio stream")
    packets = info["packets"]
    require(packets, "No samples")
    spans = []
    pos = 0
    for tag, payload in boxes(data):
        if tag == b"mdat":
            spans.append((pos+8, pos+8+len(payload)))
        pos += len(payload)+8
    sizes, raw, runs = [], bytearray(), []
    ticks = index = end = 0
    for packet in packets:
        start, size, dt = (int(packet[k]) for k in ("pos", "size", "duration"))
        require(start >= end and size > 0 and dt > 0 and int(packet["pts"]) == ticks,
                "Non-contiguous timestamps or overlapping samples")
        end = start + size
        while index < len(spans) and start >= spans[index][1]:
            index += 1
        require(index < len(spans) and spans[index][0] <= start and end <= spans[index][1],
                "Sample outside mdat")
        raw.extend(data[start:end])
        sizes.append(size)
        ticks += dt
        if runs and runs[-1] == dt:
            runs[-2] += 1
        else:
            runs.extend((1, dt))

    def rewrite(container):
        out = bytearray()
        for tag, payload in boxes(container):
            if tag == b"mvex":
                continue
            if tag in (b"trak", b"mdia", b"minf"):
                payload = rewrite(payload)
            elif tag in (b"mvhd", b"tkhd", b"mdhd"):
                require(payload[0] in (0, 1), "Unsupported header version")
                width = 8 if payload[0] else 4
                offset = 2 * width + (12 if tag == b"tkhd" else 8)
                duration = ticks if tag == b"mdhd" else (ticks*movie + clock//2)//clock
                payload = payload[:offset] + duration.to_bytes(width, "big") + payload[offset+width:]
            elif tag == b"stbl":
                payload = (box(b"stsd", stsd) + box(b"stts", pack(0, len(runs)//2, *runs))
                           + box(b"stsc", pack(0, 1, 1, len(sizes), 1))
                           + box(b"stsz", pack(0, 0, len(sizes), *sizes))
                           + box(b"stco", pack(0, 1, len(ftyp)+8)))
            out.extend(box(tag, payload))
        return bytes(out)

    return ftyp + box(b"mdat", raw) + box(b"moov", rewrite(moov))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    result = flatten(args.source)
    with args.output.open("xb") as output:
        output.write(result)
