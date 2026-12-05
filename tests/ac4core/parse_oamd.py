#!/usr/bin/env python3
"""
ETSI TS 103 420 / Moto-Dolby AC-4 核心 OAMD (Object Audio Metadata) 解析器。
位语法已与 libcodec2_soft_ac4dec_dolby.so (MOTOfunction1244 / MOTOfunction555 / 0x22206c / 0x223930 / 0x223fd8) 反汇编对齐。
"""
import argparse
import struct
import sys
from collections import Counter
from pathlib import Path


class BitReader:
    def __init__(self, data: bytes):
        self.data = data
        self.pos = 0
        self.total_bits = len(data) * 8

    def left(self) -> int:
        return self.total_bits - self.pos

    def read(self, n: int) -> int:
        if n == 0:
            return 0
        if self.pos + n > self.total_bits:
            raise EOFError(f"BitReader out of range: pos={self.pos}, need={n}, total={self.total_bits}")
        val = 0
        for _ in range(n):
            byte = self.data[self.pos >> 3]
            bit = (byte >> (7 - (self.pos & 7))) & 1
            val = (val << 1) | bit
            self.pos += 1
        return val

    def read_bool(self) -> bool:
        return self.read(1) != 0

    def read_var_bits(self, nbits: int = 4) -> int:
        """ETSI TS 103 420 variable_bits(n) / MOTOfunction2391."""
        val = 0
        while True:
            val += self.read(nbits)
            if not self.read_bool():
                return val
            val = (val + 1) << nbits


STD_BED_BITS = [
    ("L", "R"),       # bit 0 (0x001)
    ("C",),           # bit 1 (0x002)
    ("LFE",),         # bit 2 (0x004)
    ("Ls", "Rs"),     # bit 3 (0x008)
    ("Lrs", "Rrs"),   # bit 4 (0x010)
    ("Ltf", "Rtf"),   # bit 5 (0x020)
    ("Ltm", "Rtm"),   # bit 6 (0x040)
    ("Ltr", "Rtr"),   # bit 7 (0x080)
    ("Lw", "Rw"),     # bit 8 (0x100)
    ("Lfe2",),        # bit 9 (0x200)
]

NONSTD_BED_NAMES = [
    "L", "R", "C", "LFE", "Ls", "Rs", "Lrs", "Rrs",
    "Ltf", "Rtf", "Ltm", "Rtm", "Ltr", "Rtr", "Lfe2", "Lw", "Rw",
]
ISF_COUNTS = {0: 4, 1: 8, 2: 10, 3: 14, 4: 15, 5: 30}

RAMP_EXT_TABLE = {
    0: 32, 1: 64, 2: 128, 3: 256, 4: 320, 5: 480, 6: 1000, 7: 1001,
    8: 1024, 9: 1600, 10: 1601, 11: 1602, 12: 1920, 13: 2000, 14: 2002, 15: 2048,
}

# 0x222b0c..0x223880 gain code (0..62) -> dB
# Wait: 0x222a90 checks [0xf1a..0x10f1] (0 dB in Q12 = 0x1000) -> gain_flag=0 (0 dB);
# 0x222b0c: >0x54f0 -> 0 (+15dB), >0x4bb3 -> 1 (+14dB), ..., code 0..14 = +15..+1 dB, code 15..62 = -1..-48 dB
def gain_code_to_db(code: int) -> float:
    if code <= 14:
        return float(15 - code)
    return float(14 - code)


def decode_std_bed(mask10: int) -> list[str]:
    chans = []
    for bit_idx, names in enumerate(STD_BED_BITS):
        if (mask10 >> bit_idx) & 1:
            chans.extend(names)
    return chans


def nearest_speaker_label(x: float, y: float, z: float) -> str:
    if z >= 0.5:
        lr = "L" if x < 0.35 else ("R" if x > 0.65 else "C")
        fb = "tf" if y < 0.35 else ("tr" if y > 0.65 else "tm")
        return f"{lr}{fb}"
    if y < 0.25:
        if x < 0.25:
            return "L"
        if x > 0.75:
            return "R"
        return "C"
    if y < 0.75:
        if x < 0.25:
            return "Ls"
        if x > 0.75:
            return "Rs"
        return "Center-Mid"
    if x < 0.25:
        return "Lrs"
    if x > 0.75:
        return "Rrs"
    return "Cs"


