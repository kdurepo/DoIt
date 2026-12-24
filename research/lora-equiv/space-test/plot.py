import json, math
import numpy as np
import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt
from matplotlib.patches import Rectangle

R = json.load(open("results.json"))
z = np.load("map.npz")
xs, pkt, buildings = z["xs"], z["pkt_map"], z["buildings"]

fig, ax = plt.subplots(1, 3, figsize=(16, 5.2))

im = ax[0].imshow(pkt, extent=[-2, 2, -2, 2], origin="lower",
                  cmap="viridis", vmin=0, vmax=1)
for (x0, y0, x1, y1) in buildings:
    ax[0].add_patch(Rectangle((x0/1000, y0/1000), (x1-x0)/1000, (y1-y0)/1000,
                              facecolor="white", edgecolor="none", alpha=0.55))
ax[0].plot(0, 0, marker="*", ms=16, color="red", mec="white")
ax[0].set_title("4x4 km city map, 920 MHz\n48B packet success (mean field,\nmeasured SNR curve; white=buildings)")
ax[0].set_xlabel("x (km)"); ax[0].set_ylabel("y (km)")
fig.colorbar(im, ax=ax[0], shrink=0.85)

for fc, style in [("920MHz", "-o"), ("2.4GHz", "--s")]:
    rows = [r for r in R["distance_sweep"] if r["fc"] == fc]
    d = [r["d_km"] for r in rows]
    ax[1].plot(d, [r["urban_packet48"] for r in rows], style, label=f"urban {fc}")
    ax[1].plot(d, [r["los_packet48"] for r in rows], style, alpha=0.35,
               label=f"LOS two-ray {fc}")
ax[1].axvline(23.9, color="gray", ls=":")
ax[1].text(24.2, 0.55, "radio horizon\n30m+1.5m\n23.9 km", fontsize=8, color="gray")
ax[1].set_xscale("log"); ax[1].set_ylim(-0.03, 1.05)
ax[1].set_xlabel("distance (km)"); ax[1].set_ylabel("48B packet success (actual decode)")
ax[1].set_title("Distance sweep in space\nurban n=3.2, shadow 8dB, Rician K=6dB")
ax[1].legend(fontsize=8); ax[1].grid(alpha=0.3)

C0 = 299_792_458.0
def two_ray_db(d, htx, hrx, fc=920e6, gamma=-0.7):
    dd = math.hypot(d, htx - hrx); dr = math.hypot(d, htx + hrx)
    g = 1 + gamma * (dd/dr) * np.exp(-2j*np.pi*fc*(dr-dd)/C0)
    return 20*np.log10(np.abs(g))
hs = np.linspace(0.3, 30, 600)
for d, htx, lab in [(500, 30, "d=0.5km relay30m"), (2000, 30, "d=2km relay30m"),
                    (8000, 30, "d=8km relay30m"), (2000, 1.5, "d=2km watch1.5m")]:
    ax[2].plot(hs, [two_ray_db(d, htx, h) for h in hs], label=lab)
ax[2].axhline(-10, color="gray", ls=":")
ax[2].set_xlabel("receiver height (m)"); ax[2].set_ylabel("two-ray gain (dB)")
ax[2].set_title("Height scan: ground-reflection\ninterference pattern, 920 MHz")
ax[2].legend(fontsize=8); ax[2].grid(alpha=0.3)

fig.tight_layout()
fig.savefig("space-test.png", dpi=130)
print("saved space-test.png")
