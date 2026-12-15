package xiao.bu.channel.files;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

/** Reusable vector paths rendered at the final view size on API 14 and newer. */
final class FileIcons {
    private static final Art[] TYPES={folder(),drive(false),drive(true),video(),picture(),music()};
    private static final Art BRAND=library();
    private static final Art REFRESH=refreshMark();

    private FileIcons(){}

    static Drawable icon(int type){return new Vector(TYPES[type]);}
    static Drawable brand(){return new Vector(BRAND);}
    static Drawable refresh(){return new Vector(REFRESH);}
    static float aspect(int type){return TYPES[type].width/TYPES[type].height;}

    private static final class Art {
        final float left,top,width,height;
        final Layer[] layers;
        Art(float left,float top,float right,float bottom,Layer... layers){
            this.left=left;this.top=top;width=right-left;height=bottom-top;
            this.layers=layers;
        }
    }

    private static final class Layer {
        final Path path;
        final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        final int color;
        Layer(Path path,int color,Shader shader,float stroke){
            this.path=path;this.color=color;
            paint.setColor(color);
            paint.setShader(shader);
            if(stroke>0){
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(stroke);
                paint.setStrokeCap(Paint.Cap.ROUND);
                paint.setStrokeJoin(Paint.Join.ROUND);
            }
        }
    }

    private static final class Vector extends Drawable {
        private final Art art;
        private int alpha=255;
        private ColorFilter filter;
        Vector(Art art){this.art=art;}
        @Override public void draw(Canvas canvas){
            Rect box=getBounds();
            if(box.isEmpty())return;
            float scale=Math.min(box.width()/art.width,box.height()/art.height);
            int save=canvas.save();
            canvas.translate(box.exactCenterX()-art.width*scale/2,box.exactCenterY()-art.height*scale/2);
            canvas.scale(scale,scale);
            canvas.translate(-art.left,-art.top);
            for(Layer layer:art.layers){
                layer.paint.setAlpha((layer.color>>>24)*alpha/255);
                layer.paint.setColorFilter(filter);
                canvas.drawPath(layer.path,layer.paint);
            }
            canvas.restoreToCount(save);
        }
        @Override public int getIntrinsicWidth(){return (int)art.width;}
        @Override public int getIntrinsicHeight(){return (int)art.height;}
        @Override public void setAlpha(int value){alpha=value;invalidateSelf();}
        @Override public void setColorFilter(ColorFilter value){filter=value;invalidateSelf();}
        @Override public int getOpacity(){return PixelFormat.TRANSLUCENT;}
    }

    private static Layer color(Path path,int color){return new Layer(path,color,null,0);}
    private static Layer line(Path path,int color,float width){return new Layer(path,color,null,width);}
    private static Layer gradient(Path path,float x1,float y1,float x2,float y2,int start,int end){
        return new Layer(path,0xffffffff,new LinearGradient(x1,y1,x2,y2,start,end,Shader.TileMode.CLAMP),0);
    }
    private static Path rounded(float l,float t,float r,float b,float radius){
        Path path=new Path();
        path.addRoundRect(new RectF(l,t,r,b),radius,radius,Path.Direction.CW);
        return path;
    }
    private static Path circle(float x,float y,float radius){
        Path path=new Path();path.addCircle(x,y,radius,Path.Direction.CW);return path;
    }
    private static Path polygon(float... points){
        Path path=new Path();path.moveTo(points[0],points[1]);
        for(int i=2;i<points.length;i+=2)path.lineTo(points[i],points[i+1]);
        path.close();return path;
    }

    private static Art folder(){
        Path outline=new Path();
        outline.moveTo(10,80);outline.lineTo(10,28);
        outline.cubicTo(10,18,17,11,27,11);
        outline.lineTo(44,11);outline.cubicTo(54,11,59,23,70,23);
        outline.lineTo(94,23);outline.cubicTo(104,23,110,30,110,40);
        outline.lineTo(110,80);outline.cubicTo(110,88,105,93,97,93);
        outline.lineTo(23,93);outline.cubicTo(15,93,10,88,10,80);outline.close();
        Path panel=new Path();
        panel.moveTo(10,45);panel.cubicTo(10,38,16,34,24,34);
        panel.lineTo(96,34);panel.cubicTo(104,34,110,38,110,45);
        panel.lineTo(110,80);panel.cubicTo(110,88,105,93,97,93);
        panel.lineTo(23,93);panel.cubicTo(15,93,10,88,10,80);panel.close();
        Path seam=new Path();seam.moveTo(22,35);seam.lineTo(98,35);
        return new Art(8,9,112,95,
                gradient(outline,14,10,96,63,0xffa4e5fb,0xff5a9dd3),
                gradient(panel,15,32,109,101,0xff86d0f0,0xff397db6),
                line(seam,0x75e9f9ff,1.4f),
                line(outline,0xffa9d8f0,1.5f));
    }

