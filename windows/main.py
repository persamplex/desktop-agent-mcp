import sys, math, random, time, re, json, ctypes, hashlib
from PySide6.QtWidgets import QCheckBox,QMenu,QSystemTrayIcon,QSizePolicy,QMessageBox
from PySide6.QtGui import QAction,QIcon,QPixmap
from settings_store import save_key,load_key
from config_store import settings
from ui_helpers import help_button,DisplayCombo
from app_icon import app_icon
import native_actions
import terminal_actions
import local_actions
import file_actions
from PySide6.QtGui import QCursor
from PySide6.QtCore import QSettings,QRectF,QPointF,QSize
from PySide6.QtGui import QPainter,QPainterPath,QColor,QPen,QBrush,QFont,QFontMetrics,QLinearGradient
from urllib.parse import urlsplit
from PySide6.QtCore import Qt,QTimer,QRect,QPropertyAnimation,QEasingCurve,QSequentialAnimationGroup
from PySide6.QtWidgets import QApplication,QWidget,QFrame,QVBoxLayout,QHBoxLayout,QLabel,QPushButton,QGraphicsOpacityEffect,QComboBox
from connection_v01 import Window as ConnectionWindow
from protocol import dec

FLAGS=Qt.WindowType.Tool|Qt.WindowType.FramelessWindowHint|Qt.WindowType.WindowStaysOnTopHint|Qt.WindowType.WindowTransparentForInput|Qt.WindowType.WindowDoesNotAcceptFocus
class LastInput(ctypes.Structure):
    _fields_=[('cbSize',ctypes.c_uint),('dwTime',ctypes.c_uint)]
def last_input_tick():
    try:
        info=LastInput(ctypes.sizeof(LastInput),0)
        if ctypes.windll.user32.GetLastInputInfo(ctypes.byref(info)):
            return info.dwTime
    except Exception: pass
    return None

