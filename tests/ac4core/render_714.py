#!/usr/bin/env python3
"""
离线 OAMD -> 7.1.4 (12 声道, dwChannelMask=0x2d63f) 恒功率摆位渲染器原型（纯 Python 标准库实现）。
将 ac4core 输出的多路对象 PCM WAV + oamd.bin 渲染为标准 Android 7.1.4 声道布局：
  0:FL, 1:FR, 2:FC, 3:LFE, 4:BL, 5:BR, 6:SL, 7:SR, 8:TFL, 9:TFR, 10:TBL, 11:TBR
"""
import argparse
import array
import math
import struct
import time
from pathlib import Path

from parse_oamd import parse_oamd_file

CH_NAMES_714 = ["FL", "FR", "FC", "LFE", "BL", "BR", "SL", "SR", "TFL", "TFR", "TBL", "TBR"]
IDX_FL, IDX_FR, IDX_FC, IDX_LFE, IDX_BL, IDX_BR, IDX_SL, IDX_SR, IDX_TFL, IDX_TFR, IDX_TBL, IDX_TBR = range(12)
MASK_714 = 0x2D63F

HALF_PI = math.pi * 0.5
INV_SQRT2 = 1.0 / math.sqrt(2.0)

BED_MAP_714 = {
    "L": [(IDX_FL, 1.0)],
    "R": [(IDX_FR, 1.0)],
    "C": [(IDX_FC, 1.0)],
    "LFE": [(IDX_LFE, 1.0)],
    "Lfe2": [(IDX_LFE, 1.0)],
    "Ls": [(IDX_SL, 1.0)],
    "Rs": [(IDX_SR, 1.0)],
    "Lrs": [(IDX_BL, 1.0)],
    "Rrs": [(IDX_BR, 1.0)],
    "Ltf": [(IDX_TFL, 1.0)],
    "Rtf": [(IDX_TFR, 1.0)],
    "Ltr": [(IDX_TBL, 1.0)],
    "Rtr": [(IDX_TBR, 1.0)],
    "Ltm": [(IDX_TFL, INV_SQRT2), (IDX_TBL, INV_SQRT2)],
    "Rtm": [(IDX_TFR, INV_SQRT2), (IDX_TBR, INV_SQRT2)],
}


def clamp(v: float, lo: float, hi: float) -> float:
    return lo if v < lo else (hi if v > hi else v)


def pan_point_714(x: float, y: float, z: float, elev_en: bool) -> list[float]:
    """
    Dolby 房间盒模型恒功率 7.1.4 摆位：
      x ∈ [0, 1] (0=左, 0.5=中, 1=右)
      y ∈ [0, 1] (0=前, 0.5=侧/中, 1=后)
      z ∈ [-1, 1] (0=听音层, +1=顶层)
    满足 sum(g^2) == 1.0。
    """
    g = [0.0] * 12
    x = clamp(x, 0.0, 1.0)
    y = clamp(y, 0.0, 1.0)
    z_eff = clamp(z, 0.0, 1.0) if elev_en else 0.0

    g_ear = math.cos(z_eff * HALF_PI)
    g_top = math.sin(z_eff * HALF_PI)

    if g_top > 1e-9:
        t_y = clamp((y - 0.25) / 0.5, 0.0, 1.0)
        g_l = math.cos(x * HALF_PI)
        g_r = math.sin(x * HALF_PI)
        g_tf = math.cos(t_y * HALF_PI)
        g_tb = math.sin(t_y * HALF_PI)
        g[IDX_TFL] = g_top * g_l * g_tf
        g[IDX_TFR] = g_top * g_r * g_tf
        g[IDX_TBL] = g_top * g_l * g_tb
        g[IDX_TBR] = g_top * g_r * g_tb

    if g_ear > 1e-9:
        if y <= 0.5:
            u = y * 2.0
            w_f = math.cos(u * HALF_PI)
            w_s = math.sin(u * HALF_PI)
            w_b = 0.0
        else:
            u = (y - 0.5) * 2.0
            w_f = 0.0
            w_s = math.cos(u * HALF_PI)
            w_b = math.sin(u * HALF_PI)

        if w_f > 1e-9:
            if x <= 0.5:
                a = x * 2.0 * HALF_PI
                g[IDX_FL] = g_ear * w_f * math.cos(a)
                g[IDX_FC] = g_ear * w_f * math.sin(a)
            else:
                a = (x - 0.5) * 2.0 * HALF_PI
                g[IDX_FC] = g_ear * w_f * math.cos(a)
                g[IDX_FR] = g_ear * w_f * math.sin(a)

        if w_s > 1e-9:
            g[IDX_SL] = g_ear * w_s * math.cos(x * HALF_PI)
            g[IDX_SR] = g_ear * w_s * math.sin(x * HALF_PI)

        if w_b > 1e-9:
            g[IDX_BL] = g_ear * w_b * math.cos(x * HALF_PI)
            g[IDX_BR] = g_ear * w_b * math.sin(x * HALF_PI)

    return g


