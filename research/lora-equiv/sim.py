import numpy as np, json, math
rng=np.random.default_rng(7)
out={}

def chirp(sym,SF):
    N=1<<SF; n=np.arange(N)
    # LoRa CSS: instantaneous freq wraps; phase integral of ((sym+n)%N)/N-0.5 cycles/sample
    f=((sym+n)%N)/N-0.5
    ph=2*np.pi*np.cumsum(f)-2*np.pi*f[0]  # start phase 0 approx
    # exact known form alternative: use cumulative; dechirp reference sym=0 same construction
    return np.exp(1j*ph), N

def dechirp_decide(rx,SF):
    ref,_=chirp(0,SF)
    spec=np.fft.fft(rx*np.conj(ref))
    return int(np.argmax(np.abs(spec))), np.abs(spec)

# 1 frequency shift equivalence: embed baseband at f1, shift to f2, downconvert f2, decide
res=[]
for SF in [7,10,12]:
    N=1<<SF; sym=int(rng.integers(0,N)); s,_=chirp(sym,SF); n=np.arange(N)
    # normalized carriers (cycles/sample) representing 920MHz->2.4GHz abstractly, oversample x8 for carrier
    OS=8; su=np.repeat(s,OS); nn=np.arange(len(su))
    f1,f2=0.11,0.31
    s1=su*np.exp(1j*2*np.pi*f1*nn)
    s2=s1*np.exp(1j*2*np.pi*(f2-f1)*nn)   # T(s)
    back=s2*np.exp(-1j*2*np.pi*f2*nn)
    err=float(np.max(np.abs(back-su)))
    dec,_=dechirp_decide(back[::OS],SF)
    res.append(dict(SF=SF,sym=sym,dec=dec,max_err=err,ok=bool(dec==sym)))
out['freq_shift']=res

# 2 SNR detection Monte Carlo (in-band SNR, complex AWGN, unit signal power)
def ser(SF,snr_db,trials=400):
    N=1<<SF; ref,_=chirp(0,SF); noise_pow=10**(-snr_db/10); err=0
    for _ in range(trials):
        sym=int(rng.integers(0,N)); s,_=chirp(sym,SF)
        w=np.sqrt(noise_pow/2)*(rng.standard_normal(N)+1j*rng.standard_normal(N))
        dec,_=dechirp_decide(s+w,SF)
        err+= dec!=sym
    return err/trials

rows=[]
for SF in [7,9,12]:
    for snr in range(-22,3,2):
        rows.append(dict(SF=SF,snr=snr,ser=ser(SF,snr,300)))
out['ser']=rows
# threshold SER<0.01 interpolated-ish (first snr with ser<=0.01)
thr={}
for SF in [7,9,12]:
    cand=[r['snr'] for r in rows if r['SF']==SF and r['ser']<=0.01]
    thr[str(SF)]=min(cand) if cand else None
out['ser_threshold_db']=thr
out['processing_gain_db']={str(sf):round(10*math.log10(1<<sf),2) for sf in [7,9,12]}

# 3 same energy/time/BW: CSS vs DSSS-BPSK (random code length N, 1 bit) detection
# DSSS: bit b in +-1 times code c/sqrt? unit power chips; despread mean. BER at SNR.
def dsss_ber(SF,snr_db,trials=2000):
    N=1<<SF; noise_pow=10**(-snr_db/10); err=0
    for _ in range(trials):
        c=rng.choice([-1,1],size=N); b=rng.choice([-1,1])
        w=np.sqrt(noise_pow/2)*(rng.standard_normal(N)+1j*rng.standard_normal(N))
        y=np.sum(c*(b*c+w)).real/N
        err+= (y>0)!=(b>0)
    return err/trials
out['dsss']=[dict(SF=sf,snr=snr,ber=dsss_ber(sf,snr)) for sf in [7,12] for snr in [-20,-15,-10,-5,0]]
# Note bits/symbol differ: CSS carries SF bits/symbol, DSSS here 1 bit; Eb/N0 normalize
out['ebn0_note']='CSS SNR_thr +10log10(SF) approx Eb/N0; DSSS 1bit Eb/N0=SNR+10log10(N)'

# 4 constrained signal sets: projection loss |<s,shat>|^2/(||s||^2||shat||^2)
def proj_loss_db(s,sh):
    c=abs(np.vdot(s,sh))**2/(np.vdot(s,s).real*np.vdot(sh,sh).real)
    return round(float(10*math.log10(max(c,1e-12))),2), round(float(c),4)
