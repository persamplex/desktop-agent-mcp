"""Shared app/tray icon and multi-resolution Windows ICO."""
import struct
from PySide6.QtCore import Qt,QRectF,QBuffer,QIODevice
from PySide6.QtGui import QImage,QPainter,QColor,QPen,QPixmap,QIcon
SIZES=(16,24,32,48,64,128,256)
def render_icon(size):
    img=QImage(size,size,QImage.Format.Format_ARGB32_Premultiplied)
    img.fill(Qt.GlobalColor.transparent)
    p=QPainter(img)
    p.setRenderHint(QPainter.RenderHint.Antialiasing)
    p.scale(size/64,size/64)
    p.setPen(Qt.PenStyle.NoPen)
    p.setBrush(QColor('#101923'))
    p.drawRoundedRect(QRectF(1,1,62,62),15,15)
    p.setPen(QPen(QColor('#38685f'),2))
    p.setBrush(QColor('#080e17'))
    p.drawRoundedRect(QRectF(6,16,52,32),16,16)
    p.setPen(Qt.PenStyle.NoPen)
    p.setBrush(QColor('#55e5b7'))
    p.drawRoundedRect(QRectF(20,25,9,14),4.5,4.5)
    p.drawRoundedRect(QRectF(35,25,9,14),4.5,4.5)
    p.end()
    return img
def app_icon():
    icon=QIcon()
    for size in SIZES:
        icon.addPixmap(QPixmap.fromImage(render_icon(size)))
    return icon
def write_ico(path):
    images=[]
    for size in SIZES:
        buf=QBuffer()
        buf.open(QIODevice.OpenModeFlag.WriteOnly)
        if not render_icon(size).save(buf,'PNG'):
            raise RuntimeError('Cannot render icon')
        images.append(bytes(buf.data()))
        buf.close()
    header=struct.pack('<HHH',0,1,len(images))
    offset=6+16*len(images)
    directory=[]
    for size,img in zip(SIZES,images):
        dimension=size if size<256 else 0
        directory.append(struct.pack('<BBBBHHII',dimension,dimension,0,0,1,32,len(img),offset))
        offset+=len(img)
    path.write_bytes(header+b''.join(directory)+b''.join(images))
