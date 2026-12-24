#!/usr/bin/env python3
# Real-socket gateway verification (1.8.55): live GwServer (Java)
# driven by a raw Python TCP/WebSocket client. Java client sockets
# are blocked by this VM's egress policy; Python loopback works.
# Covers: health+version, garbage close, auth-failure close,
# unmasked-frame close, oversize-frame close, setup-code bootstrap
# with Ed25519 signature, operator.pairing reachability, chat
# error history, health under MAX_CLIENTS + extra WS 503.
import base64, hashlib, json, socket, subprocess, sys, time

# --- pure-python Ed25519 sign (RFC 8032) ---
_b=256; _q=2**255-19; _l=2**252+27742317777372353535851937790883648493
def _H(m): return hashlib.sha512(m).digest()
def _expmod(b,e,m):
    r=1
    while e>0:
        if e&1: r=(r*b)%m
        b=(b*b)%m; e>>=1
    return r
def _inv(x): return _expmod(x,_q-2,_q)
_d=-121665*_inv(121666)%_q
_I=_expmod(2,(_q-1)//4,_q)
def _xrecover(y):
    xx=(y*y-1)*_inv(_d*y*y+1)
    x=_expmod(xx,(_q+3)//8,_q)
    if (x*x-xx)%_q!=0: x=(x*_I)%_q
    if x%2!=0: x=_q-x
    return x
_By=4*_inv(5)%_q; _Bx=_xrecover(_By); _B=[_Bx,_By]
def _edwards(P,Q):
    x1,y1=P; x2,y2=Q
    den=_inv(1+_d*x1*x2*y1*y2)
    x3=(x1*y2+x2*y1)*den%_q
    den2=_inv(1-_d*x1*x2*y1*y2)
    y3=(y1*y2+x1*x2)*den2%_q
    return [x3,y3]
def _scalarmult(P,e):
    if e==0: return [0,1]
    Q=_scalarmult(P,e//2); Q=_edwards(Q,Q)
    if e&1: Q=_edwards(Q,P)
    return Q
def _encodeint(y):
    return bytes((y>>8*i)&0xff for i in range(32))
def _encodepoint(P):
    x,y=P; bits=[(y>>i)&1 for i in range(255)]+[x&1]
    return bytes(sum(bits[i*8+j]<<j for j in range(8)) for i in range(32))
def _bit(h,i): return (h[i//8]>>(i%8))&1
def ed25519(seed,msg):
    h=_H(seed); a=2**254+sum(2**i*_bit(h,i) for i in range(3,254))
    pub=_encodepoint(_scalarmult(_B,a))
    r=int.from_bytes(_H(h[32:64]+msg),'little')%_l
    R=_scalarmult(_B,r); renc=_encodepoint(R)
    k=int.from_bytes(_H(renc+pub+msg),'little')%_l
    S=(r+k*a)%_l
    return pub, renc+_encodeint(S)

def b64u(b): return base64.urlsafe_b64encode(b).decode().rstrip('=')

n=0
def ok(c,m):
    global n
    if not c: raise AssertionError(m)
    n+=1; print("ok",m)

class Ws:
    def __init__(self,port):
        self.s=socket.create_connection(('127.0.0.1',port),timeout=5)
        self.buf=b''
        key=base64.b64encode(bytes(16)).decode()
        self.s.sendall((f"GET / HTTP/1.1\r\nHost: x\r\nUpgrade: websocket\r\n"
            f"Connection: Upgrade\r\nSec-WebSocket-Key: {key}\r\n"
            f"Sec-WebSocket-Version: 13\r\n\r\n").encode())
        head=self._until(b'\r\n\r\n')
        assert b'101' in head, head
    def _until(self,sep):
        while sep not in self.buf:
            d=self.s.recv(4096)
            if not d: break
            self.buf+=d
        i=self.buf.index(sep)+len(sep)
        out,self.buf=self.buf[:i],self.buf[i:]
        return out
    def _read(self,n):
        while len(self.buf)<n:
            d=self.s.recv(4096)
            if not d: raise EOFError
            self.buf+=d
        out,self.buf=self.buf[:n],self.buf[n:]
        return out
    def send(self,text,masked=True):
        d=text.encode(); f=bytearray([0x81])
        m=0x80 if masked else 0
        if len(d)<126: f.append(m|len(d))
        else: f.append(m|126); f += len(d).to_bytes(2,'big')
        if masked:
            mask=bytes([5,6,7,8]); f+=mask
            f+=bytes(b^mask[i%4] for i,b in enumerate(d))
        else: f+=d
        self.s.sendall(bytes(f))
    def recv(self):
        b0,b1=self._read(2); ln=b1&0x7f
        if ln==126: ln=int.from_bytes(self._read(2),'big')
        elif ln==127: ln=int.from_bytes(self._read(8),'big')
        return self._read(ln).decode()
    def eof(self):
        try:
            self.s.settimeout(5)
            if self.buf: return False
            return self.s.recv(4096)==b''
        except (socket.timeout,ConnectionResetError):
            return False
        except OSError:
            return True
    def close(self):
        try: self.s.close()
        except OSError: pass

def http(port,req):
    s=socket.create_connection(('127.0.0.1',port),timeout=5)
    s.sendall(req.encode()); out=b''
    try:
        while True:
            d=s.recv(4096)
            if not d: break
            out+=d
    except socket.timeout:
        raise AssertionError("http hang")
    s.close(); return out.decode(errors='replace')

def rpc(ws,rid,method,params=None):
    ws.send(json.dumps({"type":"req","id":rid,"method":method,
                        "params":params or {}}))
    for _ in range(20):
        m=json.loads(ws.recv())
        if m.get("type")=="res" and m.get("id")==rid: return m
    raise AssertionError("no res "+method)

def main():
    cp=sys.argv[1] if len(sys.argv)>1 else '/tmp/doit1855'
    java=sys.argv[2] if len(sys.argv)>2 else 'java'
    proc=subprocess.Popen([java,'-cp',cp,'dev.doit.orbit.Socket1855Harness'],
                          stdout=subprocess.PIPE,text=True)
    try:
        code=proc.stdout.readline().split()[1]
        port=int(proc.stdout.readline().split()[1])
        ok(len(code)<=213,f"setup code fits QR: {len(code)}")
        health=http(port,"GET /health HTTP/1.1\r\nHost: x\r\n\r\n")
        ok('200' in health and '1.8.55' in health,"health 200 + 1.8.55")
        garbage=http(port,"garbage\r\n\r\n")
        ok(len(garbage)>0,"garbage answered then closed (no hang)")

        bad=Ws(port); ok('connect.challenge' in bad.recv(),"challenge first")
        bad.send(json.dumps({"type":"req","id":"1","method":"connect",
            "params":{"minProtocol":3,"maxProtocol":4,"role":"operator"}}))
        err=bad.recv(); ok('DEVICE_AUTH' in err,"auth failure error frame")
        ok(bad.eof(),"socket closed after auth failure"); bad.close()

        un=Ws(port); un.recv(); un.send('{"type":"req"}',masked=False)
        ok(un.eof(),"unmasked frame: socket closed"); un.close()

        big=Ws(port); big.recv()
        huge=1048577
        big.s.sendall(bytes([0x81,0xff])+huge.to_bytes(8,'big')+bytes([1,2,3,4]))
        ok(big.eof(),"oversize frame: socket closed"); big.close()

        boot=json.loads(base64.urlsafe_b64decode(code+'=='))['bootstrapToken']
        seed=bytes(range(32))
        scopes=["operator.read","operator.write","operator.pairing"]
        phone=Ws(port)
        nonce=json.loads(phone.recv())['payload']['nonce']
        signed_at=int(time.time()*1000)
        # deviceId needs pub first; sign payload after pub known
        pub,_=ed25519(seed,b'')
        dev_id=hashlib.sha256(pub).hexdigest()
        payload=(f"v3|{dev_id}|openclaw-android|node|operator|"
                 f"{','.join(scopes)}|{signed_at}|{boot}|{nonce}|android|phone")
        pub,sig=ed25519(seed,payload.encode())
        params={"minProtocol":3,"maxProtocol":4,"role":"operator",
            "client":{"id":"openclaw-android","version":"1.0",
                      "platform":"android","mode":"node","deviceFamily":"phone"},
            "scopes":scopes,"caps":[],"commands":[],
            "auth":{"bootstrapToken":boot},
            "device":{"id":dev_id,"publicKey":b64u(pub),
                      "signature":b64u(sig),"signedAt":signed_at,
                      "nonce":nonce}}
        hello=rpc(phone,"c1","connect",params)
        ok(hello.get("ok") is True,f"bootstrap connect ok: {hello}")
        pair=rpc(phone,"c2","device.pair.list")
        ok(pair.get("ok") is True,"device.pair.list reachable (operator.pairing)")
        sent=rpc(phone,"c3","chat.send",{"sessionKey":"agent:main:main",
                 "message":"hi","idempotencyKey":"k1855"})
        ok(sent.get("ok") is True,"chat.send accepted")
        time.sleep(0.6)
        hist=rpc(phone,"c4","chat.history",{"sessionKey":"agent:main:main"})
        ok('boom-1855' in json.dumps(hist),"chat error in history")
        phone.close(); time.sleep(0.3)

        many=[]
        for _ in range(6):
            w=Ws(port); w.recv(); many.append(w)
        h2=http(port,"GET /health HTTP/1.1\r\nHost: x\r\n\r\n")
        ok('200' in h2,"health 200 under MAX_CLIENTS")
        extra=http(port,"GET / HTTP/1.1\r\nHost: x\r\nUpgrade: websocket\r\n"
            "Connection: Upgrade\r\nSec-WebSocket-Key: "
            +base64.b64encode(bytes(16)).decode()
            +"\r\nSec-WebSocket-Version: 13\r\n\r\n")
        ok('503' in extra,"extra WS 503 under MAX_CLIENTS")
        for w in many: w.close()
        print(f"socket1855 PASS {n}")
    finally:
        proc.terminate()

if __name__=='__main__':
    main()