cons={}
for SF in [7,10,12]:
    s,N=chirp(N//3 if False else (1<<SF)//3,SF)
    ph=np.angle(s)
    d={}
    # phase quantization (DAC / phase modulator resolution)
    for bits in [1,2,3,4]:
        q=np.exp(1j*np.round(ph/(2*np.pi/(1<<bits)))*(2*np.pi/(1<<bits)))
        d[f'phase{bits}bit']=proj_loss_db(s,q)
    # BLE-like binary FSK: instantaneous freq only +-dev, choose sign of ideal freq each sample
    # reconstruct ideal inst freq
    n=np.arange(N); f=(( (1<<SF)//3 + n)%N)/N-0.5
    fbin=np.where(f>=0,0.25,-0.25)  # cycles/sample at BW rate; dev=BW/4 illustrative
    sb=np.exp(1j*2*np.pi*np.cumsum(fbin))
    d['binary_fsk']=proj_loss_db(s,sb)
    # amplitude+phase via OFDM-like coarse time grid: hold sample every K (packet/subcarrier grid)
    for K in [4,16,64]:
        sh=np.repeat(s[::K],K)[:N]
        d[f'hold{K}']=proj_loss_db(s,sh)
    # bandwidth truncation: keep only |f|<0.25 (half BW) via FFT mask on chirp spectrum approx
    S=np.fft.fft(s); mask=np.zeros(N); mask[:N//4]=1; mask[-N//4:]=1
    d['half_bw']=proj_loss_db(s,np.fft.ifft(S*mask))
    cons[str(SF)]=d
out['constrained_projection_loss_db']=cons

# 5 CFO tolerance: frequency offset in bins, SER at high SNR
cfo=[]
for SF in [7,12]:
    N=1<<SF
    for bins in [0,0.1,0.25,0.5,1,2,4]:
        err=0; trials=200
        for _ in range(trials):
            sym=int(rng.integers(0,N)); s,_=chirp(sym,SF); n=np.arange(N)
            rx=s*np.exp(1j*2*np.pi*bins*n/N)
            dec,_=dechirp_decide(rx,SF)
            # CFO shifts peak by bins: raw decision offset expected; count exact
            err+=dec!=sym
        cfo.append(dict(SF=SF,cfo_bins=bins,exact_err=err/trials))
out['cfo']=cfo

# 6 link budget arithmetic
def fspl_db(d_km,f_mhz): return 32.44+20*math.log10(d_km)+20*math.log10(f_mhz)
lb={}
for d in [1,5,10]:
    lb[str(d)]=dict(fspl_920=round(fspl_db(d,920),1),fspl_2400=round(fspl_db(d,2400),1),
                    extra_2400=round(fspl_db(d,2400)-fspl_db(d,920),2))
# sensitivity: -174+10log10(BW)+NF+SNRthr ; BW125k NF6
for SF,thrdb in [(7,-7.5),(12,-20)]:
    lb[f'sens_SF{SF}_125k_NF6']=round(-174+10*math.log10(125e3)+6+thrdb,1)
# BLE 1MHz BW, GFSK required SNR ~ +? sensitivity typ -95..-100; WiFi 20MHz -174+73+6=-95 noise, MCS0 SNR ~5 => -90
lb['noise_floor_125k']=round(-174+10*math.log10(125e3)+6,1)
lb['noise_floor_1M_BLE']=round(-174+10*math.log10(1e6)+6,1)
lb['noise_floor_20M_WiFi']=round(-174+10*math.log10(20e6)+6,1)
# symbol time / rate
lb['symbol_ms']={str(sf):round((1<<sf)/125e3*1000,2) for sf in [7,9,12]}
lb['raw_bps']={str(sf):round(sf/((1<<sf)/125e3)) for sf in [7,9,12]}
out['link_budget']=lb

print(json.dumps(out,indent=1))
json.dump(out,open('results.json','w'),indent=1)

# plot SER
import matplotlib
matplotlib.use('Agg')
import matplotlib.pyplot as plt
fig,ax=plt.subplots(figsize=(7,4.5))
for SF in [7,9,12]:
    xs=[r['snr'] for r in rows if r['SF']==SF]; ys=[max(r['ser'],1/600) for r in rows if r['SF']==SF]
    ax.semilogy(xs,ys,'o-',label=f'SF{SF}')
ax.axhline(0.01,color='gray',ls='--'); ax.set_xlabel('in-band SNR dB'); ax.set_ylabel('symbol error rate')
ax.grid(True,which='both',alpha=.3); ax.legend(); ax.set_title('CSS dechirp Monte Carlo (BW125k model, 300 trials/pt)')
plt.tight_layout(); plt.savefig('ser.png',dpi=160)
