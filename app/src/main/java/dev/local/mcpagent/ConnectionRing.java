package dev.local.mcpagent;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.*;
import android.view.View;
import android.view.animation.LinearInterpolator;

/** Decorative indicator; status text remains in accessible native views. */
final class ConnectionRing extends View {
    static final int OFF=0, STARTING=1, READY=2, DEGRADED=3;
    private static final int GREEN=0xff63e4bf, PURPLE=0xffb4c6ff, AMBER=0xffe7bd83, GRAY=0xff747687;
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF circle=new RectF();
    private final Matrix rotation=new Matrix();
    private final Path check=new Path();
    private final ValueAnimator animator=ValueAnimator.ofFloat(0,1);
    private Shader sweep;
    private int state=OFF;
    private float phase=0;
    boolean iconOnly;
    private boolean foreground;
    private float cx,cy,radius;
    ConnectionRing(Context context){
        super(context);setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        animator.setDuration(4600);animator.setRepeatCount(ValueAnimator.INFINITE);
        animator.setInterpolator(new LinearInterpolator());
        animator.addUpdateListener(a->{phase=(float)a.getAnimatedValue();postInvalidateOnAnimation();});
    }
    void setForeground(boolean active){foreground=active;updateAnimation();}
    void setState(int next){
        if(state==next)return;state=next;rebuildShader();updateAnimation();invalidate();
    }
    private int color(){return state==READY?GREEN:state==STARTING?PURPLE:state==DEGRADED?AMBER:GRAY;}
    private float dp(float x){return x*getResources().getDisplayMetrics().density;}
    private static int alpha(int color,int value){return (color&0x00ffffff)|(value<<24);}
    private void rebuildShader(){
        if(radius<=0)return;
        int tint=color();
        sweep=new SweepGradient(cx,cy,new int[]{alpha(tint,45),alpha(tint,80),alpha(tint,175),tint,alpha(tint,45)},
            new float[]{0f,.52f,.82f,.94f,1f});
    }
    private void updateAnimation(){
        boolean run=foreground&&isAttachedToWindow()&&isShown()&&
            state==STARTING&&ValueAnimator.areAnimatorsEnabled();
        if(run){if(!animator.isStarted())animator.start();}
        else{if(animator.isStarted())animator.cancel();phase=0;invalidate();}
    }
    @Override protected void onAttachedToWindow(){super.onAttachedToWindow();updateAnimation();}
    @Override protected void onDetachedFromWindow(){animator.cancel();super.onDetachedFromWindow();}
    @Override protected void onWindowVisibilityChanged(int visibility){super.onWindowVisibilityChanged(visibility);updateAnimation();}
    @Override protected void onSizeChanged(int w,int h,int ow,int oh){
        cx=w/2f;cy=h/2f;radius=Math.max(0,Math.min(w,h)/2f-dp(12));
        circle.set(cx-radius,cy-radius,cx+radius,cy+radius);rebuildShader();
    }
    @Override protected void onDraw(Canvas c){
        super.onDraw(c);if(radius<=0)return;
        int tint=color();
        paint.setShader(null);paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xd0101928);c.drawCircle(cx,cy,radius-dp(3),paint);
        paint.setStyle(Paint.Style.STROKE);paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeWidth(dp(1.5f));paint.setColor(alpha(tint,state==OFF?100:85));c.drawOval(circle,paint);
        if(state==READY||state==STARTING){
            float breath=(float)(.5+.5*Math.sin(phase*Math.PI*2));
            paint.setStrokeWidth(dp(11));paint.setColor(alpha(tint,8+(int)(10*breath)));c.drawOval(circle,paint);
            paint.setStrokeWidth(dp(6));paint.setColor(alpha(tint,18+(int)(14*breath)));c.drawOval(circle,paint);
            if(sweep!=null){
                rotation.setRotate(phase*360-90,cx,cy);sweep.setLocalMatrix(rotation);
                paint.setShader(sweep);paint.setStrokeWidth(dp(2.8f));c.drawOval(circle,paint);paint.setShader(null);
            }
        }else{
            paint.setColor(alpha(tint,state==DEGRADED?185:120));paint.setStrokeWidth(dp(2));c.drawOval(circle,paint);
        }
        paint.setStrokeWidth(dp(2));paint.setColor(alpha(tint,state==READY?180:90));
        int ticks=c.save();
        for(int i=0;i<48;i++){
            c.drawLine(cx,cy-radius-dp(6),cx,cy-radius-dp(i%4==0?10:7),paint);
            c.rotate(7.5f,cx,cy);
        }
        c.restoreToCount(ticks);
        float iconY=iconOnly?cy:cy-dp(38),iconR=dp(iconOnly?25:17);
        paint.setStyle(Paint.Style.FILL);paint.setColor(alpha(tint,22));c.drawCircle(cx,iconY,iconR,paint);
        paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(dp(1.6f));paint.setColor(tint);c.drawCircle(cx,iconY,iconR,paint);
        paint.setStrokeWidth(dp(2));
        if(state==READY){
            check.reset();check.moveTo(cx-dp(6),iconY);check.lineTo(cx-dp(1.5f),iconY+dp(4.5f));check.lineTo(cx+dp(7),iconY-dp(5));c.drawPath(check,paint);
        }else if(state==STARTING){
            c.drawArc(cx-dp(6),iconY-dp(6),cx+dp(6),iconY+dp(6),phase*360,245,false,paint);
        }else if(state==DEGRADED){
            c.drawLine(cx,iconY-dp(6),cx,iconY+dp(1),paint);c.drawPoint(cx,iconY+dp(5),paint);
        }else c.drawLine(cx-dp(5),iconY,cx+dp(5),iconY,paint);
        paint.setStyle(Paint.Style.FILL);
    }
}
