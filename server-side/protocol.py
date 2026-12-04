import os, json, hmac, hashlib, base64
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from cryptography.hazmat.primitives.kdf.hkdf import HKDF
from cryptography.hazmat.primitives import hashes
def enc(b): return base64.urlsafe_b64encode(b).decode()
def dec(s): return base64.urlsafe_b64decode(s)
def mac(key, label, transcript): return enc(hmac.digest(key, label+b'\x00'+transcript,'sha256'))
def transcript(agent, client, server): return json.dumps([1,agent,client,server],separators=(',',':')).encode()
class Channel:
    def __init__(self,key,t,client):
        material=HKDF(algorithm=hashes.SHA256(),length=64,salt=hashlib.sha256(t).digest(),info=b'desktop-hub-v1').derive(key)
        a,b=material[:32],material[32:]
        self.tx=AESGCM(a if client else b)
        self.rx=AESGCM(b if client else a)
        self.send_count=self.recv_count=0
    def seal(self,obj):
        n=self.send_count.to_bytes(12,'big')
        data=self.tx.encrypt(n,json.dumps(obj,separators=(',',':')).encode(),b'desktop-hub-v1')
        self.send_count+=1
        return enc(data)
    def open(self,msg):
        n=self.recv_count.to_bytes(12,'big')
        data=self.rx.decrypt(n,dec(msg),b'desktop-hub-v1')
        self.recv_count+=1
        return json.loads(data)

