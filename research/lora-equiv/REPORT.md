# LoRa 주파수 독립 동치 변환 — 수치 실험

원리: s2=s1·e^{i2πΔft}, D_LoRa(x)=D_new(T(x)). 동일 에너지/대역폭/전송시간에서 약한 신호 검출 보존이 조건.

## 실측 (sim.py, sim2.py, AWGN, BW125k 모델, 300 trials/pt)

1. 주파수 이동 동치: SF7/10/12 전부 심볼 결정 일치, 최대 오차 3.4e-13~1.1e-11 (부동소수점 수준). 수학적으로 자명하게 성립.
2. CSS dechirp SER: SF7 임계(SER≤0.01) SNR -8dB, SF9 -14dB, SF12 -22dB (확장 측정: -24dB에서 0.05, -26dB 0.35). 처리이득 10log10(2^SF)=21.1/27.1/36.1dB. 심볼 시간 1.02/4.10/32.77ms, raw 6836/2197/366bps.
3. CFO: 0.25 bin까지 정확, 0.5 bin에서 약 45-48% 오류, 정수 bin은 피크가 그만큼 이동(추정 가능하면 보정 가능). bin=BW/2^SF, SF12는 30.5Hz — 발진기 오차 관리가 실전 병목.
4. 제약 신호 집합 투영 손실: 위상 1bit -3.92dB, 2bit -0.91, 3bit -0.22, 4bit -0.06. 대역폭 절반 -3.0dB.
5. BLE 이진 FSK greedy 위상 추적 (1Msym/s, 편이 250kHz, BW125k chirp): 상관 -3.9dB, 위상 RMS 오차 52°, 그래도 무잡음 dechirp 결정은 SF7/9/12 전부 정확. 즉 송신 파형 근사 손실은 약 4dB로 치명적이지 않음 — 단 수신기가 raw IQ로 dechirp할 수 있을 때만.
6. 패킷 존재 확산(파형 동치가 아닌 결정 동치): 슬롯 N=4096, 슬롯 SNR -20dB에서 Pd=1.0 (Pfa~0.001). N=1024, -15dB Pd=0.995. 시간-대역폭 곱을 쓰면 검출 이득은 파형 종류와 무관하게 나옴.

## 링크 버짓 산술

- 920MHz→2.4GHz 자유공간 추가 손실 8.33dB (거리 무관).
- 감도 산술: -174+10log10(125k)+NF6+SNRthr → SF7 -124.5dBm, SF12 -137dBm.
- 잡음 바닥: 125k -117, BLE 1M -108, WiFi 20M -95 dBm (NF6 포함).
- BLE Coded S=8 실칩 감도 약 -103dBm (125kbps). LoRa SF12와 약 34dB 차이 — 대부분은 대역폭(9dB)과 심볼 시간/처리이득 차이.

## PHY 제약 (진짜 병목)

- 송신: BLE는 GFSK 비트열만 허용. 위 5번처럼 비트열로 chirp 위상을 근사할 수는 있으나, 컨트롤러가 preamble/access address/whitening/CRC/채널 호핑/패킷 간격을 강제. 연속 32.8ms(SF12 심볼) 파형 유지 불가에 가까움 (최대 PDU 약 2ms@1M).
- 수신: 폰/워치 API는 복조된 패킷과 RSSI만 줌. raw IQ가 없어 dechirp 자체가 불가능. 이게 가장 큰 벽.
- WiFi: OFDM 패킷 단위, raw 주입은 일반 폰/워치에서 불가. CSI는 칩셋/드라이버 제한.
- 선행연구: Ble2LoRa(2020, BLE→LoRa chirp emulation), WiRa(INFOCOM22, WiFi→LoRa), L2X(MobiCom22, LoRa→WiFi/BLE/ZigBee 1.2km, 잡음 아래 9dB). 즉 CTC(cross-technology)로는 부분 입증됐으나, 대부분 한쪽에 LoRa 수신기나 USRP/특수 펌웨어가 있음. 양쪽 다 일반 폰/워치 앱만으로 SF12급 감도를 낸 사례는 없음.

## 결론

- 수학 동치(주파수 이동)는 성립, 수치로 확인.
- 검출 이득의 본질은 chirp 자체가 아니라 시간-대역폭 곱(처리이득). 동일 에너지/시간/대역폭이면 DSSS·슬롯 확산도 같은 이득.
- 파형 근사 손실은 약 4dB(BLE 이진 FSK)로 감당 가능 수준.
- 미입증/병목: 수신 IQ 접근 불가, 패킷 단위 강제, 2.4GHz 추가 8.3dB, CFO 30Hz급 관리, 규제/간섭.
- 현실 경로: (a) BLE Coded S=8 + 긴 반복/확산 패턴으로 결정 동치, (b) 외부 LoRa 노드, (c) 특수 펌웨어 기기 간 CTC.