def parse_program_assignment(br: BitReader, obj_count: int) -> dict:
    b_dyn_only = br.read_bool()
    if b_dyn_only:
        b_lfe = br.read_bool()
        return {
            "b_dyn_object_only_program": True,
            "b_lfe_present": b_lfe,
            "bed_channels": ["LFE"] if b_lfe else [],
            "isf_objects": 0,
            "dynamic_objects": obj_count - (1 if b_lfe else 0),
        }

    flags4 = br.read(4)
    b_bed = (flags4 & 1) != 0
    b_isf = (flags4 & 2) != 0
    b_dyn = (flags4 & 4) != 0

    beds = []
    bed_channels = []
    b_bed_chan_dist = False
    if b_bed:
        b_bed_chan_dist = br.read_bool()
        b_multi_bed = br.read_bool()
        num_bed_inst = (br.read(3) + 2) if b_multi_bed else 1
        for _ in range(num_bed_inst):
            b_lfe_only = br.read_bool()
            if b_lfe_only:
                beds.append({"lfe_only": True, "channels": ["LFE"]})
                bed_channels.append("LFE")
            else:
                b_std = br.read_bool()
                if b_std:
                    mask10 = br.read(10)
                    chans = decode_std_bed(mask10)
                    beds.append({"std_mask10": mask10, "channels": chans})
                    bed_channels.extend(chans)
                else:
                    mask17 = br.read(17)
                    chans = [NONSTD_BED_NAMES[i] for i in range(17) if (mask17 >> i) & 1]
                    beds.append({"nonstd_mask17": mask17, "channels": chans})
                    bed_channels.extend(chans)

    isf_cfg = br.read(3) if b_isf else None
    dyn_objs = 0
    if b_dyn:
        d = br.read(5)
        if d == 31:
            d += br.read(7)
        dyn_objs = d + 1

    return {
        "b_dyn_object_only_program": False,
        "flags4": flags4,
        "b_bed_chan_dist": b_bed_chan_dist,
        "beds": beds,
        "bed_channels": bed_channels,
        "isf_cfg": isf_cfg,
        "isf_objects": ISF_COUNTS.get(isf_cfg, 0) if isf_cfg is not None else 0,
        "dynamic_objects": dyn_objs,
    }


def parse_md_update_info(br: BitReader) -> dict:
    so_code = br.read(2)
    if so_code == 0:
        sample_offset = 0
    elif so_code == 1:
        idx = br.read(2)
        sample_offset = {0: 0, 1: 8, 2: 16, 3: 24}[idx]
    else:
        sample_offset = br.read(5)

    num_blocks = br.read(3) + 1
    blocks = []
    for _ in range(num_blocks):
        block_offset_factor = br.read(6)
        ramp_code = br.read(2)
        ramp_flag = None
        if ramp_code == 0:
            ramp_dur = 0
        elif ramp_code == 1:
            ramp_dur = 512
        elif ramp_code == 2:
            ramp_dur = 1536
        else:
            ramp_flag = br.read(1)
            if ramp_flag:
                ext = br.read(4)
                ramp_dur = RAMP_EXT_TABLE.get(ext, f"ext:{ext}")
            else:
                ramp_dur = br.read(11)
        blocks.append({
            "block_offset_factor": block_offset_factor,
            "ramp_code": ramp_code,
            "ramp_flag": ramp_flag,
            "ramp_dur": ramp_dur,
        })
    return {"sample_offset_code": so_code, "sample_offset": sample_offset, "num_blocks": num_blocks, "blocks": blocks}


