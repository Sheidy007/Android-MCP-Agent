package dev.local.mcpagent;

import android.graphics.*;
import android.graphics.drawable.Drawable;
import android.content.Context;

/** Small stroke icons drawn at the output density, including large-screen layouts. */
final class SectionIcon extends Drawable {
    private final Paint ink=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int size;
    private final int kind;
    SectionIcon(Context context,int kind){
        this.kind=kind;size=Math.round(26*context.getResources().getDisplayMetrics().density);
        ink.setColor(0xffb4c6ff);ink.setStyle(Paint.Style.STROKE);
        ink.setStrokeJoin(Paint.Join.ROUND);ink.setStrokeCap(Paint.Cap.ROUND);ink.setStrokeWidth(1.7f);
    }
    public int getIntrinsicWidth(){return size;}
    public int getIntrinsicHeight(){return size;}
    public void draw(Canvas c){
        int save=c.save();Rect b=getBounds();c.translate(b.left,b.top);c.scale(b.width()/24f,b.height()/24f);
        switch(kind){
            case 0 -> {
                c.drawRoundRect(2,4,22,20,4,4,ink);
                c.drawLine(6,9,9,12,ink);c.drawLine(9,12,6,15,ink);c.drawLine(12,15,17,15,ink);
            }
            case 1 -> {
                c.drawRoundRect(4,10,20,22,3,3,ink);
                c.drawArc(7,2,17,12,180,180,false,ink);c.drawLine(7,7,7,10,ink);c.drawLine(17,7,17,10,ink);
                c.drawLine(12,15,12,17,ink);
            }
            case 2 -> {
                c.drawRoundRect(2,6,20,18,3,3,ink);c.drawLine(22,10,22,14,ink);
                c.drawLine(6,10,6,14,ink);c.drawLine(10,10,10,14,ink);c.drawLine(14,10,14,14,ink);
            }
            default -> {
                c.drawLine(2,12,6,12,ink);c.drawLine(6,12,10,4,ink);c.drawLine(10,4,14,20,ink);
                c.drawLine(14,20,18,12,ink);c.drawLine(18,12,22,12,ink);
            }
        }
        c.restoreToCount(save);
    }
    public void setAlpha(int alpha){ink.setAlpha(alpha);}
    public void setColorFilter(ColorFilter filter){ink.setColorFilter(filter);}
    public int getOpacity(){return PixelFormat.TRANSLUCENT;}
}
