"""Small settings UI elements with consistent measured font sizes."""
from PySide6.QtCore import Qt,QRectF,QPointF,QUrl
from PySide6.QtGui import QDesktopServices,QPainter,QPen,QColor,QFont
from PySide6.QtWidgets import QPushButton,QComboBox
HELP_URL='https://github.com/persamplex/desktop-agent-mcp'
def help_button(label,parent=None):
    button=QPushButton('?',parent)
    button.setAccessibleName(label+' help')
    button.setToolTip('Open project setup guide on GitHub')
    button.setCursor(Qt.CursorShape.PointingHandCursor)
    button.setFixedSize(18,18)
    font=QFont('Segoe UI');font.setPixelSize(11);font.setWeight(QFont.Weight.DemiBold)
    button.setFont(font)
    button.setStyleSheet('QPushButton { background:#202f40; color:#aabed0; border:1px solid #435367; border-radius:9px; padding:0px; } QPushButton:hover { color:#78dfce; border-color:#78dfce; }')
    button.clicked.connect(lambda:QDesktopServices.openUrl(QUrl(HELP_URL)))
    return button
class DisplayCombo(QComboBox):
    def paintEvent(self,event):
        super().paintEvent(event)
        p=QPainter(self);p.setRenderHint(QPainter.RenderHint.Antialiasing)
        p.setPen(QPen(QColor('#b2c2d4'),1.4,Qt.PenStyle.SolidLine,Qt.PenCapStyle.RoundCap))
        x=self.width()-14;y=self.height()/2
        p.drawLine(QPointF(x-4,y-2),QPointF(x,y+2))
        p.drawLine(QPointF(x,y+2),QPointF(x+4,y-2))