def pan_object_714(x: float, y: float, z: float, elev_en: bool, size_mode: int, size_val) -> list[float]:
    if size_mode == 0 or not size_val:
        return pan_point_714(x, y, z, elev_en)

    if size_mode == 1:
        s = clamp(size_val / 31.0, 0.0, 1.0)
        sx = sy = sz = s * 0.5
    else:
        sx = clamp(size_val[0] / 31.0, 0.0, 1.0) * 0.5
        sy = clamp(size_val[1] / 31.0, 0.0, 1.0) * 0.5
        sz = clamp(size_val[2] / 31.0, 0.0, 1.0) * 0.5

    samples = [
        (x, y, z),
        (x - sx, y, z), (x + sx, y, z),
        (x, y - sy, z), (x, y + sy, z),
    ]
    if elev_en and sz > 0:
        samples.extend([(x, y, z - sz), (x, y, z + sz)])
    p = [0.0] * 12
    for px, py, pz in samples:
        gp = pan_point_714(px, py, pz, elev_en)
        for i in range(12):
            p[i] += gp[i] * gp[i]
    n = float(len(samples))
    return [math.sqrt(v / n) for v in p]


def compute_object_gains(blk: dict) -> list[float]:
    g = [0.0] * 12
    if not blk.get("active"):
        return g

    gain_db = blk.get("basic", {}).get("gain_db", 0.0)
    if math.isinf(gain_db) and gain_db < 0:
        return g
    lin = 10.0 ** (gain_db / 20.0)

    if not blk.get("is_dyn"):
        bed = blk.get("bed")
        for ch_idx, w in BED_MAP_714.get(bed, []):
            g[ch_idx] += w * lin
        return g

    rnd = blk.get("render")
    if not rnd:
        return g
    vec = pan_object_714(
        rnd["x"], rnd["y"], rnd["z"],
        bool(rnd.get("b_enable_elevation", True)),
        rnd.get("size_mode", 0),
        rnd.get("size", 0),
    )
    return [v * lin for v in vec]


def read_wav(path: Path) -> tuple[int, int, array.array]:
    raw = path.read_bytes()
    if raw[:4] != b"RIFF" or raw[8:12] != b"WAVE":
        raise ValueError(f"不是有效 WAV: {path}")
    pos = 12
    nch = sr = bps = 0
    pcm = b""
    while pos + 8 <= len(raw):
        cid = raw[pos:pos + 4]
        csz = struct.unpack_from("<I", raw, pos + 4)[0]
        body = raw[pos + 8:pos + 8 + csz]
        if cid == b"fmt ":
            fmt_tag, nch, sr, _br, _ba, bps = struct.unpack_from("<HHIIHH", body, 0)
            if fmt_tag not in (1, 0xFFFE) or bps != 16:
                raise ValueError(f"仅支持 16-bit PCM WAV (tag={fmt_tag:#x}, bps={bps})")
        elif cid == b"data":
            pcm = body
            break
        pos += 8 + csz + (csz & 1)
    arr = array.array("h")
    arr.frombytes(pcm)
    return sr, nch, arr


def write_wav_714(path: Path, sr: int, out_i16: array.array):
    pcm_bytes = out_i16.tobytes()
    data_sz = len(pcm_bytes)
    nch = 12
    pcm_guid = bytes.fromhex("0100000000001000800000aa00389b71")
    hdr = bytearray(68)
    hdr[0:4] = b"RIFF"
    struct.pack_into("<I", hdr, 4, 60 + data_sz)
    hdr[8:16] = b"WAVEfmt "
    struct.pack_into("<IHHIIHHHHI", hdr, 16, 40, 0xFFFE, nch, sr, sr * nch * 2, nch * 2, 16, 22, 16, MASK_714)
    hdr[44:60] = pcm_guid
    hdr[60:64] = b"data"
    struct.pack_into("<I", hdr, 64, data_sz)
    with path.open("wb") as f:
        f.write(hdr)
        f.write(pcm_bytes)


