#!/usr/bin/env python3
"""
Spatial test of the DoIt Chirp codec, as-is.

Codec ported formula-for-formula from work/Chirp.java
(sha256 a16d8312...): N=256, c[n]=exp(i*pi*n^2/N),
encode(m)=exp(2pi*i*m*n/N)*c, decode=argmax|FFT(y*conj(c))|,
carrier shift 0.317 cycles/sample, OFDM grid 6x48.
No Java runtime in this VM, so the port is first validated on all
256 symbols x 3 paths before any spatial result is trusted.

Spatial channel (labelled model, not a radio measurement):
  Pt=14 dBm, Gt=Gr=0 dBi, BW=125 kHz, NF=6 dB
  noise floor = -174 + 10log10(BW) + NF = -117.0 dBm
  sample SNR  = Pr - noise floor   (signal power 1/sample in codec)
  LOS:  Friis FSPL + deterministic two-ray ground reflection
        h = 1 + Gamma*(d_dir/d_ref)*exp(-j2pi*fc*(d_ref-d_dir)/c),
        Gamma=-0.7, applied as complex gain on the waveform.
  Urban: log-distance PL = FSPL(100m) + 10*n*log10(d/100m), n=3.2,
        + lognormal shadowing (sigma=8 dB) per packet,
        + building-crossing loss on the map (12 dB/building).
  Fading: Rician K=6 dB (urban) per packet, mean power 1.
  Doppler: CFO = (v/lambda) / (Fs/N) bins, Fs=BW, bin=488.3 Hz;
        plain decode vs decodeCfo-equivalent search (-8..8)/16.
Every success number below is an actual waveform decode trial,
except the map, which paints the SNR field through the measured
SNR->success curve (stated on the figure).
"""
import json, math
import numpy as np

rng = np.random.default_rng(20261224)
N = 256
n = np.arange(N)
C = np.exp(1j * np.pi * n**2 / N)                 # chirp c[n]
SYMS = np.exp(2j * np.pi * np.outer(np.arange(256), n) / N) * C  # encode(m)

def decode_batch(y):
    """Chirp.decode on rows: argmax |FFT(y*conj(c))|."""
    return np.argmax(np.abs(np.fft.fft(y * np.conj(C), axis=1)), axis=1)

def shift_batch(y, df):
    return y * np.exp(2j * np.pi * df * n)

def grid_decode_batch(y):
    d = y * np.conj(C)
    pad = np.zeros((y.shape[0], 288), complex); pad[:, :N] = d
    rows = pad.reshape(-1, 6, 48)
    rec = np.fft.fft(np.fft.ifft(rows, axis=2) * np.sqrt(48), axis=2) / np.sqrt(48)
    rec = rec.reshape(-1, 288)[:, :N]
    return np.argmax(np.abs(np.fft.fft(rec, axis=1)), axis=1)

def decode_cfo_batch(y):
    best_sym, best_margin = None, None
    for step in range(-8, 9):
        yy = shift_batch(y, -(step / 16.0) / N)
        pw = np.abs(np.fft.fft(yy * np.conj(C), axis=1)) ** 2
        srt = np.sort(pw, axis=1)
        margin = 10 * np.log10(np.maximum(srt[:, -1] / np.maximum(srt[:, -2], 1e-30), 1e-12))
        sym = np.argmax(pw, axis=1)
        if best_sym is None:
            best_sym, best_margin = sym, margin
        else:
            take = margin > best_margin
            best_sym = np.where(take, sym, best_sym)
            best_margin = np.where(take, margin, best_margin)
    return best_sym

# ---------- 0) port validation: all 256 x 3 paths, noiseless ----------
allm = np.arange(256)
val = {
    "plain": int(np.sum(decode_batch(SYMS) == allm)),
    "carrier": int(np.sum(decode_batch(shift_batch(shift_batch(SYMS, 0.317), -0.317)) == allm)),
    "grid": int(np.sum(grid_decode_batch(SYMS) == allm)),
}
assert val == {"plain": 256, "carrier": 256, "grid": 256}, val
print("port validation:", val)

# ---------- channel helpers ----------
C0 = 299_792_458.0
PT, BW, NF = 14.0, 125_000.0, 6.0
NOISE_DBM = -174 + 10 * math.log10(BW) + NF        # -117.03
def fspl_db(d_m, fc):
    return 20 * math.log10(4 * math.pi * max(d_m, 1.0) * fc / C0)
