"""Persist non-secret preferences in QSettings; encrypt the device key with Windows DPAPI."""
import base64,ctypes
from ctypes import wintypes
class Blob(ctypes.Structure):
    _fields_=[('cbData',wintypes.DWORD),('pbData',ctypes.POINTER(ctypes.c_ubyte))]
def _transform(data,protect):
    if not data: raise ValueError('Empty credential')
    buf=(ctypes.c_ubyte*len(data)).from_buffer_copy(data)
    source=Blob(len(data),ctypes.cast(buf,ctypes.POINTER(ctypes.c_ubyte)))
    target=Blob()
    crypt=ctypes.WinDLL('crypt32',use_last_error=True)
    kernel=ctypes.WinDLL('kernel32',use_last_error=True)
    kernel.LocalFree.argtypes=[ctypes.c_void_p]
    kernel.LocalFree.restype=ctypes.c_void_p
    func=crypt.CryptProtectData if protect else crypt.CryptUnprotectData
    func.argtypes=[ctypes.POINTER(Blob),ctypes.c_wchar_p if protect else ctypes.c_void_p,ctypes.c_void_p,ctypes.c_void_p,ctypes.c_void_p,wintypes.DWORD,ctypes.POINTER(Blob)]
    func.restype=wintypes.BOOL
    try:
        if not func(ctypes.byref(source),'Desktop Agent Hub' if protect else None,None,None,None,1,ctypes.byref(target)):
            raise OSError(ctypes.get_last_error(),'DPAPI credential operation failed')
        return ctypes.string_at(target.pbData,target.cbData)
    finally:
        if target.pbData:
            ctypes.memset(target.pbData,0,target.cbData)
            kernel.LocalFree(ctypes.cast(target.pbData,ctypes.c_void_p))
        ctypes.memset(buf,0,len(data))
def save_key(value):
    return base64.b64encode(_transform(value.encode('utf-8'),True)).decode('ascii')
def load_key(value):
    return _transform(base64.b64decode(value,validate=True),False).decode('utf-8')