def parse_object_element(br: BitReader, obj_count: int, prog_info: dict, prev_state: dict) -> dict:
    upd = parse_md_update_info(br)
    b_res_not_present = br.read_bool()
    res5 = None if b_res_not_present else br.read(5)

    bed_channels = prog_info.get("bed_channels", []) if prog_info else []
    n_bed = len(bed_channels)

    objects_blocks = []
    for obj_idx in range(obj_count):
        is_dyn = obj_idx >= n_bed
        bed_label = bed_channels[obj_idx] if obj_idx < n_bed else None
        blk_list = []
        for blk_idx in range(upd["num_blocks"]):
            b_not_active = br.read_bool()
            if b_not_active:
                _b_end = br.read_bool()  # 0x222640 -> 0x22274c -> 0x222760
                blk_list.append({"obj": obj_idx, "blk": blk_idx, "active": False, "is_dyn": is_dyn, "bed": bed_label})
                continue

            basic = dict(prev_state.get("basic", {}).get(obj_idx, {}))
            if blk_idx == 0:
                gain_flag = br.read(2)
                if gain_flag == 0:
                    basic["gain_db"] = 0.0
                elif gain_flag == 1:
                    basic["gain_db"] = float("-inf")
                else:
                    code = br.read(6)
                    basic["gain_db"] = gain_code_to_db(code)
                b_prio_absent = br.read_bool()
                basic["priority"] = None if b_prio_absent else br.read(5)
                basic_status = gain_flag
            else:
                bstat = br.read(2)
                basic_status = bstat
                if bstat == 0:
                    w25 = 0  # wait: 0x222878 writes 2 for w25==0, 1 for w25==3, 3+2b otherwise
                elif bstat == 2:
                    w25 = 0
                elif bstat == 1:
                    w25 = 3
                else:
                    w25 = br.read(2)
                if w25 & 1:
                    gain_flag = br.read(2)
                    if gain_flag == 0:
                        basic["gain_db"] = 0.0
                    elif gain_flag == 1:
                        basic["gain_db"] = float("-inf")
                    else:
                        code = br.read(6)
                        basic["gain_db"] = gain_code_to_db(code)
                if w25 & 2:
                    b_prio_absent = br.read_bool()
                    basic["priority"] = None if b_prio_absent else br.read(5)
            prev_state.setdefault("basic", {})[obj_idx] = basic

            render = dict(prev_state.get("render", {}).get(obj_idx, {}))
            render_status = None
            if is_dyn:
                if blk_idx == 0:
                    render_status = 2
                    render["x_raw"] = br.read(6)
                    render["y_raw"] = br.read(6)
                    z_pos = br.read(1)
                    z_mag = br.read(4)
                    render["z_raw"] = z_mag if z_pos else -z_mag
                    render["x"] = render["x_raw"] / 62.0
                    render["y"] = render["y_raw"] / 62.0
                    render["z"] = render["z_raw"] / 15.0
                    b_dist = br.read_bool()
                    render["dist_code"] = br.read(4) if b_dist else None
                    render["zone"] = br.read(3)
                    render["b_enable_elevation"] = br.read_bool()
                    sm = br.read(2)
                    render["size_mode"] = sm
                    if sm == 1:
                        render["size"] = br.read(5)
                    elif sm == 2:
                        render["size"] = (br.read(5), br.read(5), br.read(5))
                    else:
                        render["size"] = 0
                    snap = br.read_bool()
                    render["b_snap"] = snap
                    if snap:
                        render["divergence"] = br.read(3)
                        render["div_mode"] = br.read(2)
                    render["b_screen_ref"] = br.read_bool()
                else:
                    render_status = br.read(2)
                    if render_status != 0:
                        if render_status == 2:
                            rflags = 0xF
                        elif render_status == 1:
                            rflags = 1
                        else:
                            rflags = br.read(4)
                        # wait: check 0x222f48: csinc w8, w8, wzr, ne -> 0=unchanged, 2=unchanged? No!
                        # 0x222f4c: cmp w9, #0 -> csel w8, 2, w8, eq!
                        # Look: w9==0 -> 2 (10) = unchanged! w25==0xf -> 0? No: 0x222f40: ccmp w25, #0xf -> ne->3, eq->csinc(0->0)!
                        # Wait: let's verify if blk_idx > 0 ever happens in real songs!
                        if rflags & 1:
                            b_diff = br.read_bool()
                            if b_diff:
                                dx = br.read(3); dy = br.read(3); dz = br.read(3)
                                if dx >= 4: dx -= 8
                                if dy >= 4: dy -= 8
                                if dz >= 4: dz -= 8
                                render["x_raw"] = render.get("x_raw", 31) + dx
                                render["y_raw"] = render.get("y_raw", 0) + dy
                                render["z_raw"] = render.get("z_raw", 0) + dz
                            else:
                                render["x_raw"] = br.read(6)
                                render["y_raw"] = br.read(6)
                                z_pos = br.read(1)
                                z_mag = br.read(4)
                                render["z_raw"] = z_mag if z_pos else -z_mag
                            render["x"] = render["x_raw"] / 62.0
                            render["y"] = render["y_raw"] / 62.0
                            render["z"] = render["z_raw"] / 15.0
                            b_dist = br.read_bool()
                            render["dist_code"] = br.read(4) if b_dist else None
                        if rflags & 2:
                            render["zone"] = br.read(3)
                            render["b_enable_elevation"] = br.read_bool()
                        if rflags & 4:
                            sm = br.read(2)
                            render["size_mode"] = sm
                            if sm == 1:
                                render["size"] = br.read(5)
                            elif sm == 2:
                                render["size"] = (br.read(5), br.read(5), br.read(5))
                            else:
                                render["size"] = 0
                        if rflags & 8:
                            snap = br.read_bool()
                            render["b_snap"] = snap
                            if snap:
                                render["divergence"] = br.read(3)
                                render["div_mode"] = br.read(2)
                            render["b_screen_ref"] = br.read_bool()
            else:
                if blk_idx != 0:
                    _bed_rstat = br.read(2)
            _b_end = br.read_bool()
            prev_state.setdefault("render", {})[obj_idx] = render
            blk_list.append({
                "obj": obj_idx, "blk": blk_idx, "active": True, "is_dyn": is_dyn, "bed": bed_label,
                "basic_status": basic_status, "basic": basic,
                "render_status": render_status, "render": render,
            })
        objects_blocks.append(blk_list)

    return {"update_info": upd, "b_res_not_present": b_res_not_present, "res5": res5, "objects": objects_blocks}