    private static Art drive(boolean shared){
        Path shell=rounded(19,17,101,87,13);
        Layer body=gradient(shell,20,15,99,90,shared?0xff92ddff:0xffdcebf7,shared?0xff2e73b3:0xff718cae);
        Layer rim=line(shell,0xffd6efff,1.5f);
        Layer face=color(rounded(26,24,94,63,7),0x77f2faff);
        if(!shared)return new Art(18,16,102,88,body,rim,face,
                color(rounded(29,72,71,76,2),0xff547497),color(circle(84,74,3),0xff9ce2bd));
        Path stand=new Path();
        stand.moveTo(60,87);stand.lineTo(60,100);stand.moveTo(38,100);stand.lineTo(82,100);
        return new Art(18,16,102,102,line(stand,0xffbce9ff,2),body,rim,face,
                color(rounded(29,72,71,76,2),0xff547497),color(circle(84,74,3),0xff9ce2bd));
    }

    private static Art video(){
        Path shell=rounded(9,14,111,90,12),holes=new Path();
        for(int x=18;x<102;x+=14){
            holes.addRect(x,20,x+7,23,Path.Direction.CW);
            holes.addRect(x,81,x+7,84,Path.Direction.CW);
        }
        return new Art(8,13,112,91,gradient(shell,9,14,111,90,0xff649cd7,0xff514985),
                line(shell,0xb4e6f8ff,1.5f),color(circle(60,52,22),0x50101c3b),
                color(polygon(54,41,71,52,54,63),0xffe9f5ff),color(holes,0xaadeefff));
    }

    private static Art picture(){
        Path shell=rounded(9,14,111,90,12);
        return new Art(8,13,112,91,gradient(shell,9,14,111,90,0xff64cbbd,0xff215c75),
                line(shell,0xb4e6f8ff,1.5f),color(circle(80,35,7),0xffe4fff0),
                color(polygon(18,77,43,43,68,70,82,55,103,77),0x80ddfff6),
                color(rounded(18,80,102,82,1),0x77f1fffc));
    }

    private static Art music(){
        Path shell=rounded(16,14,104,90,12),note=new Path();
        note.addOval(new RectF(41,59,58,72),Path.Direction.CW);
        note.addOval(new RectF(65,53,82,66),Path.Direction.CW);
        note.addRect(54,36,58,65,Path.Direction.CW);
        note.addRect(78,30,82,59,Path.Direction.CW);
        note.addPath(polygon(54,36,82,29,82,38,54,45));
        return new Art(15,13,105,91,gradient(shell,16,14,104,90,0xffb991ea,0xff5f438f),
                line(shell,0xb4e6f8ff,1.5f),color(circle(60,52,28),0x50442475),color(note,0xfff5eaff));
    }

    private static Art library(){
        Path mark=new Path();
        mark.moveTo(3,7);mark.quadTo(3,4,6,4);mark.lineTo(9.5f,4);
        mark.lineTo(12.5f,7);mark.lineTo(18,7);mark.quadTo(21,7,21,10);
        mark.lineTo(21,17);mark.quadTo(21,20,18,20);mark.lineTo(6,20);
        mark.quadTo(3,20,3,17);mark.close();
        Path seam=new Path();seam.moveTo(3.5f,10.5f);seam.lineTo(20.5f,10.5f);
        return new Art(1,1,23,23,color(mark,0xff83cee9),line(seam,0xffcbebf6,1));
    }

    private static Art refreshMark(){
        Path arrow=new Path();
        arrow.arcTo(new RectF(4,4,20,20),35,294,true);
        arrow.moveTo(19,3.5f);arrow.lineTo(19,8);arrow.lineTo(14.5f,8);
        return new Art(1,1,23,23,line(arrow,0xffbcd4eb,1.8f));
    }
}
