package io.persamplex.agent;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.*;
import android.view.*;
import android.widget.*;

/** Fixed two-tab navigation, independent of the scrolling page. */
final class BottomNavigation extends LinearLayout {
    private static final int BG=0xff121c2c, LINE=0xff35445c, SELECTED=0xff202f46, ACCENT=0xff76e3bd, MUTED=0xffa0aabf;
    private final float density;
    BottomNavigation(Context c,boolean learning,Runnable openHome,Runnable openLearning){
        super(c);density=getResources().getDisplayMetrics().density;
        setOrientation(VERTICAL);setBackgroundColor(BG);
        View divider=new View(c);divider.setBackgroundColor(LINE);
        addView(divider,new LayoutParams(-1,dp(1)));
        LinearLayout row=new LinearLayout(c);row.setPadding(dp(12),dp(5),dp(12),dp(5));
        addView(row,new LayoutParams(-1,-2));
        row.addView(tab(c,"Home",false,!learning,openHome),new LayoutParams(0,dp(58),1));
        LayoutParams second=new LayoutParams(0,dp(58),1);second.leftMargin=dp(8);
        row.addView(tab(c,"Learning Lab",true,learning,openLearning),second);
    }
    private int dp(float v){return Math.round(v*density);}
    private View tab(Context c,String title,boolean chart,boolean active,Runnable action){
        LinearLayout item=new LinearLayout(c);item.setOrientation(VERTICAL);item.setGravity(Gravity.CENTER);
        GradientDrawable bg=new GradientDrawable();bg.setColor(active?SELECTED:BG);bg.setCornerRadius(dp(12));
        item.setBackground(new RippleDrawable(ColorStateList.valueOf(0x3376e3bd),bg,null));
        int tint=active?ACCENT:MUTED;
        Glyph icon=new Glyph(c,chart,tint);
        item.addView(icon,new LayoutParams(dp(25),dp(25)));
        TextView label=new TextView(c);label.setText(title);label.setTextSize(12);label.setTextColor(tint);label.setGravity(Gravity.CENTER);
        if(active)label.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
        LayoutParams lp=new LayoutParams(-1,-2);lp.topMargin=dp(3);item.addView(label,lp);
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        label.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        item.setContentDescription(title);item.setSelected(active);item.setFocusable(true);
        item.setOnClickListener(v->{if(!active)action.run();});return item;
    }
    private static final class Glyph extends View{
        final boolean chart;final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        Glyph(Context c,boolean chart,int color){super(c);this.chart=chart;p.setColor(color);p.setStrokeWidth(1.8f);p.setStrokeJoin(Paint.Join.ROUND);p.setStrokeCap(Paint.Cap.ROUND);p.setStyle(Paint.Style.STROKE);}
        @Override protected void onDraw(Canvas c){
            super.onDraw(c);c.save();c.scale(getWidth()/24f,getHeight()/24f);
            Path path=new Path();
            if(chart){
                path.moveTo(3,3);path.lineTo(3,20);path.lineTo(21,20);c.drawPath(path,p);
                path.reset();path.moveTo(6,15);path.lineTo(10,11);path.lineTo(14,13);path.lineTo(20,6);c.drawPath(path,p);
                c.drawCircle(20,6,1,p);
            }else{
                path.moveTo(2.5f,11);path.lineTo(12,3);path.lineTo(21.5f,11);c.drawPath(path,p);
                path.reset();path.moveTo(5,9);path.lineTo(5,20);path.lineTo(10,20);path.lineTo(10,14);path.lineTo(14,14);path.lineTo(14,20);path.lineTo(19,20);path.lineTo(19,9);c.drawPath(path,p);
            }
            c.restore();
        }
    }
}
