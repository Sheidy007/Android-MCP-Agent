package dev.local.mcpagent;

import android.graphics.*;
import android.graphics.drawable.Drawable;

/** Static diffuse ambient color; no expensive live blur or translucent window. */
final class AmbientBackground extends Drawable {
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private Shader upper,side,lower;
    @Override protected void onBoundsChange(Rect b){
        super.onBoundsChange(b);
        float w=b.width(),h=b.height();
        if(w<=0||h<=0)return;
        upper=new RadialGradient(w*.74f,h*.04f,w*1.08f,
            new int[]{0xff32234e,0xff211b38,0x0010131b},new float[]{0f,.36f,1f},Shader.TileMode.CLAMP);
        side=new RadialGradient(-w*.18f,h*.35f,w*.95f,
            new int[]{0x863a2d68,0x342a2350,0x0010131b},new float[]{0f,.43f,1f},Shader.TileMode.CLAMP);
        lower=new RadialGradient(w*.92f,h*.93f,w*.95f,
            new int[]{0x432c2549,0x1b242039,0x0010131b},new float[]{0f,.4f,1f},Shader.TileMode.CLAMP);
    }
    private void layer(Canvas c,Shader shader,int w,int h){
        if(shader!=null){paint.setShader(shader);c.drawRect(0,0,w,h,paint);}
    }
    @Override public void draw(Canvas c){
        Rect b=getBounds();int save=c.save();
        c.translate(b.left,b.top);c.clipRect(0,0,b.width(),b.height());
        c.drawColor(0xff101119);
        layer(c,upper,b.width(),b.height());layer(c,side,b.width(),b.height());layer(c,lower,b.width(),b.height());
        paint.setShader(null);c.restoreToCount(save);
    }
    @Override public void setAlpha(int alpha){}
    @Override public void setColorFilter(ColorFilter filter){}
    @Override public int getOpacity(){return PixelFormat.OPAQUE;}
}