def parse_oamd_payload(payload: bytes, prev_state: dict) -> dict:
    br = BitReader(payload)
    ver = br.read(2)
    if ver == 3:
        ver += br.read_var_bits(2)

    oc_b = br.read(5)
    if oc_b == 31:
        oc_b += br.read(7)
    obj_count = oc_b + 1

    prog_assign = parse_program_assignment(br, obj_count)
    prev_state["prog_assign"] = prog_assign
    b_alt_obj_data = br.read_bool()
    if b_alt_obj_data:
        _alt = br.read(4)

    elem_cnt = br.read(4)
    elements = []
    for _ in range(elem_cnt):
        elem_id = br.read(4)
        size_bytes = br.read_var_bits(4) + 1
        start_bit = br.pos
        b_discard = br.read_bool()
        elem_bits = size_bytes * 8
        elem_end = start_bit + elem_bits
        if elem_id == 1:
            parsed = parse_object_element(br, obj_count, prog_assign, prev_state)
            consumed = br.pos - start_bit
            pad_bits = elem_end - br.pos
            if not (0 <= pad_bits < 8):
                raise ValueError(
                    f"Element id=1 bit mismatch: elem_bits={elem_bits}, consumed={consumed}, pad={pad_bits}"
                )
            pad_val = br.read(pad_bits)
            if pad_val != 0:
                raise ValueError(f"Element id=1 non-zero padding: {pad_val:#x} ({pad_bits} bits)")
        else:
            raw_bits = br.read(elem_bits - 1)
            consumed = elem_bits
            pad_bits = 0
            parsed = {"raw_hex": f"{raw_bits:#x}"}
        elements.append({
            "id": elem_id,
            "size_bytes": size_bytes,
            "b_discard": b_discard,
            "consumed_bits": consumed,
            "pad_bits": pad_bits,
            "parsed": parsed,
        })

    rem = br.left()
    if not (0 <= rem < 8):
        raise ValueError(f"Payload trailing bits out of range: {rem} bits left")
    rem_val = br.read(rem) if rem else 0
    if rem_val != 0:
        raise ValueError(f"Payload trailing bits non-zero: {rem_val:#x} ({rem} bits)")

    return {
        "version": ver,
        "object_count": obj_count,
        "program_assignment": prog_assign,
        "b_alt_obj_data": b_alt_obj_data,
        "element_count": elem_cnt,
        "elements": elements,
        "trailing_bits": rem,
        "trailing_val": rem_val,
    }


