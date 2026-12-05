#!/usr/bin/env python3
"""
从 MP4/M4A 文件中提取 AC-4 原始帧，包装成 ac4core 所需的帧流格式：
  [uint32_le frame_len][0xac 0x40 sync header + raw AC-4 frame]...
"""
import argparse
import struct
from pathlib import Path


CONTAINER_BOXES = {
    b"moov", b"trak", b"mdia", b"minf", b"stbl", b"edts", b"udta", b"dinf",
}


def iter_boxes(buf: bytes, start: int, end: int):
    pos = start
    while pos + 8 <= end:
        size = struct.unpack_from(">I", buf, pos)[0]
        btype = buf[pos + 4:pos + 8]
        hdr = 8
        if size == 1:
            if pos + 16 > end:
                break
            size = struct.unpack_from(">Q", buf, pos + 8)[0]
            hdr = 16
        elif size == 0:
            size = end - pos
        if size < hdr or pos + size > end:
            break
        yield btype, pos + hdr, pos + size
        pos += size


def find_ac4_stbl(buf: bytes) -> dict | None:
    """扫描所有 moov/trak，返回含 ac-4 条目的 stbl 字典。"""
    for btype, s, e in iter_boxes(buf, 0, len(buf)):
        if btype == b"moov":
            for tb, ts, te in iter_boxes(buf, s, e):
                if tb == b"trak":
                    stbl = _scan_trak(buf, ts, te)
                    if stbl is not None:
                        return stbl
    return None


def _scan_trak(buf: bytes, start: int, end: int) -> dict | None:
    boxes = {}
    def walk(s, e):
        for bt, bs, be in iter_boxes(buf, s, e):
            if bt in (b"mdia", b"minf", b"stbl"):
                walk(bs, be)
            else:
                boxes[bt] = (bs, be)
    walk(start, end)
    if b"stsd" not in boxes:
        return None
    s, e = boxes[b"stsd"]
    # stsd: version(1)+flags(3)+entry_count(4) -> entry_size(4)+format(4)
    if s + 16 > e:
        return None
    entry_count = struct.unpack_from(">I", buf, s + 4)[0]
    pos = s + 8
    has_ac4 = False
    for _ in range(entry_count):
        if pos + 8 > e:
            break
        esz = struct.unpack_from(">I", buf, pos)[0]
        efmt = buf[pos + 4:pos + 8]
        if efmt == b"ac-4":
            has_ac4 = True
            break
        if esz < 8:
            break
        pos += esz
    if not has_ac4:
        return None
    return boxes


def parse_stsz(buf: bytes, s: int, e: int) -> list[int]:
    # version/flags(4), sample_size(4), sample_count(4)
    sample_size, sample_count = struct.unpack_from(">II", buf, s + 4)
    if sample_size != 0:
        return [sample_size] * sample_count
    return list(struct.unpack_from(f">{sample_count}I", buf, s + 12))


def parse_stco(buf: bytes, s: int, e: int, is64: bool) -> list[int]:
    cnt = struct.unpack_from(">I", buf, s + 4)[0]
    fmt = f">{cnt}Q" if is64 else f">{cnt}I"
    return list(struct.unpack_from(fmt, buf, s + 8))


def parse_stsc(buf: bytes, s: int, e: int) -> list[tuple[int, int, int]]:
    cnt = struct.unpack_from(">I", buf, s + 4)[0]
    res = []
    for i in range(cnt):
        res.append(struct.unpack_from(">III", buf, s + 8 + i * 12))
    return res


def extract_ac4_frames(m4a_path: Path, out_path: Path, start_frame: int = 0, max_frames: int = 0):
    buf = m4a_path.read_bytes()
    stbl = find_ac4_stbl(buf)
    if stbl is None:
        raise RuntimeError(f"未在 {m4a_path} 中找到 ac-4 音轨")

    sizes = parse_stsz(buf, *stbl[b"stsz"])
    if b"stco" in stbl:
        chunks = parse_stco(buf, *stbl[b"stco"], is64=False)
    elif b"co64" in stbl:
        chunks = parse_stco(buf, *stbl[b"co64"], is64=True)
    else:
        raise RuntimeError("缺少 stco/co64")
    stsc = parse_stsc(buf, *stbl[b"stsc"])

    # 展开每个 sample 的 (offset, size)
    offsets = []
    samp_idx = 0
    num_chunks = len(chunks)
    for idx, (first_chunk, spc, _sdi) in enumerate(stsc):
        next_first = stsc[idx + 1][0] if idx + 1 < len(stsc) else (num_chunks + 1)
        for c in range(first_chunk - 1, next_first - 1):
            cur = chunks[c]
            for _ in range(spc):
                if samp_idx >= len(sizes):
                    break
                sz = sizes[samp_idx]
                offsets.append((cur, sz))
                cur += sz
                samp_idx += 1

    assert len(offsets) == len(sizes), f"sample count mismatch {len(offsets)} != {len(sizes)}"

    end_frame = len(offsets) if max_frames <= 0 else min(len(offsets), start_frame + max_frames)
    selected = offsets[start_frame:end_frame]

    with out_path.open("wb") as f:
        for off, sz in selected:
            raw = buf[off:off + sz]
            if sz < 0xFFFF:
                hdr = b"\xac\x40" + struct.pack(">H", sz)
            else:
                hdr = b"\xac\x40\xff\xff" + sz.to_bytes(3, "big")
            pkt = hdr + raw
            f.write(struct.pack("<I", len(pkt)))
            f.write(pkt)

    dur_sec = len(selected) * 2048 / 48000.0
    print(f"{m4a_path.name} -> {out_path.name}: 提取 {len(selected)} 帧 (总 {len(offsets)} 帧, 范围 {start_frame}..{end_frame}), 约 {dur_sec:.2f}s")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("input_m4a", type=Path)
    ap.add_argument("output_bin", type=Path)
    ap.add_argument("--start-frame", type=int, default=0)
    ap.add_argument("--max-frames", type=int, default=0)
    args = ap.parse_args()
    extract_ac4_frames(args.input_m4a, args.output_bin, args.start_frame, args.max_frames)


if __name__ == "__main__":
    main()
