package xiao.bu.channel.bl;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.drawable.BitmapDrawable;

enum BlPlayOrder {
    SEQUENCE("顺序播放"),
    REVERSE("倒序播放"),
    REPEAT_ONE("单集循环"),
    SHUFFLE("随机播放"),
    STOP("播完停止");

    final String title;

    BlPlayOrder(String title){this.title=title;}

    static BlPlayOrder fromPreference(String title){
        for(BlPlayOrder order:values())if(order.title.equals(title))return order;
        return SEQUENCE;
    }

    BitmapDrawable icon(BlUi ui,int color){
        int size=ui.px(36);
        Bitmap bitmap=Bitmap.createBitmap(size,size,Bitmap.Config.ARGB_8888);
        Canvas canvas=new Canvas(bitmap);
        canvas.scale(size/24f,size/24f);
        Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(color);
        paint.setStrokeWidth(1.9f);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setStyle(Paint.Style.STROKE);
        switch(this){
            case SEQUENCE:
            case REVERSE:
                canvas.drawLine(3,6,11,6,paint);
                canvas.drawLine(3,12,11,12,paint);
                canvas.drawLine(3,18,11,18,paint);
                canvas.drawLine(17,5,17,19,paint);
                if(this==SEQUENCE)stroke(canvas,paint,13.5f,15.5f,17,19,20.5f,15.5f);
                else stroke(canvas,paint,13.5f,8.5f,17,5,20.5f,8.5f);
                break;
            case REPEAT_ONE:
                stroke(canvas,paint,4,10,4,6,20,6,17,3);
                canvas.drawLine(20,6,17,9,paint);
                stroke(canvas,paint,20,14,20,18,4,18,7,21);
                canvas.drawLine(4,18,7,15,paint);
                stroke(canvas,paint,10.5f,11,12.5f,9.5f,12.5f,14.5f);
                break;
            case SHUFFLE:
                stroke(canvas,paint,3,18,7,18,17,6,21,6,18,3);
                canvas.drawLine(21,6,18,9,paint);
                stroke(canvas,paint,3,6,7,6,10,9.5f);
                stroke(canvas,paint,14,14.5f,17,18,21,18,18,15);
                canvas.drawLine(21,18,18,21,paint);
                break;
            case STOP:
                paint.setStyle(Paint.Style.FILL);
                canvas.drawRoundRect(new android.graphics.RectF(5,5,19,19),2,2,paint);
                break;
        }
        return new BitmapDrawable(ui.context.getResources(),bitmap);
    }

    private static void stroke(Canvas canvas,Paint paint,float... points){
        Path path=new Path();
        path.moveTo(points[0],points[1]);
        for(int i=2;i<points.length;i+=2)path.lineTo(points[i],points[i+1]);
        canvas.drawPath(path,paint);
    }
}