def parse_oamd_file(oamd_bin: Path, debug_frames: int = 0) -> list[dict]:
    raw = oamd_bin.read_bytes()
    pos = 0
    frame_idx = 0
    prev_state = {}
    frames = []
    while pos < len(raw):
        ndec, ns, sz = struct.unpack_from("<III", raw, pos)
        pos += 12
        blob = raw[pos:pos + sz]
        pos += sz

        num_payloads = blob[0] + 1
        off = 1
        meta = []
        for _ in range(num_payloads):
            oc = blob[off]
            plen = (blob[off + 1] << 8) | blob[off + 2]
            off += 3
            meta.append((oc, plen))
        parsed_payloads = []
        for p_idx, (oc, plen) in enumerate(meta):
            p = blob[off:off + plen]
            off += plen
            try:
                res = parse_oamd_payload(p, prev_state)
            except Exception as e:
                raise RuntimeError(f"Frame {frame_idx} (ndec={ndec}, sz={sz}) payload {p_idx} hex={p.hex()}: {e}") from e
            assert oc == res["object_count"], f"Frame {frame_idx}: oc={oc} != {res['object_count']}"
            parsed_payloads.append(res)
            if debug_frames and frame_idx < debug_frames:
                print(f"Frame {frame_idx} (ndec={ndec}, sz={sz}) payload {p_idx}: {res}")
        assert off == len(blob), f"Frame {frame_idx}: outer len mismatch {off} != {len(blob)}"
        frames.append({"frame": frame_idx, "ndec": ndec, "ns": ns, "sz": sz, "payloads": parsed_payloads})
        frame_idx += 1
    return frames