def urban_pl_db(d_m, fc, expo=3.2):
    d = max(d_m, 100.0)
    return fspl_db(100.0, fc) + 10 * expo * math.log10(d / 100.0)
def two_ray_gain(d_m, h_tx, h_rx, fc, gamma=-0.7):
    d_dir = math.hypot(d_m, h_tx - h_rx)
    d_ref = math.hypot(d_m, h_tx + h_rx)
    return 1 + gamma * (d_dir / d_ref) * np.exp(-2j * np.pi * fc * (d_ref - d_dir) / C0)

def trial(snr_db, trials=2000, gain=1.0, cfo_bins=0.0, rician_k_db=None,
          shadow_sigma=0.0, packet_bytes=48):
    """Actual waveform trials at a given mean sample-SNR.
    gain: complex spatial gain (two-ray). Shadowing/fading drawn
    per packet, held across its bytes; returns symbol & packet rates."""
    pkts = max(1, trials // packet_bytes)
    total = pkts * packet_bytes
    m = rng.integers(0, 256, total)
    y = SYMS[m].copy()
    # per-packet spatial amplitude (shadowing + Rician), mean power ~1
    amp = np.ones(pkts)
    if shadow_sigma > 0:
        amp *= 10 ** (rng.normal(0, shadow_sigma, pkts) / 20)
    if rician_k_db is not None:
        K = 10 ** (rician_k_db / 10)
        h = (math.sqrt(K / (K + 1)) +
             (rng.normal(size=pkts) + 1j * rng.normal(size=pkts)) / math.sqrt(2 * (K + 1)))
        amp = amp * np.abs(h)
    a = np.repeat(amp, packet_bytes)
    y = y * (gain * a)[:, None]
    if cfo_bins:
        y = shift_batch(y, cfo_bins / N)
    # Noise is set by the direct-path SNR: snr_db is defined before
    # the spatial gain, so a two-ray null really does lower the
    # realised SNR (var must NOT be scaled by |gain|^2).
    var = 10 ** (-snr_db / 10)
    y = y + (rng.normal(size=y.shape) + 1j * rng.normal(size=y.shape)) * math.sqrt(var / 2)
    dec = decode_batch(y)
    ok = (dec == m).reshape(pkts, packet_bytes)
    return float(ok.mean()), float(ok.all(axis=1).mean()), pkts

def snr_at(pr_dbm):
    return pr_dbm - NOISE_DBM

results = {"port_validation": val, "noise_floor_dbm": round(NOISE_DBM, 2),
           "pt_dbm": PT, "bw_hz": BW}

# ---------- 1) measured SNR -> success curve (for the map) ----------
curve = []
for snr in range(-20, 6, 2):
    s, p, _ = trial(float(snr), trials=4800)
    curve.append({"snr_db": snr, "symbol": round(s, 4), "packet48": round(p, 4)})
    print(f"curve SNR {snr:+d} dB symbol={s:.4f} packet48={p:.4f}")
results["snr_curve"] = curve
curve_snr = np.array([c["snr_db"] for c in curve], float)
curve_pkt = np.array([c["packet48"] for c in curve], float)

# ---------- 2) distance sweep in space: LOS two-ray vs urban ----------
dists_km = [0.1, 0.3, 1, 2, 3, 5, 7, 10, 15, 20, 30]
sweep = []
for fc, tag in [(920e6, "920MHz"), (2.4e9, "2.4GHz")]:
    for dkm in dists_km:
        d = dkm * 1000
        # LOS, watch 1.5 m <-> relay 30 m, two-ray ground reflection
        pr_los = PT - fspl_db(d, fc)
        g = two_ray_gain(d, 30.0, 1.5, fc)
        s_los, p_los, _ = trial(snr_at(pr_los), trials=4800, gain=g)
        # Urban street level both ends, shadowing + Rician
        pr_urb = PT - urban_pl_db(d, fc)
        s_urb, p_urb, _ = trial(snr_at(pr_urb), trials=4800,
                                rician_k_db=6, shadow_sigma=8)
        row = {"fc": tag, "d_km": dkm,
               "los_pr_dbm": round(pr_los, 1), "los_two_ray_db": round(20*math.log10(abs(g)), 2),
               "los_symbol": round(s_los, 4), "los_packet48": round(p_los, 4),
               "urban_pr_dbm": round(pr_urb, 1), "urban_snr_db": round(snr_at(pr_urb), 1),
               "urban_symbol": round(s_urb, 4), "urban_packet48": round(p_urb, 4)}
        sweep.append(row)
        print(tag, f"{dkm:>5}km LOS pkt={p_los:.3f} (2ray {row['los_two_ray_db']:+.1f}dB) "
                   f"urban SNR={row['urban_snr_db']:+.1f} pkt={p_urb:.3f}")
results["distance_sweep"] = sweep

# repetition rescue at the urban edge (actual trials, r copies, any lands)
rep = []
for dkm in [10, 15, 20]:
    pr = PT - urban_pl_db(dkm * 1000, 920e6)
    rates = []
    for r in [1, 3, 5]:
        # r independent packet attempts (fresh shadow/fading/noise each)
        ps = [trial(snr_at(pr), trials=4800, rician_k_db=6, shadow_sigma=8)[1]
              for _ in range(r)]
        # combine per-attempt packet rates as independent attempts:
        # measured again jointly below for honesty
        rates.append(ps)
    # joint measurement: simulate r attempts and count any-success
    joint = {}
    for r in [1, 3, 5]:
        pkts = 300
        any_ok = np.zeros(pkts, bool)
        for _ in range(r):
            m = rng.integers(0, 256, pkts * 48)
            y = SYMS[m].copy()
            amp = 10 ** (rng.normal(0, 8, pkts) / 20)
            K = 10 ** 0.6
            h = (math.sqrt(K/(K+1)) + (rng.normal(size=pkts)+1j*rng.normal(size=pkts))/math.sqrt(2*(K+1)))
            a = np.repeat(amp * np.abs(h), 48)
            y = y * a[:, None]
            var = 10 ** (-snr_at(pr) / 10)
            y = y + (rng.normal(size=y.shape)+1j*rng.normal(size=y.shape))*math.sqrt(var/2)
            ok = (decode_batch(y) == m).reshape(pkts, 48).all(axis=1)
            any_ok |= ok
        joint[f"r{r}"] = round(float(any_ok.mean()), 4)
    rep.append({"d_km": dkm, "urban_snr_db": round(snr_at(pr), 1), **joint})
    print("repetition urban", dkm, "km", joint)
results["repetition_urban_920"] = rep

# ---------- 3) height scan: two-ray nulls in space ----------
heights = []
for d_m, h_tx in [(500, 30.0), (2000, 30.0), (2000, 1.5)]:
    hs = np.linspace(0.3, 30, 200)
    gains_db = np.array([20*math.log10(abs(two_ray_gain(d_m, h_tx, h, 920e6))) for h in hs])
    heights.append({"d_m": d_m, "h_tx_m": h_tx,
                    "gain_min_db": round(float(gains_db.min()), 2),
                    "gain_max_db": round(float(gains_db.max()), 2),
                    "h_at_min_m": round(float(hs[np.argmin(gains_db)]), 2),
                    "frac_below_minus10db": round(float((gains_db < -10).mean()), 3)})
    print("height scan", heights[-1])
results["height_scan_920"] = heights
# actual decode at a null vs a peak at the urban edge (d=8km,
# relay 30m): base urban SNR there is near threshold, so the
# spatial interference pattern actually decides the packet.
hs = np.linspace(0.3, 30, 2000)
g_db = np.array([20*math.log10(abs(two_ray_gain(8000, 30.0, h, 920e6))) for h in hs])
h_null, h_peak = float(hs[np.argmin(g_db)]), float(hs[np.argmax(g_db)])
null_test = {}
for tag, h in [("null", h_null), ("peak", h_peak), ("watch_1.5m", 1.5)]:
    g = two_ray_gain(8000, 30.0, h, 920e6)
    pr = PT - urban_pl_db(8000, 920e6)
    s, p, _ = trial(snr_at(pr), trials=4800, gain=g)
    null_test[tag] = {"h_rx_m": round(h, 2), "two_ray_db": round(20*math.log10(abs(g)), 2),
                      "symbol": round(s, 4), "packet48": round(p, 4)}
    print("null/peak", tag, null_test[tag])
results["null_vs_peak_8km_urban_base"] = null_test

# ---------- 4) Doppler in space: moving receiver ----------
dop = []
for fc, tag in [(920e6, "920MHz"), (2.4e9, "2.4GHz")]:
    for v in [1.4, 10, 30]:   # walk, bike/car slow, car fast (m/s)
        fd = v * fc / C0
        bins = fd / (BW / N)
        # SNR near threshold so CFO effect is visible: urban 15 km @920 ref
        snr = -10.0
        trials = 4800
        m = rng.integers(0, 256, trials)
        y = shift_batch(SYMS[m], bins / N)
        var = 10 ** (-snr / 10)
        y = y + (rng.normal(size=y.shape)+1j*rng.normal(size=y.shape))*math.sqrt(var/2)
        plain = float((decode_batch(y) == m).mean())
        cfo = float((decode_cfo_batch(y) == m).mean())
        dop.append({"fc": tag, "v_ms": v, "fd_hz": round(fd, 1),
                    "cfo_bins": round(bins, 3), "snr_db": snr,
                    "plain_symbol": round(plain, 4), "decodeCfo_symbol": round(cfo, 4)})
        print("doppler", dop[-1])
results["doppler"] = dop

# ---------- 5) spatial map: 4x4 km city, buildings, TX centre ----------
# Buildings: random blocks; ray from TX crosses -> 12 dB each (cap 48).
brng = np.random.default_rng(7)
buildings = []
for _ in range(90):
    cx, cy = brng.uniform(-1900, 1900, 2)
    if math.hypot(cx, cy) < 150: continue
    w, h = brng.uniform(60, 220, 2)
    buildings.append((cx - w/2, cy - h/2, cx + w/2, cy + h/2))
def crossings(x, y):
    # sample the ray TX(0,0)->(x,y)
    cnt = 0
    for (x0, y0, x1, y1) in buildings:
        # segment-AABB via slab test
        tmin, tmax = 0.0, 1.0
        ok = True
        for p, q0, q1 in [(x, x0, x1), (y, y0, y1)]:
            if abs(p) < 1e-9:
                if not (q0 <= 0 <= q1): ok = False; break
            else:
                ta, tb = q0 / p, q1 / p
                if ta > tb: ta, tb = tb, ta
                tmin, tmax = max(tmin, ta), min(tmax, tb)
                if tmin > tmax: ok = False; break
        if ok and tmax > 0.02: cnt += 1
    return cnt

grid = 81
xs = np.linspace(-2000, 2000, grid)
snr_map = np.zeros((grid, grid)); cross_map = np.zeros((grid, grid), int)
for i, y in enumerate(xs):
    for j, x in enumerate(xs):
        d = max(math.hypot(x, y), 30.0)
        cr = crossings(x, y)
        cross_map[i, j] = cr
        pl = urban_pl_db(d, 920e6) + min(12 * cr, 48)
        snr_map[i, j] = snr_at(PT - pl)
pkt_map = np.interp(snr_map, curve_snr, curve_pkt)
results["map_4x4km_920"] = {
    "buildings": len(buildings),
    "frac_packet_gt_0.9": round(float((pkt_map > 0.9).mean()), 4),
    "frac_packet_gt_0.5": round(float((pkt_map > 0.5).mean()), 4),
    "frac_packet_lt_0.1": round(float((pkt_map < 0.1).mean()), 4),
    "snr_min_db": round(float(snr_map.min()), 1),
    "snr_max_db": round(float(snr_map.max()), 1),
    "crossings_max": int(cross_map.max()),
}
print("map", results["map_4x4km_920"])
# validate map at sampled points with actual waveform trials
val_pts = []
# stratified by predicted packet rate so validation is not all 1.0
pts = []
for target in [0.0, 0.25, 0.5, 0.75, 0.95, 1.0]:
    idx = np.unravel_index(np.argmin(np.abs(pkt_map - target)), pkt_map.shape)
    pts.append((float(xs[idx[1]]), float(xs[idx[0]])))
for (x, y) in pts:
    d = max(math.hypot(x, y), 30.0); cr = crossings(x, y)
    snr = snr_at(PT - urban_pl_db(d, 920e6) - min(12 * cr, 48))
    s, p, _ = trial(snr, trials=4800)   # no extra shadow: map is mean field
    pred = float(np.interp(snr, curve_snr, curve_pkt))
    val_pts.append({"x_m": x, "y_m": y, "d_m": round(d), "buildings_crossed": cr,
                    "snr_db": round(snr, 1), "map_pred_packet48": round(pred, 4),
                    "actual_packet48": round(p, 4), "actual_symbol": round(s, 4)})
    print("map validate", val_pts[-1])
results["map_validation_points"] = val_pts

with open("results.json", "w") as f:
    json.dump(results, f, ensure_ascii=False, indent=1)
np.savez("map.npz", xs=xs, snr_map=snr_map, pkt_map=pkt_map,
         buildings=np.array(buildings), heights_hs=np.linspace(0.3, 30, 200))
print("done")