class Floating(QWidget):
    def __init__(self,screen,top=True):
        super().__init__(None,FLAGS & ~Qt.WindowType.WindowTransparentForInput)
        self.setAttribute(Qt.WidgetAttribute.WA_TranslucentBackground)
        self.setAttribute(Qt.WidgetAttribute.WA_ShowWithoutActivating)
        self.setCursor(Qt.CursorShape.OpenHandCursor)
        self.screen=screen; self.top=top
        self.settings=settings('Overlay')
        self.setting_key='position/'+screen.name()
        self.anchor=self.settings.value(self.setting_key,None)
        self.on_click=None; self.press_pos=None; self.was_dragging=False; self.clock=0
        now=time.monotonic()
        self.cursor_last=QCursor.pos(); self.cursor_until=now
        self.wander_until=now; self.wander=(0.,0.)
        self.gaze_x=0.; self.gaze_y=0.; self.eye_scale=1.; self.think_mix=0.
        self.blink_at=now+random.uniform(2.4,5.5); self.blink_start=None
        self.blink_amount=1.; self.last_tick=now
        self.drag_x=0.; self.drag_y=0.
        self.near_cursor=False; self.attention_radius=260
        self.net_online=False; self.ping_ms=None; self.activity_kind='thinking'; self.activity_label=''
        self.icon_kind='thinking'; self.icon_mix=0.; self.icon_goal=0.
        self.theme_goal=QColor('#a0aabf'); self.theme=QColor('#a0aabf')
        self.input_tick=last_input_tick(); self.input_energy=0.; self.input_direction=1
        self.input_until=0.; self.last_input_react=0.
        self.typing_target=None; self.gaze_target=(0.,0.); self.gaze_pending=(0.,0.); self.gaze_changed=now
        self.morph=0.; self.morph_from=0.; self.morph_goal=0.; self.morph_start=now
        self.morph_duration=.55
        self.drag=None; self.phase=0.; self.caption=''; self.color=QColor('#a0aabf'); self.mini=False; self.active=False
        self.font=QFont('Segoe UI',10); self.font.setWeight(QFont.Weight.Medium)
        self.anim=QPropertyAnimation(self,b'geometry',self); self.anim.setDuration(550); self.anim.setEasingCurve(QEasingCurve.Type.InOutCubic)
        self.breathe=QTimer(self); self.breathe.setInterval(32); self.breathe.timeout.connect(self.tick)
        self.setAccessibleName('Desktop Hub floating status')
    def tick(self):
        now=time.monotonic()
        dt=max(.001,min(.1,now-self.last_tick)); self.last_tick=now
        self.phase=(self.phase+dt*.65)%1.; self.clock=(self.clock+dt*1000)%120000
        t=max(0.,min(1.,(now-self.morph_start)/self.morph_duration))
        easing=t*t*(3-2*t)
        self.morph=self.morph_from+(self.morph_goal-self.morph_from)*easing
        cursor=QCursor.pos()
        delta=cursor-self.cursor_last
        moved=abs(delta.x())+abs(delta.y())>=1
        stamp=last_input_tick()
        if stamp is not None and stamp!=self.input_tick and not moved:
            if now-self.last_input_react>.08:
                self.input_energy=min(1.,self.input_energy+.5)
                self.input_direction=random.choice((-1,1))
                self.input_until=now+1.25
                self.typing_target=local_actions.focus_position()
                self.last_input_react=now
        self.input_tick=stamp
        self.input_energy*=math.exp(-dt*3.0)
        g=self.geometry()
        dx=max(g.left()-cursor.x(),0,cursor.x()-g.right())
        dy=max(g.top()-cursor.y(),0,cursor.y()-g.bottom())
        distance=math.hypot(dx,dy)
        near=distance <= self.attention_radius+(25 if self.near_cursor else 0)
        entered=near and not self.near_cursor
        if near and (moved or entered):
            self.cursor_until=now+random.uniform(2.0,4.5)
            self.wander_until=self.cursor_until
        elif not near and self.near_cursor:
            self.cursor_until=now; self.wander_until=now
        self.near_cursor=near
        self.cursor_last=cursor
        self.drag_x=self.drag_x*.72+delta.x()*.28
        self.drag_y=self.drag_y*.72+delta.y()*.28
        if self.drag is not None and self.was_dragging:
            gx=math.tanh(self.drag_x/14)*1.0; gy=math.tanh(self.drag_y/14)*.9
            scale=1.28
        elif self.near_cursor and now<self.cursor_until:
            c=self.geometry().center()
            gx=math.tanh((cursor.x()-c.x())/105); gy=math.tanh((cursor.y()-c.y())/90)
            scale=1.19
        else:
            if now>=self.wander_until:
                self.wander=random.choice([(0.,0.),(-.8,-.25),(.8,-.25),(.45,.55),(-.45,.55),(0.,-.75)])
                self.wander_until=now+random.uniform(.45,1.2) if self.active else now+random.uniform(1.7,4.5)
            gx,gy=self.wander
            scale=1.02 if not self.active else 1.17
        if self.active and self.drag is None:
            gx=max(-1.,min(1.,gx+.28*math.sin(now*6.4)))
            gy=max(-1.,min(1.,gy+.22*math.sin(now*4.3)))
            scale=max(scale,1.18+.09*math.sin(now*5.2))
        if now<self.input_until and self.drag is None:
            scale=max(scale,1.0+.18*self.input_energy)
            if self.typing_target:
                center=self.geometry().center()
                ratio=max(1.,self.screen.devicePixelRatio())
                gx=math.tanh((self.typing_target[0]/ratio-center.x())/160)
                gy=math.tanh((self.typing_target[1]/ratio-center.y())/150)
        desired=(gx,gy)
        if math.hypot(desired[0]-self.gaze_pending[0],desired[1]-self.gaze_pending[1])>.10:
            self.gaze_pending=desired
        if now-self.gaze_changed>.20:
            self.gaze_target=self.gaze_pending
            self.gaze_changed=now
        gx,gy=self.gaze_target
        alpha=1-math.exp(-dt*5.2)
        mix=1-math.exp(-dt*9)
        self.theme=QColor.fromRgbF(*[a+(b-a)*mix for a,b in zip(self.theme.getRgbF()[:3],self.theme_goal.getRgbF()[:3])])
        self.color=QColor(self.theme)
        self.gaze_x+=(gx-self.gaze_x)*alpha; self.gaze_y+=(gy-self.gaze_y)*alpha
        self.eye_scale+=(scale-self.eye_scale)*(1-math.exp(-dt*9))
        self.think_mix+=((1. if self.active else 0.)-self.think_mix)*(1-math.exp(-dt*7))
        self.icon_mix+=(self.icon_goal-self.icon_mix)*(1-math.exp(-dt*11))
        if self.blink_start is None and now>=self.blink_at: self.blink_start=now
        if self.blink_start is not None:
            elapsed=(now-self.blink_start)/.24
            if elapsed>=1:
                self.blink_start=None; self.blink_amount=1.
                self.blink_at=now+random.uniform(1.3,3.8) if self.active else now+random.uniform(2.5,6.5)
            else: self.blink_amount=max(.10,1-math.sin(math.pi*elapsed))
        self.update()
    EDGE_PADDING=14
    def safe_position(self,x,y,w,h):
        g=self.screen.availableGeometry()
        px=min(self.EDGE_PADDING,max(0,(g.width()-w)//2))
        py=min(self.EDGE_PADDING,max(0,(g.height()-h)//2))
        return max(g.x()+px,min(x,g.right()-w+1-px)),max(g.y()+py,min(y,g.bottom()-h+1-py))
    def reset_position(self):
        self.anchor=None
        self.settings.remove(self.setting_key)
        self.settings.sync()
        self.anim.stop()
        self.setGeometry(self.target(max(58,self.width()),max(26,self.height())))
    def target(self,w,h):
        g=self.screen.availableGeometry()
        try:
            ax,ay=map(float,str(self.anchor).split(','))
            x=round(g.x()+ax*g.width()-w/2); y=round(g.y()+ay*g.height()-h/2)
        except (ValueError,TypeError):
            x=g.x()+(g.width()-w)//2; y=g.y()+self.EDGE_PADDING
        x,y=self.safe_position(x,y,w,h)
        return QRect(x,y,w,h)
    def update_state(self,title,color,width):
        self.mini=width<100
        goal=1. if self.mini else 0.
        if goal!=self.morph_goal:
            self.morph_from=self.morph; self.morph_goal=goal; self.morph_start=time.monotonic()
        self.theme_goal=self.network_color() if self.net_online else QColor(color)
        t=title.removeprefix('HUB | ')
        if t.startswith('PREVIEW |'):
            t=self.activity_label.strip() or 'Thinking...'; self.active=True
            self.icon_goal=0. if self.activity_kind=='thinking' else 1.
            if self.activity_kind!='thinking': self.icon_kind=self.activity_kind
        else:
            self.active=('Connecting' in t or 'Reconnecting' in t)
            self.icon_goal=0.; self.activity_kind='thinking'; self.activity_label=''
        if t.startswith('Connected'): t='Ready' 
        if t.startswith('Reconnecting'): t='Reconnecting...'
        if not self.mini: self.caption=t
        w=58 if self.mini else min(390,max(128,QFontMetrics(self.font).horizontalAdvance(t)+86))
        h=26 if self.mini else 34
        if not self.mini: self.caption=QFontMetrics(self.font).elidedText(t,Qt.TextElideMode.ElideRight,w-82)
        target=self.target(w,h)
        self.anim.stop()
        if not self.isVisible():
            self.morph=goal; self.morph_from=goal; self.morph_goal=goal
            self.setGeometry(target); self.show()
        elif self.drag is None:
            self.anim.setStartValue(self.geometry()); self.anim.setEndValue(target); self.anim.start()
        if not self.breathe.isActive():
            self.last_tick=time.monotonic(); self.breathe.start()
        self.update()
    def hideEvent(self,event):
        self.breathe.stop(); super().hideEvent(event)
    def mousePressEvent(self,event):
        if event.button()==Qt.MouseButton.LeftButton:
            self.anim.stop(); self.press_pos=event.globalPosition().toPoint(); self.drag=self.press_pos-self.pos(); self.was_dragging=False; self.setCursor(Qt.CursorShape.ClosedHandCursor); event.accept()
    def mouseMoveEvent(self,event):
        if self.drag is None: return
        if not self.was_dragging and (event.globalPosition().toPoint()-self.press_pos).manhattanLength()<6: return
        self.was_dragging=True
        g=self.screen.availableGeometry()
        p=event.globalPosition().toPoint()-self.drag
        self.move(*self.safe_position(p.x(),p.y(),self.width(),self.height()))
        event.accept()
    def mouseReleaseEvent(self,event):
        if self.drag is None: return
        self.drag=None; self.setCursor(Qt.CursorShape.OpenHandCursor)
        if self.was_dragging:
            g=self.screen.availableGeometry(); c=self.geometry().center()
            self.anchor=f'{(c.x()-g.x())/g.width():.5f},{(c.y()-g.y())/g.height():.5f}'
            self.settings.setValue(self.setting_key,self.anchor); self.settings.sync()
        elif callable(self.on_click): self.on_click()
        event.accept()
    def paintEvent(self,event):
        p=QPainter(self); p.setRenderHint(QPainter.RenderHint.Antialiasing)
        r=QRectF(self.rect()).adjusted(.8,.8,-.8,-.8)
        border=QColor(self.color); border.setAlpha(85 if self.mini else 105)
        p.setPen(QPen(border,1)); p.setBrush(QColor(13,17,25,242)); p.drawRoundedRect(r,r.height()/2,r.height()/2)
        pulse=.65+.35*(.5+.5*math.sin(self.phase*math.tau))
        dot=QColor(self.color); dot.setAlphaF(pulse if (self.mini or self.active) else 1)
        y=self.height()/2
        morph=self.morph
        eye_x=19+(self.width()/2-19)*morph
        if morph<.995:
            p.save(); p.setOpacity(max(0.,1-morph)); self.draw_network(p,self.width()-16,y); p.restore()
        p.save(); p.setOpacity(max(0.,1-self.icon_mix)); self.draw_eyes(p,eye_x,y,morph); p.restore()
        if self.icon_mix>.005:
            p.save(); p.setOpacity(min(1.,self.icon_mix)); self.draw_operation(p,eye_x,y); p.restore()
        text_alpha=max(0.,min(1.,1-morph*1.65))
        if text_alpha<=.005 or not self.caption: return
        p.save(); p.setOpacity(text_alpha)
        p.setClipRect(QRectF(37,0,max(0.,self.width()-69),self.height()))
        p.setFont(self.font)
        path=QPainterPath(); path.addText(0,0,self.font,self.caption)
        bounds=path.boundingRect()
        text_center=(38+self.width()-31)/2
        tx=text_center-bounds.center().x()
        path.translate(tx,y-bounds.center().y())
        fm=QFontMetrics(self.font)
        if self.active:
            span=max(20,fm.horizontalAdvance(self.caption))
            glow_x=tx-40+(span+80)*self.phase
            grad=QLinearGradient(glow_x-35,0,glow_x+35,0)
            grad.setColorAt(0,QColor(self.theme).lighter(115)); grad.setColorAt(.5,QColor('#ffffff')); grad.setColorAt(1,QColor(self.theme).lighter(115))
            p.fillPath(path,QBrush(grad))
        else: p.fillPath(path,QBrush(QColor(self.theme).lighter(140)))
        p.restore()

    def network_color(self):
        if not self.net_online: return QColor('#a0aabf')
        if self.ping_ms is None: return QColor('#57e5b3')
        return QColor('#fa697b' if self.ping_ms>300 else '#ffd166' if self.ping_ms>100 else '#57e5b3')
    def set_network(self,status):
        self.net_online=status.startswith('Connected')
        m=re.search(r'(\d+(?:\.\d+)?)\s*ms',status,re.I)
        self.ping_ms=float(m.group(1)) if m and self.net_online else None
        if self.net_online: self.theme_goal=self.network_color()
        tip=('Ping: '+str(round(self.ping_ms))+' ms') if self.ping_ms is not None else ('Connected' if self.net_online else 'Offline')
        if tip!=self.toolTip(): self.setToolTip(tip)
        self.update()
    def draw_network(self,p,x,y):
        col=QColor(self.theme)
        p.save()
        p.setPen(Qt.PenStyle.NoPen)
        for i,h in enumerate((3.,5.5,8.,10.5)):
            c=QColor(col)
            count=4 if self.net_online and (self.ping_ms is None or self.ping_ms<=100) else 3 if self.net_online and self.ping_ms<=300 else 2 if self.net_online else 0
            c.setAlpha(220 if i<count else 42)
            p.setBrush(c); p.drawRoundedRect(QRectF(x-5.8+i*3.1,y+5-h,2.1,h),.9,.9)
        p.restore()
    def draw_operation(self,p,x,y):
        p.save(); p.translate(x,y)
        p.setPen(QPen(QColor(self.theme),1.25,Qt.PenStyle.SolidLine,Qt.PenCapStyle.RoundCap,Qt.PenJoinStyle.RoundJoin))
        p.setBrush(Qt.BrushStyle.NoBrush)
        t=self.phase; pulse=.5+.5*math.sin(t*math.tau)
        kind=self.icon_kind
        if kind=='mouse':
            p.translate(math.sin(t*math.tau)*1.8,math.cos(t*math.tau)*1.2)
            path=QPainterPath(); path.moveTo(-5,-7); path.lineTo(-5,5); path.lineTo(-1,2); path.lineTo(2,7); path.lineTo(4,6); path.lineTo(1,1); path.lineTo(6,1); path.closeSubpath()
            p.setBrush(QColor(self.theme)); p.drawPath(path)
        elif kind=='keyboard':
            p.drawRoundedRect(QRectF(-9,-5,18,10),2,2)
            for row in range(2):
                for i in range(5):
                    col=QColor(self.theme); col.setAlpha(255 if (i+row)%5==int(t*5)%5 else 95)
                    p.setPen(Qt.PenStyle.NoPen); p.setBrush(col); p.drawRoundedRect(QRectF(-6.8+i*2.7,-3+row*3.1,1.8,1.8),.5,.5)
        elif kind in ('screen_info','screen_view'):
            p.drawRoundedRect(QRectF(-8,-6,16,11),2,2)
            p.drawLine(QPointF(0,5),QPointF(0,7)); p.drawLine(QPointF(-4,7),QPointF(4,7))
            if kind=='screen_view':
                yy=-4+7*t
                p.setPen(QPen(QColor(self.theme),1.4)); p.drawLine(QPointF(-5.5,yy),QPointF(5.5,yy))
            else:
                for i in range(3):
                    hh=2.2+3.0*(.5+.5*math.sin(t*math.tau+i*1.7))
                    p.setPen(Qt.PenStyle.NoPen); p.setBrush(QColor(self.theme)); p.drawRoundedRect(QRectF(-5+i*4,2-hh,2.5,hh),.6,.6)
        p.restore()

    def draw_eyes(self,p,x,y,large):
        size=self.eye_scale
        thinking=self.think_mix
        gaze_x=self.gaze_x*(2.2+2.1*large)
        gaze_y=self.gaze_y*(1.8+.7*large)
        w=(4.5+3.0*large)*(.94+.06*size)
        h=(7.0+3.0*large)*size*self.blink_amount
        gap=3.5+2.5*large+thinking*1.5
        eye=QColor(self.color)
        eye.setAlphaF(.83+.17*(.5+.5*math.sin(self.phase*math.tau)))
        p.setPen(Qt.PenStyle.NoPen)
        for i,cx in enumerate((x-gap/2-w/2+gaze_x,x+gap/2+w/2+gaze_x)):
            sway=thinking*math.sin(self.clock/150+i*.8)*(.4+.25*large)
            cy=y+gaze_y+sway
            eh=max(1.,h*(1+thinking*.08*math.sin(self.clock/180+i)))
            halo=QColor(eye); halo.setAlphaF(.10+.07*thinking)
            p.setBrush(halo); p.drawRoundedRect(QRectF(cx-w/2-2,cy-eh/2-2,w+4,eh+4),4,4)
            p.setBrush(eye); p.drawRoundedRect(QRectF(cx-w/2,cy-eh/2,w,eh),w/2,min(eh/2,w/2))

class ScreenBorder(QWidget):
    def __init__(self,screen):
        super().__init__(None,FLAGS)
        self.setAttribute(Qt.WidgetAttribute.WA_TranslucentBackground)
        self.setAttribute(Qt.WidgetAttribute.WA_ShowWithoutActivating)
        self.setGeometry(screen.geometry())
        l=QVBoxLayout(self); l.setContentsMargins(2,2,2,2)
        f=QFrame(); f.setStyleSheet('QFrame{background:transparent;border:4px solid #8277ff;border-radius:12px;}'); l.addWidget(f)
        self.fade=QPropertyAnimation(self,b'windowOpacity',self); self.fade.setDuration(800); self.fade.setStartValue(.45); self.fade.setEndValue(1.0); self.fade.setEasingCurve(QEasingCurve.Type.InOutSine)
        self.fade.finished.connect(self.reverse)
    def reverse(self):
        if self.isVisible():
            a=self.fade.startValue(); b=self.fade.endValue()
            self.fade.setStartValue(b); self.fade.setEndValue(a); self.fade.start()
    def show_preview(self): self.show(); self.fade.start()
    def hide_preview(self): self.fade.stop(); self.hide()

class ToggleSwitch(QCheckBox):
    """Compact accessible checkbox with a painted switch, preserving Qt keyboard behavior."""
    def __init__(self,text='',trailing=False,parent=None):
        super().__init__(text,parent)
        self.trailing=trailing
        self.setCursor(Qt.CursorShape.PointingHandCursor)
        self.setMinimumHeight(24)
        self.setAccessibleName(text)
    def sizeHint(self):
        return QSize(44+self.fontMetrics().horizontalAdvance(self.text()),max(26,self.fontMetrics().height()+8))
    def minimumSizeHint(self):
        return self.sizeHint()
    def hitButton(self,pos):
        return self.rect().contains(pos)
    def paintEvent(self,event):
        p=QPainter(self)
        p.setRenderHint(QPainter.RenderHint.Antialiasing)
        x=self.width()-32 if self.trailing else 0
        y=(self.height()-16)/2
        track=QRectF(x+.5,y,31,16)
        p.setPen(Qt.PenStyle.NoPen)
        p.setBrush(QColor('#19aa9c' if self.isChecked() else '#465365') if self.isEnabled() else QColor('#263342'))
        p.drawRoundedRect(track,8,8)
        p.setBrush(QColor('#f2f8fc' if self.isEnabled() else '#8291a2'))
        p.drawEllipse(QRectF(x+(17 if self.isChecked() else 3),y+2,12,12))
        if self.text():
            p.setPen(QColor('#e4ebf4' if self.isEnabled() else '#8291a2'))
            textrect=QRectF(0 if self.trailing else 40,0,max(0,self.width()-40),self.height())
            p.setFont(self.font()); p.drawText(textrect,Qt.AlignmentFlag.AlignVCenter|Qt.AlignmentFlag.AlignLeft,self.fontMetrics().elidedText(self.text(),Qt.TextElideMode.ElideRight,int(textrect.width())))
        if self.hasFocus():
            p.setPen(QPen(QColor('#74d9cb'),1,Qt.PenStyle.DotLine))
            p.setBrush(Qt.BrushStyle.NoBrush)
            p.drawRoundedRect(QRectF(self.rect()).adjusted(.5,.5,-.5,-.5),4,4)

class Window(ConnectionWindow):
    def __init__(self):
        super().__init__()
        self.setWindowTitle('Desktop Agent Hub | 0.24')
        self.prefs=settings('Connection')
        self._quitting=False
        self.setStyleSheet('')
        self.setObjectName('settingsWindow')
        self.setAttribute(Qt.WidgetAttribute.WA_StyledBackground,True)
        self.setMinimumWidth(420)
        self.resize(446,440)
        self.url.setObjectName('serverUrl'); self.url.setAccessibleName('Server URL')
        self.key.setObjectName('deviceApiKey'); self.key.setAccessibleName('Device API key')
        self.status.setAccessibleName('Connection status')
        self.status.setStyleSheet('color:#a0aabf;background:#1b2638;border:1px solid #35445c;border-radius:7px;padding:6px')
        self.url.setText(str(self.prefs.value('url','')))
        self.url.setPlaceholderText('wss://example.com/agent')
        self.key.setPlaceholderText('example-device-id.example-key')
        self.remember_key=ToggleSwitch('Remember key')
        self.remember_key.setChecked(self.prefs.value('remember_key',True,type=bool))
        if self.remember_key.isChecked():
            try:
                stored=self.prefs.value('encrypted_key','')
                if stored: self.key.setText(load_key(str(stored)))
            except Exception:
                self.prefs.remove('encrypted_key')
        self.auto_connect=ToggleSwitch('Connect on startup')
        self.auto_connect.setChecked(self.prefs.value('auto_connect',False,type=bool))
        layout=self.layout()
        kept=(self.url,self.key,self.status,self.btn)
        while layout.count():
            item=layout.takeAt(0)
            widget=item.widget()
            if widget is not None and widget not in kept: widget.deleteLater()
        layout.setContentsMargins(18,16,18,16)
        layout.setSpacing(11)
        header=QHBoxLayout()
        self.heading=heading=QLabel('Desktop Agent Hub'); heading.setObjectName('heading')
        self.badge=badge=QLabel('●  Agent'); badge.setObjectName('agentBadge')
        header.addWidget(heading); header.addStretch(1); header.addWidget(badge)
        layout.addLayout(header)
        layout.addWidget(self.status)
        for label,field in [('Server URL',self.url),('API key',self.key)]:
            line=QHBoxLayout(); title_row=QHBoxLayout(); title_row.setSpacing(4); caption=QLabel(label)
            title_row.addWidget(caption); title_row.addWidget(help_button(label)); title_row.addStretch(1)
            title_box=QWidget(); title_box.setFixedWidth(104); title_row.setContentsMargins(0,0,0,0); title_box.setLayout(title_row)
            line.addWidget(title_box); line.addWidget(field,1); layout.addLayout(line)
        options=QHBoxLayout(); options.setSpacing(12)
        options.addWidget(self.remember_key); options.addStretch(1); options.addWidget(self.auto_connect)
        layout.addLayout(options)
        self.btn.setObjectName('connectButton'); layout.addWidget(self.btn)
        self.url.editingFinished.connect(self.save_preferences)
        self.key.editingFinished.connect(self.save_preferences)
        self.remember_key.toggled.connect(self.save_preferences)
        self.auto_connect.toggled.connect(self.save_preferences)
        self.events.status.disconnect(self.status.setText); self.events.status.connect(self.render_status)
        self.screens=QApplication.screens(); self.select=DisplayCombo()
        for i,s in enumerate(self.screens): self.select.addItem(f'Display {i+1} | {s.size().width()} x {s.size().height()}')
        self.overlay_card=overlay_card=QFrame(); overlay_card.setObjectName('overlayCard')
        overlay_layout=QVBoxLayout(overlay_card); overlay_layout.setContentsMargins(13,11,13,11); overlay_layout.setSpacing(9)
        overlay_row=QHBoxLayout(); self.overlay_title=overlay_title=QLabel('Overlay'); overlay_title.setObjectName('section'); overlay_title.setFixedWidth(76)
        overlay_row.addWidget(overlay_title); overlay_row.addWidget(self.select,1); overlay_layout.addLayout(overlay_row)
        self.layout().addWidget(overlay_card)
        row=QHBoxLayout(); row.setSpacing(9); self.preview=QPushButton('Reset position'); self.preview.clicked.connect(self.reset_position); row.addWidget(self.preview)
        self.overlay_button=QPushButton('Hide overlays'); self.overlay_button.clicked.connect(self.toggle_overlay); row.addWidget(self.overlay_button); overlay_layout.addLayout(row)
        self.detail=QLabel('Close to keep running in tray.'); self.detail.setWordWrap(True); self.detail.setObjectName('muted'); self.layout().addWidget(self.detail); self.detail.hide()
        self.activity_history=[]
        self.activity_line=QLabel('Last activity: None')
        self.activity_line.setWordWrap(True)
        self.activity_line.setStyleSheet('color:#91a1b5;font-size:11px;background:transparent')
        self.layout().addWidget(self.activity_line)
        self.effect=QGraphicsOpacityEffect(self.status); self.status.setGraphicsEffect(self.effect); self.effect.setOpacity(1)
        self.pulse=QSequentialAnimationGroup(self)
        for start,end,duration in [(1.0,.10,130),(.10,1.0,320)]:
            a=QPropertyAnimation(self.effect,b'opacity'); a.setStartValue(start); a.setEndValue(end); a.setDuration(duration); a.setEasingCurve(QEasingCurve.Type.InOutCubic); self.pulse.addAnimation(a)
        self.overlays=self.prefs.value('overlays',True,type=bool); self.overlay_button.setText('Hide overlays' if self.overlays else 'Show overlays'); self.preview_active=False; self.last_status='Offline'; self.island=None; self.dock=None; self.border=None
        self.preview_timer=QTimer(self); self.preview_timer.setSingleShot(True); self.preview_timer.timeout.connect(self.end_preview)
        self.overlay_mode=None; self.idle=False
        self.idle_timer=QTimer(self); self.idle_timer.setSingleShot(True); self.idle_timer.timeout.connect(self.collapse_island)
        self.task_label=''
        self.task_timer=QTimer(self); self.task_timer.setSingleShot(True)
        self.task_timer.timeout.connect(lambda: self.render_task(None))
        self.events.task.connect(self.render_task)
        saved_display=self.prefs.value('display','')
        saved_index=next((i for i,screen in enumerate(self.screens) if screen.name()==saved_display),0)
        self.select.setCurrentIndex(saved_index)
        self.select.currentIndexChanged.connect(self.change_display)
        self.select.currentIndexChanged.connect(self.save_preferences)
        self.change_display()
        self.preview_enabled=True; self.events.preview.connect(self.remote_preview)
        self.permission_card=permission_card=QFrame(); permission_card.setObjectName('permissionCard')
        permission_layout=QVBoxLayout(permission_card); permission_layout.setContentsMargins(13,10,13,10); permission_layout.setSpacing(6)
        self.permission_title=permission_title=QLabel('Permissions'); permission_title.setObjectName('section')
        permission_layout.addWidget(permission_title)
        self.remote_checkbox=ToggleSwitch('Remote desktop control',trailing=True)
        self.file_checkbox=ToggleSwitch('Local file access',trailing=True)
        self.remote_checkbox.setToolTip('Saved permission for this server and device. Allows remote mouse, keyboard, apps and screen capture. Turn off to revoke.')
        self.file_checkbox.setToolTip('Saved permission for this server and device. Allows reading and editing all accessible local files. Turn off to revoke.')
        permission_layout.addWidget(self.remote_checkbox)
        self.permission_divider=divider=QFrame(); divider.setObjectName('divider'); divider.setFixedHeight(1); permission_layout.addWidget(divider)
        permission_layout.addWidget(self.file_checkbox)
        self.terminal_checkbox=ToggleSwitch('Full CMD access',trailing=True)
        self.terminal_checkbox.setToolTip('Allows full CMD command execution as your Windows account. Trusted administrators can read, modify or delete data and run programs. Saved for this server and device.')
        permission_layout.addWidget(self.terminal_checkbox)
        self.headed_checkbox=ToggleSwitch('Physical focus / headed control',trailing=True)
        self.headed_checkbox.setToolTip('Allow native UI focus changes and physical pointer/keyboard input on this device. Off by default; local permission only.')
        permission_layout.addWidget(self.headed_checkbox)
        self.layout().addWidget(permission_card)
        self.restore_permissions()
        self.remote_checkbox.toggled.connect(self.set_remote_enabled)
        self.file_checkbox.toggled.connect(self.set_file_enabled)
        self.terminal_checkbox.toggled.connect(self.set_terminal_enabled)
        self.headed_checkbox.toggled.connect(self.set_headed_enabled)
        self.url.textEdited.connect(self.revoke_permissions)
        self.key.textEdited.connect(self.revoke_permissions)
        self.events.action.connect(self.remote_action)
        self.tray.activated.disconnect()
        self.tray.activated.connect(lambda reason: self.reveal_settings() if reason in (QSystemTrayIcon.ActivationReason.Trigger,QSystemTrayIcon.ActivationReason.DoubleClick) else None)
        self.tray_menu=QMenu(self)
        self.tray_menu.addAction('Settings',self.reveal_settings)
        self.tray_menu.addSeparator()
        self.tray_menu.addAction('Quit Desktop Agent Hub',self.quit_application)
        self.tray.setContextMenu(self.tray_menu)
        self.apply_settings_theme()
        self.layout().addStretch(1)
        self.adjustSize()
        self.resize(max(446,self.minimumSizeHint().width()),self.minimumSizeHint().height())
        if self.auto_connect.isChecked() and self.key.text().strip():
            QTimer.singleShot(100,self.toggle)
    def apply_settings_theme(self):
        app_font=QFont('Segoe UI'); app_font.setPixelSize(12)
        self.setFont(app_font)
        self.setStyleSheet('QWidget#settingsWindow { background-color: #111a28; color: #e8eef6; }')
        for label in self.findChildren(QLabel):
            label.setFont(app_font)
            label.setStyleSheet('QLabel { background: transparent; color: #dce5ef; }')
        self.heading.setStyleSheet('QLabel { background: transparent; color: #f3f6fb; }')
        heading_font=QFont(app_font); heading_font.setPixelSize(22); heading_font.setWeight(QFont.Weight.Bold)
        self.heading.setFont(heading_font)
        self.badge.setStyleSheet('QLabel { color: #73d9ca; background-color: #1b323b; border: 1px solid #26424a; border-radius: 10px; padding: 3px 8px; }')
        self.badge.setFont(app_font)
        self.badge.setMinimumHeight(max(24,self.badge.fontMetrics().height()+10))
        self.status.setMinimumHeight(34)
        status_font=QFont(app_font); status_font.setPixelSize(13); status_font.setWeight(QFont.Weight.DemiBold)
        self.status.setFont(status_font)
        self.status.setStyleSheet('QLabel { color: #a0aabf; background-color: #192633; border: 1px solid #35445c; border-radius: 8px; padding: 4px 11px; }')
        field_style='QLineEdit { background-color: #202c3c; color: #eff5fc; border: 1px solid #435367; border-radius: 7px; padding: 4px 10px; } QLineEdit:focus { border: 1px solid #3fc7b8; } QLineEdit:disabled { color: #d0dbe7; }'
        for field in (self.url,self.key):
            field.setStyleSheet(field_style)
            field.setFont(app_font)
            field.setMinimumHeight(max(32,field.fontMetrics().height()+12)); field.setMaximumHeight(max(32,field.fontMetrics().height()+12))
        self.select.setStyleSheet('QComboBox { background-color: #202c3c; color: #e8eef6; border: 1px solid #435367; border-radius: 7px; padding: 4px 24px 4px 8px; } QComboBox:focus { border: 1px solid #3fc7b8; } QComboBox::drop-down { subcontrol-origin: padding; subcontrol-position: top right; width: 23px; border: 0; } QComboBox::down-arrow { image: none; } QComboBox QAbstractItemView { background-color: #202c3c; color: #e8eef6; selection-background-color: #24776e; }')
        self.select.setFont(app_font)
        self.select.setMinimumHeight(max(30,self.select.fontMetrics().height()+12))
        primary='QPushButton { background-color: #1da99b; color: #ffffff; border: 1px solid #3dd0be; border-radius: 8px; padding: 5px 10px; } QPushButton:hover { background-color: #25b8aa; } QPushButton:pressed { background-color: #168a80; } QPushButton:disabled { background-color: #344652; color: #a0acb9; border-color: #455566; }'
        self.btn.setStyleSheet(primary)
        self.btn.setMinimumHeight(37)
        button_font=QFont(app_font); button_font.setPixelSize(14); button_font.setWeight(QFont.Weight.DemiBold)
        self.btn.setFont(button_font)
        secondary='QPushButton { background-color: #243345; color: #e7edf5; border: 1px solid #465970; border-radius: 7px; padding: 5px 8px; } QPushButton:hover { background-color: #304558; border-color: #6ea69f; } QPushButton:pressed { background-color: #1a2a3a; }'
        for button in (self.preview,self.overlay_button):
            button.setStyleSheet(secondary); button.setFont(app_font); button.setMinimumHeight(max(32,button.fontMetrics().height()+12))
        for card in (self.overlay_card,self.permission_card):
            card.setAttribute(Qt.WidgetAttribute.WA_StyledBackground,True)
            card.setStyleSheet('QFrame#'+card.objectName()+' { background-color: #172230; border: 1px solid #354456; border-radius: 10px; }')
        section_font=QFont(app_font); section_font.setPixelSize(13); section_font.setWeight(QFont.Weight.DemiBold)
        for label in (self.overlay_title,self.permission_title):
            label.setFont(section_font); label.setStyleSheet('QLabel { color: #eff4fa; background: transparent; }')
        for toggle in (self.remember_key,self.auto_connect,self.remote_checkbox,self.file_checkbox,self.terminal_checkbox):
            toggle.setFont(app_font)
            toggle.setStyleSheet('QCheckBox { background: transparent; color: #e7edf5; }')
            toggle.setMinimumHeight(max(26,toggle.fontMetrics().height()+8))
        self.permission_divider.setAttribute(Qt.WidgetAttribute.WA_StyledBackground,True)
        self.permission_divider.setStyleSheet('QFrame { background-color: #354456; border: 0; }')
        self.activity_line.setStyleSheet('QLabel { color: #93a4b7; background: transparent; }')
        muted=QFont(app_font); muted.setPixelSize(11)
        self.activity_line.setFont(muted); self.detail.setFont(muted)
        self.detail.setStyleSheet('QLabel { color: #a7b6c8; background: transparent; }')
        icon=app_icon(); self.setWindowIcon(icon); self.tray.setIcon(icon)
        self.tray_menu.setStyleSheet('QMenu { background-color: #172230; color: #e7edf5; border: 1px solid #354456; padding: 4px; } QMenu::item { padding: 5px 14px; } QMenu::item:selected { background-color: #284b53; }')
    def permission_identity(self):
        try:
            url=self.url.text().strip()
            u=urlsplit(url)
            aid,key=self.key.text().strip().split('.',1)
            if u.scheme not in ('ws','wss') or not u.hostname or len(aid)!=24 or len(dec(key))!=32:
                return ''
            return hashlib.sha256((url+'\0'+aid+'.'+key).encode('utf-8')).hexdigest()
        except (ValueError,TypeError):
            return ''
        except Exception:
            return ''
    def restore_permissions(self):
        identity=self.permission_identity()
        match=bool(identity and self.prefs.value('permission_identity','')==identity)
        self.remote_enabled=bool(match and self.prefs.value('remote_permission',False,type=bool))
        self.file_enabled=bool(self.remote_enabled and self.prefs.value('file_permission',False,type=bool))
        self.remote_checkbox.setChecked(self.remote_enabled)
        self.file_checkbox.setEnabled(self.remote_enabled)
        self.file_checkbox.setChecked(self.file_enabled)
        self.terminal_enabled=bool(self.remote_enabled and self.prefs.value('full_terminal_permission',False,type=bool))
        self.terminal_checkbox.setEnabled(self.remote_enabled)
        self.terminal_checkbox.setChecked(self.terminal_enabled)
        self.headed_enabled=bool(self.remote_enabled and self.prefs.value('headed_permission',False,type=bool))
        self.headed_checkbox.setEnabled(self.remote_enabled)
        self.headed_checkbox.setChecked(self.headed_enabled)
    def persist_permissions(self):
        identity=self.permission_identity()
        self.prefs.setValue('permission_identity',identity)
        self.prefs.setValue('remote_permission',bool(identity and self.remote_enabled))
        self.prefs.setValue('file_permission',bool(identity and self.remote_enabled and self.file_enabled))
        self.prefs.setValue('full_terminal_permission',bool(identity and self.remote_enabled and self.terminal_enabled))
        self.prefs.setValue('headed_permission',bool(identity and self.remote_enabled and self.headed_enabled))
        self.prefs.sync()
    def revoke_permissions(self,*_):
        self.headed_checkbox.setChecked(False)
        self.headed_enabled=False
        self.headed_checkbox.setEnabled(False)
        self.terminal_checkbox.setChecked(False)
        self.file_checkbox.setChecked(False)
        self.remote_checkbox.setChecked(False)
        self.remote_enabled=False; self.file_enabled=False
        self.file_checkbox.setEnabled(False)
        self.prefs.remove('permission_identity')
        self.prefs.setValue('remote_permission',False)
        self.prefs.setValue('file_permission',False)
        self.prefs.setValue('full_terminal_permission',False)
        self.prefs.setValue('headed_permission',False)
        self.prefs.sync()
        self.wake_connection()
    def save_preferences(self,*_):
        if not hasattr(self,'select') or not hasattr(self,'overlays'): return
        self.prefs.setValue('url',self.url.text().strip())
        self.prefs.setValue('remember_key',self.remember_key.isChecked())
        self.prefs.setValue('auto_connect',self.auto_connect.isChecked())
        self.prefs.setValue('overlays',self.overlays)
        if self.screens:
            self.prefs.setValue('display',self.screens[max(0,self.select.currentIndex())].name())
        if self.remember_key.isChecked() and self.key.text().strip():
            try:
                aid,k=self.key.text().strip().split('.',1)
                if len(aid)!=24 or len(dec(k))!=32: raise ValueError('Invalid key')
                self.prefs.setValue('encrypted_key',save_key(self.key.text().strip()))
            except Exception:
                self.prefs.remove('encrypted_key')
        else:
            self.prefs.remove('encrypted_key')
        self.prefs.sync()
    def quit_application(self):
        self._quitting=True
        self.close()
        QApplication.instance().quit()
    def change_display(self,*_):
        self.preview_timer.stop(); self.idle_timer.stop(); self.overlay_mode=None; self.idle=False; self.preview_active=False
        for w in (self.island,self.dock,self.border):
            if w: w.close(); w.deleteLater()
        s=self.screens[max(0,self.select.currentIndex())]
        self.island=Floating(s); self.island.on_click=self.reveal_settings; self.dock=Floating(s,False); self.border=ScreenBorder(s); self.update_overlay()
    def reset_position(self):
        if self.island:
            self.island.reset_position()
            if self.dock: self.dock.reset_position()
        self.overlays=True
        self.overlay_button.setText('Hide overlays')
        self.update_overlay()
        self.save_preferences()
    def reveal_settings(self):
        if self.isMinimized(): self.showNormal()
        else: self.show()
        self.raise_(); self.activateWindow()
    def toggle(self):
        if not (self.worker and self.worker.is_alive()):
            try:
                u=urlsplit(self.url.text().strip())
                if u.scheme not in ('ws','wss') or not u.hostname: raise ValueError()
                _=u.port
            except Exception:
                self.render_status('Invalid server URL'); return
            try:
                aid,k=self.key.text().strip().split('.',1)
                if len(aid)!=24 or len(dec(k))!=32: raise ValueError()
            except Exception:
                self.render_status('Invalid API key format'); return
        self.save_preferences()
        super().toggle()
    def render_status(self,message):
        self.last_status=message
        online=message.startswith('Connected')
        bad=message.startswith(('Reconnecting','Invalid'))
        color='#6de5cc' if online else '#ff8c9c' if bad else '#a5b1ff' if 'Connecting' in message else '#a0aabf'
        self.status.setStyleSheet('QLabel { color:'+color+'; background-color:' + ('#15312f' if online else '#192633') + '; border:1px solid '+color+'; border-radius:8px; padding:4px 11px; }')
        self.status.setText(message)
        if bad:
            self.pulse.stop(); self.pulse.start()
            if 'Invalid' in message: detail='Check connection settings and try again.'
            elif 'ConnectionClosed' in message: detail='Server closed the connection. Check key and server status.'
            elif 'Timeout' in message: detail='Connection timed out. Check network and server reachability.'
            elif 'ConnectionRefused' in message: detail='Server refused the connection. Check address and port.'
            else: detail='Connection failed. A new attempt will start automatically.'
            self.detail.setText(detail); self.detail.show()
        else:
            self.pulse.stop(); self.effect.setOpacity(1)
            self.detail.setText('Connected. Close to keep running in tray.' if online else 'Close to keep running in tray.'); self.detail.hide()
        self.update_overlay()
    def island_mode(self):
        m=self.last_status
        if m.startswith('Connected'): return 'online','#57e5b3'
        if m.startswith(('Invalid','Reconnecting')): return 'error','#ff8c9c'
        if 'Connecting' in m: return 'connecting','#a5b1ff'
        return 'offline','#a0aabf'
    def collapse_island(self):
        if not self.overlays or self.preview_active or self.task_label: return
        mode,color=self.island_mode()
        if mode not in ('online','offline'): return
        self.idle=True
        self.island.update_state(chr(9679),color,56)
    def update_overlay(self):
        if not self.island: return
        self.island.set_network(self.last_status)
        if not self.overlays:
            self.idle_timer.stop(); self.overlay_mode=None; self.island.breathe.stop(); self.island.hide(); self.dock.hide(); self.border.hide_preview(); return
        if self.preview_active: return
        mode,color=self.island_mode()
        if self.task_label:
            if (self.island.activity_label!=self.task_label or self.island.activity_kind!='thinking'
                or not self.island.active or not self.island.isVisible()):
                self.idle_timer.stop(); self.idle=False
                self.island.activity_kind='thinking'; self.island.activity_label=self.task_label
                self.island.update_state('PREVIEW | Thinking',color,360)
                self.dock.hide()
            return
        changed=mode!=self.overlay_mode or not self.island.isVisible()
        if changed:
            self.overlay_mode=mode; self.idle=False; self.idle_timer.stop()
            if mode in ('online','offline'): self.idle_timer.start(4000)
        if self.idle: return
        m=self.last_status
        self.island.update_state('HUB | '+m,color,min(500,max(220,len(m)*8+80)))
        self.dock.hide()
    def toggle_overlay(self):
        self.overlays=not self.overlays; self.overlay_button.setText('Hide overlays' if self.overlays else 'Show overlays'); self.update_overlay(); self.save_preferences()
    def set_remote_enabled(self,enabled):
        self.remote_enabled=bool(enabled and self.permission_identity())
        if enabled and not self.remote_enabled:
            self.remote_checkbox.setChecked(False)
            return
        self.file_checkbox.setEnabled(self.remote_enabled)
        self.terminal_checkbox.setEnabled(self.remote_enabled)
        self.headed_checkbox.setEnabled(self.remote_enabled)
        if not self.remote_enabled:
            self.headed_checkbox.setChecked(False)
            self.headed_enabled=False
            self.file_checkbox.setChecked(False)
            self.terminal_checkbox.setChecked(False)
        self.persist_permissions()
        self.wake_connection()
    def set_file_enabled(self,enabled):
        self.file_enabled=bool(enabled and self.remote_enabled and self.permission_identity())
        self.persist_permissions()
        self.wake_connection()
    def set_terminal_enabled(self,enabled):
        if enabled and not self.terminal_enabled:
            accepted=QMessageBox.question(self,'Allow full CMD access?',
                'This permits the trusted gateway to execute CMD commands as your Windows account, including modifying files and launching programs. No administrator elevation is granted automatically. Enable only if you trust the gateway. Your choice is saved until revoked.',
                QMessageBox.StandardButton.Yes|QMessageBox.StandardButton.No,QMessageBox.StandardButton.No)
            if accepted!=QMessageBox.StandardButton.Yes:
                self.terminal_checkbox.setChecked(False)
                return
        self.terminal_enabled=bool(enabled and self.remote_enabled and self.permission_identity())
        self.persist_permissions()
        self.wake_connection()
    def set_headed_enabled(self,enabled):
        if enabled and not self.headed_enabled:
            accepted=QMessageBox.question(self,'Allow physical focus and input?',
                'Native control may now move the pointer, change keyboard focus and deliver physical input in the active Windows session. Enable only for a trusted gateway. You can revoke this permission at any time.',
                QMessageBox.StandardButton.Yes|QMessageBox.StandardButton.No,QMessageBox.StandardButton.No)
            if accepted!=QMessageBox.StandardButton.Yes:
                self.headed_checkbox.setChecked(False)
                return
        self.headed_enabled=bool(enabled and self.remote_enabled and self.permission_identity())
        self.persist_permissions()
        self.wake_connection()
    def record_activity(self,text):
        text=str(text).strip()[:100]
        if not text or (self.activity_history and self.activity_history[-1]==text): return
        self.activity_history=(self.activity_history+[text])[-12:]
        self.activity_line.setText('Last activity: '+text)
        self.activity_line.setToolTip('\n'.join(self.activity_history))
    def render_task(self,state):
        remaining=int(state.get('remaining_ms',0)) if isinstance(state,dict) and self.remote_enabled else 0
        label=(str(state.get('label') or 'Thinking...')[:65] if remaining>0 else '')
        self.task_timer.stop()
        if remaining>0: self.task_timer.start(min(120000,remaining))
        if self.task_label!=label:
            self.task_label=label
            self.overlay_mode=None
            self.update_overlay()
    def remote_action(self,payload):
        try:
            job=json.loads(payload)
            jid=job['id']; operation=job['operation']; args=job['args']
            remaining=max(0,min(10000,int(job.get('remaining_ms',0))))
        except (ValueError,TypeError,KeyError): return
        if not self.remote_enabled or remaining<350 or (operation.startswith("file_") and not self.file_enabled) or (operation.startswith("terminal_") and not self.terminal_enabled):
            self.submit_action_result({'id':jid,'result':{'ok':False,'error':'Disabled or expired'}}); return
        kind={'mouse':'mouse','keyboard':'keyboard','screen_info':'screen_info','screenshot':'screen_view','launch':'thinking','native_snapshot':'screen_info','native_windows':'screen_info','native_status':'thinking','native_click':'mouse','native_type':'keyboard','file_read':'screen_info','file_edit':'keyboard'}.get(operation,'thinking')
        label={'mouse':'Controlling mouse','keyboard':'Typing','screen_info':'Reading screen','screenshot':'Viewing screen','launch':'Opening app','file_read':'Reading file','file_edit':'Editing file'}.get(operation,'Thinking...')
        self.island.activity_kind=kind; self.island.activity_label=str(args.get('label') or label)[:80]
        self.record_activity(self.island.activity_label)
        self.run_preview()
        self.preview_timer.start(min(3200,remaining))
        deadline=time.monotonic()+remaining/1000
        def perform():
            if not self.remote_enabled or time.monotonic()>=deadline:
                result={'ok':False,'error':'Disabled or expired'}
            elif operation.startswith('terminal_'):
                def terminal_worker():
                    try:
                        result=terminal_actions.execute(operation,args,deadline-.3,lambda: bool(self.remote_enabled and self.terminal_enabled and not self.stop_event.is_set()))
                    except Exception as e: result={'ok':False,'error':str(e)[:200]}
                    self.submit_action_result({'id':jid,'result':result})
                __import__('threading').Thread(target=terminal_worker,daemon=True,name='terminal-operation').start()
                return
            elif operation.startswith('file_'):
                def file_worker():
                    try:
                        result=file_actions.execute(operation,args,deadline-.2,lambda: bool(self.remote_enabled and self.file_enabled and not self.stop_event.is_set()))
                    except Exception as e: result={'ok':False,'error':str(e)[:200]}
                    self.submit_action_result({'id':jid,'result':result})
                __import__('threading').Thread(target=file_worker,daemon=True,name='file-operation').start()
                return
            elif operation.startswith('native_'):
                def native_worker():
                    try:
                        headed=bool(self.headed_enabled)
                        result=__import__('native_actions').execute(operation,args,deadline-.25,lambda: bool(self.remote_enabled and not self.stop_event.is_set() and headed==self.headed_enabled),headed=headed)
                    except Exception as e:
                        result={'ok':False,'error':str(e)[:200]}
                    self.submit_action_result({'id':jid,'result':result})
                __import__('threading').Thread(target=native_worker,daemon=True,name='native-desktop').start()
                return
            else:
                try: result=local_actions.execute(operation,args)
                except Exception as e: result={'ok':False,'error':str(e)[:200]}
            self.submit_action_result({'id':jid,'result':result})
        QTimer.singleShot(0 if operation.startswith(('native_','file_','terminal_')) else 200,perform)
    def remote_preview(self,payload):
        try:
            item=json.loads(payload)
            job=item['job_id']; activity=item.get('activity',{})
        except (ValueError,TypeError,KeyError):
            job=payload; activity={}
        remaining=max(0,min(10000,int(activity.get('remaining_ms',10000))))
        if remaining<100: return
        kind=activity.get('kind','thinking')
        self.island.activity_kind=kind if kind in ('thinking','mouse','screen_info','screen_view','keyboard') else 'thinking'
        self.island.activity_label=str(activity.get('text',''))[:80]
        self.record_activity(self.island.activity_label)
        self.run_preview()
        self.preview_timer.start(min(3200,remaining))
        self.preview_acks.put(job); self.wake_connection()
    def run_preview(self):
        self.idle_timer.stop(); self.idle=False; self.preview_active=True
        if not self.overlays: return
        self.island.update_state('PREVIEW | Analyzing display','#a5b1ff',360)
        self.dock.hide() # self.dock.update_state('PREVIEW MODE | No remote action','#a5b1ff',340)
        self.border.show_preview(); self.preview_timer.start(3200)
    def end_preview(self):
        self.border.hide_preview(); self.preview_active=False; self.overlay_mode=None; self.update_overlay()
    def closeEvent(self,event):
        self.save_preferences()
        if not self._quitting and QSystemTrayIcon.isSystemTrayAvailable():
            event.ignore()
            self.hide()
            return
        self.preview_timer.stop(); self.idle_timer.stop()
        for w in (self.island,self.dock,self.border):
            if w: w.close()
        super().closeEvent(event)
        if not self._quitting: QApplication.instance().quit()

if __name__=='__main__':
    if len(sys.argv)==3 and sys.argv[1]=='--self-test':
        from release_selftest import run
        sys.exit(run(sys.argv[2]))
    app=QApplication(sys.argv); app.setQuitOnLastWindowClosed(False); w=Window(); w.show()
    import os, threading, queue, updater
    results=queue.Queue()
    def check_update():
        def worker():
            try:
                result=updater.stage()
                if result: results.put(result)
            except Exception:
                pass
        threading.Thread(target=worker,daemon=True).start()
    def apply_update():
        if results.empty(): return
        staged,target,tag=results.get()
        answer=QMessageBox.question(w,'Desktop Agent Hub update',f'Install {tag} and restart now?')
        if answer==QMessageBox.StandardButton.Yes:
            try:
                updater.install(staged,target)
                w.quit_application()
            except Exception as exc:
                QMessageBox.warning(w,'Update failed',str(exc))
        else:
            staged.unlink(missing_ok=True)
    if os.environ.get('DESKTOP_HUB_AUTO_UPDATE')=='1':
        update_timer=QTimer(w); update_timer.timeout.connect(check_update); update_timer.start(6*60*60*1000)
        poll_timer=QTimer(w); poll_timer.timeout.connect(apply_update); poll_timer.start(1000)
        QTimer.singleShot(15000,check_update)
    sys.exit(app.exec())