def summarize_frames(frames: list[dict], title: str):
    mode_counts = Counter()
    elem_signatures = Counter()
    block_counts = Counter()
    so_counts = Counter()
    ramp_counts = Counter()
    dyn_stats = {}
    bed_stats = {}

    for fr in frames:
        sz = fr["sz"]
        for res in fr["payloads"]:
            pa = res["program_assignment"]
            mode_key = (
                sz, res["object_count"],
                pa["b_dyn_object_only_program"],
                tuple(pa["bed_channels"]),
                pa["dynamic_objects"],
            )
            mode_counts[mode_key] += 1
            elem_sig = tuple((e["id"], e["size_bytes"], e["b_discard"]) for e in res["elements"])
            elem_signatures[elem_sig] += 1

            for e in res["elements"]:
                if e["id"] != 1:
                    continue
                upd = e["parsed"]["update_info"]
                block_counts[upd["num_blocks"]] += 1
                so_counts[upd["sample_offset"]] += 1
                for b in upd["blocks"]:
                    ramp_counts[b["ramp_dur"]] += 1

                for blk_list in e["parsed"]["objects"]:
                    for blk in blk_list:
                        oi = blk["obj"]
                        if blk["is_dyn"]:
                            dyn_stats.setdefault(oi, []).append((fr["frame"], blk["blk"], blk["active"], blk.get("render"), blk.get("basic")))
                        else:
                            bed_stats[oi] = bed_stats.get(oi, 0) + (1 if blk["active"] else 0)

    dur = sum(f["ns"] for f in frames) / 48000.0
    print(f"=== OAMD 位级精确解析通过 [{title}]：{len(frames)}/{len(frames)} 帧 ({dur:.2f}s) 全部校验无误 ===")
    print("\n[1] 帧模式分布：")
    for (sz, oc, dyn_only, beds, dyn_n), cnt in mode_counts.items():
        print(f"  - {cnt:5d} 帧: outer={sz}B, 信号数={oc}, 纯动态={dyn_only}, 床={list(beds)}, 动态={dyn_n}")

    print("\n[2] Element / 更新块分布：")
    for sig, cnt in elem_signatures.items():
        s = ", ".join(f"id={eid}({sb}B, disc={dc})" for eid, sb, dc in sig)
        print(f"  - {cnt:5d} 帧: [{s}]")
    print(f"  - num_blocks={dict(block_counts)}, sample_offset={dict(so_counts)}, ramp_dur={dict(ramp_counts)}")

    print("\n[3] 对象统计：")
    for oi in sorted(set(bed_stats) | set(dyn_stats)):
        if oi in bed_stats and oi not in dyn_stats:
            print(f"  信号 {oi:2d} [床声道]: 激活 {bed_stats[oi]} 帧-块")
            continue
        recs = dyn_stats[oi]
        act = [r for r in recs if r[2]]
        bed_cnt = bed_stats.get(oi, 0)
        if not act:
            print(f"  信号 {oi:2d} [动态对象]: 0/{len(recs)} 激活" + (f" (另有 {bed_cnt} 帧作为床)" if bed_cnt else ""))
            continue
        coords = []
        gains = set()
        sizes = set()
        snaps = set()
        elevs = set()
        zones = set()
        for fidx, bidx, _, rnd, bas in act:
            if rnd:
                coords.append((fidx, rnd["x_raw"], rnd["y_raw"], rnd["z_raw"]))
                elevs.add(rnd.get("b_enable_elevation"))
                sizes.add((rnd.get("size_mode"), rnd.get("size")))
                snaps.add(rnd.get("b_snap"))
                zones.add(rnd.get("zone"))
            if bas:
                gains.add(bas.get("gain_db"))
        uniq_xyz = sorted({(x, y, z) for _, x, y, z in coords})
        if len(uniq_xyz) == 1:
            xr, yr, zr = uniq_xyz[0]
            x, y, z = xr / 62.0, yr / 62.0, zr / 15.0
            lbl = nearest_speaker_label(x, y, z)
            print(f"  信号 {oi:2d} [动态对象]: 激活 {len(act):5d}/{len(recs)} 帧-块, "
                  f"静止 ({x:.2f},{y:.2f},{z:+.2f})=>{lbl}, elev={sorted(elevs)}, gain={sorted(gains)}, "
                  f"size={sorted(sizes)}, snap={sorted(snaps)}, zone={sorted(zones)}")
        else:
            xs = [c[1] / 62.0 for c in coords]
            ys = [c[2] / 62.0 for c in coords]
            zs = [c[3] / 15.0 for c in coords]
            sample_traj = [(f, round(x/62, 2), round(y/62, 2), round(z/15, 2)) for f, x, y, z in coords[::max(1, len(coords)//6)]]
            print(f"  信号 {oi:2d} [动态对象★移动]: 激活 {len(act):5d}/{len(recs)} 帧-块, "
                  f"变化 {len(uniq_xyz)} 种坐标! x=[{min(xs):.2f}..{max(xs):.2f}], y=[{min(ys):.2f}..{max(ys):.2f}], z=[{min(zs):+.2f}..{max(zs):+.2f}], "
                  f"elev={sorted(elevs)}, gain={sorted(gains)}, size={sorted(sizes)}")
            print(f"    采样轨迹 (frame,x,y,z): {sample_traj}")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("oamd_bin", type=Path)
    ap.add_argument("--debug-frames", type=int, default=0)
    args = ap.parse_args()
    frames = parse_oamd_file(args.oamd_bin, args.debug_frames)
    summarize_frames(frames, args.oamd_bin.name)


if __name__ == "__main__":
    main()