def report_levels_i16(label: str, pcm_i16: array.array, nch: int, names: list[str], total_samples: int):
    sum_sq = [0.0] * nch
    peak = [0] * nch
    n = min(total_samples, len(pcm_i16) // nch)
    for c in range(nch):
        col = pcm_i16[c:n * nch:nch]
        s = 0.0
        pk = 0
        for v in col:
            av = -v if v < 0 else v
            if av > pk:
                pk = av
            s += v * v
        sum_sq[c] = s
        peak[c] = pk

    print(f"\n[{label}] 声道电平 (dBFS 均值 / 峰值)：")
    parts = []
    max_pk = 0
    total_power = 0.0
    for c, name in enumerate(names):
        rms = math.sqrt(sum_sq[c] / max(1, n)) / 32768.0
        pkf = peak[c] / 32768.0
        max_pk = max(max_pk, peak[c])
        total_power += sum_sq[c] / max(1, n) / (32768.0 * 32768.0)
        r_s = "静音" if rms <= 1e-6 else f"{20 * math.log10(rms):+.1f}"
        p_s = "静音" if pkf <= 1e-6 else f"{20 * math.log10(pkf):+.1f}"
        parts.append(f"{name}:{r_s}/{p_s}")
    print("  " + "  ".join(parts))
    max_f = max_pk / 32768.0
    print(f"  全通道最大峰值 = {max_pk}/32768 ({'-inf' if max_f <= 1e-9 else f'{20*math.log10(max_f):+.2f}'} dBFS)")
    return total_power, max_pk


def render_714(wav_in: Path, oamd_in: Path, wav_out: Path, ref51: Path | None = None):
    sr, in_ch, pcm_in = read_wav(wav_in)
    frames = parse_oamd_file(oamd_in)
    total_samples = len(pcm_in) // in_ch
    expected_samples = sum(f["ns"] for f in frames)
    if expected_samples != total_samples:
        print(f"注意：WAV 采样点数 {total_samples} 与 OAMD 帧总和 {expected_samples} 不一致，按较小值截断")
        total_samples = min(total_samples, expected_samples)

    out_i16 = array.array("h", [0]) * (total_samples * 12)
    prev_gains = [[0.0] * 12 for _ in range(in_ch)]
    prev_mode = None
    clip_count = 0

    t0 = time.perf_counter()
    cursor = 0
    inv32768 = 1.0 / 32768.0

    for fr in frames:
        ns = fr["ns"]
        if cursor >= total_samples:
            break
        if cursor + ns > total_samples:
            ns = total_samples - cursor

        pl = fr["payloads"][0]
        oc = min(pl["object_count"], in_ch)
        pa = pl["program_assignment"]
        mode_sig = (oc, pa["b_dyn_object_only_program"], tuple(pa["bed_channels"]))

        elem1 = next((e["parsed"] for e in pl["elements"] if e["id"] == 1), None)
        mode_changed = prev_mode is not None and mode_sig != prev_mode
        prev_mode = mode_sig

        if elem1 is None:
            upd_blocks = [(0, ns, 0, prev_gains)]
        else:
            upd = elem1["update_info"]
            n_blk = upd["num_blocks"]
            so = upd["sample_offset"]
            blk_starts = [so if b == 0 else min(ns, so + upd["blocks"][b]["block_offset_factor"] * 32) for b in range(n_blk)]
            upd_blocks = []
            if so > 0 and not mode_changed:
                upd_blocks.append((0, min(so, ns), 0, prev_gains))
            for b_idx in range(n_blk):
                st = blk_starts[b_idx] if (b_idx > 0 or not mode_changed) else 0
                ed = blk_starts[b_idx + 1] if (b_idx + 1 < n_blk) else ns
                if ed > st:
                    tg = [[0.0] * 12 for _ in range(in_ch)]
                    for oi in range(oc):
                        tg[oi] = compute_object_gains(elem1["objects"][oi][b_idx])
                    upd_blocks.append((st, ed, upd["blocks"][b_idx]["ramp_dur"], tg))

        for seg_idx, (st, ed, ramp_dur, target_gains) in enumerate(upd_blocks):
            if mode_changed and seg_idx == 0:
                for oi in range(oc):
                    prev_gains[oi] = target_gains[oi][:]

            # 仅收集当前段有非零增益的 (对象索引, 12 声道增益向量)
            active_objs = []
            need_ramp = False
            for oi in range(oc):
                pg = prev_gains[oi]
                tg = target_gains[oi]
                if any(abs(pg[k]) > 1e-7 or abs(tg[k]) > 1e-7 for k in range(12)):
                    diff = any(abs(pg[k] - tg[k]) > 1e-7 for k in range(12))
                    if diff and ramp_dur > 0:
                        need_ramp = True
                    active_objs.append((oi, pg, tg))

            if not need_ramp or ramp_dur <= 0:
                # 构建静态稀疏路由表: [(in_ch, out_ch, gain)]
                routes = []
                for oi, _pg, tg in active_objs:
                    for k in range(12):
                        if abs(tg[k]) > 1e-7:
                            routes.append((oi, k, tg[k]))
                for s in range(cursor + st, cursor + ed):
                    in_base = s * in_ch
                    out_base = s * 12
                    acc0 = acc1 = acc2 = acc3 = acc4 = acc5 = acc6 = acc7 = acc8 = acc9 = acc10 = acc11 = 0.0
                    acc = [0.0] * 12
                    for oi, k, g in routes:
                        acc[k] += pcm_in[in_base + oi] * g
                    for k in range(12):
                        v = int(round(acc[k]))
                        if v > 32767:
                            v = 32767
                            clip_count += 1
                        elif v < -32768:
                            v = -32768
                            clip_count += 1
                        out_i16[out_base + k] = v
            else:
                inv_ramp = 1.0 / float(ramp_dur)
                for idx_in_seg, s in enumerate(range(cursor + st, cursor + ed)):
                    alpha = min(1.0, (idx_in_seg + 1) * inv_ramp)
                    one_m = 1.0 - alpha
                    in_base = s * in_ch
                    out_base = s * 12
                    acc = [0.0] * 12
                    for oi, pg, tg in active_objs:
                        xv = pcm_in[in_base + oi]
                        if xv:
                            for k in range(12):
                                g = pg[k] * one_m + tg[k] * alpha
                                if g:
                                    acc[k] += xv * g
                    for k in range(12):
                        v = int(round(acc[k]))
                        if v > 32767:
                            v = 32767
                            clip_count += 1
                        elif v < -32768:
                            v = -32768
                            clip_count += 1
                        out_i16[out_base + k] = v

            for oi in range(oc):
                prev_gains[oi] = target_gains[oi][:]

        cursor += ns

    dt = time.perf_counter() - t0
    dur = total_samples / float(sr)
    print(f"渲染完成：{wav_in.name} ({total_samples} 样本, {dur:.2f}s) -> {wav_out.name}，Python 耗时 {dt*1000:.1f} ms ({dur/dt:.1f}x 实时), 削波={clip_count}")

    p714, _ = report_levels_i16("7.1.4 渲染输出", out_i16, 12, CH_NAMES_714, total_samples)
    write_wav_714(wav_out, sr, out_i16)

    if ref51 is not None and ref51.exists():
        _sr5, ch5, pcm51 = read_wav(ref51)
        m = min(len(pcm51) // ch5, total_samples)
        p51, _ = report_levels_i16("Dolby 核心 5.1 参考", pcm51, ch5, ["FL", "FR", "FC", "LFE", "SL", "SR"], m)
        diff_db = 10.0 * math.log10((p714 + 1e-18) / (p51 + 1e-18))
        print(f"\n[能量对比] 7.1.4 总功率 vs Dolby 5.1 总功率差：{diff_db:+.2f} dB")


def run_self_test():
    pts = [
        (0.0, 0.0, 0.0, True),
        (0.5, 0.0, 0.0, True),
        (1.0, 0.0, 0.0, True),
        (0.0, 0.5, 0.0, True),
        (1.0, 0.5, 0.0, True),
        (0.0, 1.0, 0.0, True),
        (1.0, 1.0, 0.0, True),
        (0.0, 0.5, 1.0, True),
        (1.0, 0.5, 1.0, True),
        (0.37, 0.61, 0.43, True),
        (0.72, 0.18, -0.5, True),
        (0.25, 0.75, 0.8, False),
    ]
    for x, y, z, el in pts:
        g = pan_object_714(x, y, z, el, 0, 0)
        p = sum(v * v for v in g)
        assert abs(p - 1.0) < 1e-9, f"Power invariant failed at ({x},{y},{z},{el}): {p}"
        g_sp = pan_object_714(x, y, z, el, 1, 12)
        p_sp = sum(v * v for v in g_sp)
        assert abs(p_sp - 1.0) < 1e-9, f"Spread power invariant failed: {p_sp}"
    print("self-test OK: 恒功率摆位全部通过 sum(g^2)==1.0 校验")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--self-test", action="store_true")
    ap.add_argument("--wav", type=Path)
    ap.add_argument("--oamd", type=Path)
    ap.add_argument("--out", type=Path)
    ap.add_argument("--ref51", type=Path, default=None)
    args = ap.parse_args()
    if args.self_test:
        run_self_test()
        return
    if not (args.wav and args.oamd and args.out):
        ap.error("需要 --wav --oamd --out，或使用 --self-test")
    render_714(args.wav, args.oamd, args.out, args.ref51)


if __name__ == "__main__":
    main()
