package xiao.bu.channel.files;

import android.content.Context;
import android.graphics.*;
import android.graphics.drawable.*;
import android.text.*;
import android.view.*;
import android.widget.*;

/** Cached, static glass materials for Android 4.0: no blur, animation or per-frame allocations. */
final class FileUi {
    static final int INK=0xfff3f7ff, MUTED=0xffafc1db, BLUE=0xff8edbff;
    private static final Typeface FONT=Typeface.create("sans-serif",Typeface.NORMAL);
    private static Bitmap backdrop;
    static int dp(Context c,int n){return Math.round(n*c.getResources().getDisplayMetrics().density);}
    static GradientDrawable plate(int top,int bottom,int radius,int border){
        GradientDrawable d=new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,new int[]{top,bottom});d.setCornerRadius(radius);d.setStroke(1,border);return d;
    }
    static Drawable control(Context c,boolean selected){
        int r=dp(c,11);StateListDrawable s=new StateListDrawable();
        s.addState(new int[]{android.R.attr.state_pressed},plate(0x997ac7ff,0x774d8fd8,r,0xffcceeff));
        GradientDrawable focused=plate(0x997cafee,0x88537ab5,r,0xffe3f5ff);
        focused.setStroke(Math.max(2,dp(c,2)),0xffe3f5ff);
        s.addState(new int[]{android.R.attr.state_focused},focused);
        s.addState(new int[]{},plate(selected?0x887f9fcf:0x284d719b,selected?0x66516d9d:0x18375579,r,selected?0x88bddcff:0x447e9bbd));return s;
    }
    static void button(Button b,boolean selected){
        b.setBackgroundDrawable(control(b.getContext(),selected));b.setTextColor(INK);b.setTextSize(12);b.setGravity(b.getCompoundDrawables()[0]==null?Gravity.CENTER:Gravity.CENTER_VERTICAL|Gravity.LEFT);
        b.setPadding(dp(b.getContext(),10),0,dp(b.getContext(),10),0);b.setMinHeight(0);b.setMinimumHeight(0);b.setMinWidth(0);b.setMinimumWidth(0);
    }
    private static Bitmap background(){
        if(backdrop==null){
            backdrop=Bitmap.createBitmap(256,144,Bitmap.Config.ARGB_8888);Canvas c=new Canvas(backdrop);Paint p=new Paint(3);
            p.setShader(new LinearGradient(0,0,256,144,0xff132747,0xff101b31,Shader.TileMode.CLAMP));c.drawRect(0,0,256,144,p);
            p.setShader(new RadialGradient(255,24,105,new int[]{0xc239c6dc,0x0039c6dc},null,Shader.TileMode.CLAMP));c.drawRect(0,0,256,144,p);
            p.setShader(new RadialGradient(0,144,120,new int[]{0xc47963cb,0x007963cb},null,Shader.TileMode.CLAMP));c.drawRect(0,0,256,144,p);
            p.setShader(new RadialGradient(100,30,120,new int[]{0x553c6bb3,0x003c6bb3},null,Shader.TileMode.CLAMP));c.drawRect(0,0,256,144,p);
            backdrop.setHasAlpha(false);
        }return backdrop;
    }
    static class Surface extends FrameLayout {
        private final Paint paint=new Paint(3);private final Rect target=new Rect();private final Bitmap image;
        Surface(Context c){super(c);setWillNotDraw(false);image=background();}
        protected void onSizeChanged(int w,int h,int ow,int oh){target.set(0,0,w,h);}
        protected void onDraw(Canvas canvas){canvas.drawBitmap(image,null,target,paint);}
        public boolean isOpaque(){return true;}
    }
    static final class Card extends View {
        private final Paint p=new Paint(3);private final TextPaint text=new TextPaint(3);
        private final RectF r=new RectF(),previewRect=new RectF();private final Rect iconRect=new Rect();
        private final Matrix previewMatrix=new Matrix();
        private LinearGradient placeholder;
        private BitmapShader previewShader;
        private Bitmap thumbnail;
        private BrowserEntry entry;
        private final Path videoMark=new Path();
        private Drawable icon=FileIcons.icon(0);
        private String title="",detail="",shortTitle="",shortDetail="";private int kind;private final float density;
        Card(Context c){super(c);density=getResources().getDisplayMetrics().density;text.setTypeface(FONT);}
        void bind(String title,String detail,int kind){setEntry(null);labels(title,detail,kind);}
        void bind(BrowserEntry item,String detail,int kind){setEntry(item);labels(item.name,detail,kind);}
        boolean isBoundTo(BrowserEntry item) { return entry == item; }
        private void setEntry(BrowserEntry item){
            if(entry==item)return;
            entry=item;thumbnail=null;previewShader=null;invalidate();
        }
        private void labels(String title,String detail,int kind){
            if(this.title.equals(title)&&this.detail.equals(detail)&&this.kind==kind)return;
            this.title=title;this.detail=detail;
            if(this.kind!=kind){this.kind=kind;icon=FileIcons.icon(kind);}
            setContentDescription(title+"，"+detail);fit();invalidate();
        }
        void setThumbnail(BrowserEntry item,Bitmap bitmap){
            if(entry!=item||thumbnail==bitmap)return;
            thumbnail=bitmap;previewShader=bitmap==null?null:new BitmapShader(bitmap,Shader.TileMode.CLAMP,Shader.TileMode.CLAMP);
            layoutPreview();invalidate();
        }
        private float previewWidth(int width){return Math.min(Math.max(1,width-16*density),144*density);}
        @Override protected void onMeasure(int widthSpec,int heightSpec){
            int width=resolveSize(dp(getContext(),120),widthSpec);
            int height=(int)Math.ceil(previewWidth(width)*9/16+52*density);
            setMeasuredDimension(width,resolveSize(height,heightSpec));
        }
        private float titleSize() {
            return entry == null && kind == 2 && getWidth() < 150 * density ? 11.5f * density : 14 * density;
        }
        private void fit(){
            float width=Math.max(1,getWidth()-16*density);
            text.setTextSize(titleSize());
            shortTitle=TextUtils.ellipsize(title,text,width,entry == null && kind == 2
                    ? TextUtils.TruncateAt.MIDDLE : TextUtils.TruncateAt.END).toString();
            text.setTextSize(10*density);shortDetail=TextUtils.ellipsize(detail,text,width,TextUtils.TruncateAt.END).toString();
            float tw=previewWidth(getWidth()),th=tw*9/16;
            previewRect.set(8*density,8*density,8*density+tw,8*density+th);
            placeholder=new LinearGradient(0,previewRect.top,0,previewRect.bottom,
                    0x7a4e759e,0x45374d70,Shader.TileMode.CLAMP);
            float aspect=FileIcons.aspect(kind);
            float ih=Math.min(th*.72f,tw*.72f/aspect),iw=ih*aspect;
            int left=Math.round(previewRect.centerX()-iw/2);
            int top=Math.round(previewRect.centerY()-ih/2);
            iconRect.set(left,top,left+Math.round(iw),top+Math.round(ih));
            icon.setBounds(iconRect);
            float x=previewRect.right-15*density,y=previewRect.bottom-14*density;
            videoMark.reset();videoMark.moveTo(x-3*density,y-4*density);
            videoMark.lineTo(x+4*density,y);videoMark.lineTo(x-3*density,y+4*density);videoMark.close();
            layoutPreview();
        }
        private void layoutPreview(){
            if(previewShader==null)return;
            float scale=Math.max(previewRect.width()/thumbnail.getWidth(),previewRect.height()/thumbnail.getHeight());
            previewMatrix.setScale(scale,scale);
            previewMatrix.postTranslate(previewRect.centerX()-thumbnail.getWidth()*scale/2,
                    previewRect.centerY()-thumbnail.getHeight()*scale/2);
            previewShader.setLocalMatrix(previewMatrix);
        }
        protected void onSizeChanged(int w,int h,int ow,int oh){fit();}
        protected void drawableStateChanged(){super.drawableStateChanged();invalidate();}
        public void setSelected(boolean selected){if(selected==isSelected())return;super.setSelected(selected);invalidate();}
        protected void onDraw(Canvas c){
            boolean focus=isPressed()||(isSelected()&&getParent() instanceof View&&((View)getParent()).hasFocus());
            if(focus){p.setColor(0x55466d9e);p.setStyle(Paint.Style.FILL);r.set(density,density,getWidth()-density,getHeight()-density);c.drawRoundRect(r,12*density,12*density,p);p.setColor(0xffd8f3ff);p.setStrokeWidth(1.5f*density);p.setStyle(Paint.Style.STROKE);c.drawRoundRect(r,12*density,12*density,p);p.setStyle(Paint.Style.FILL);}
            p.setColor(Color.WHITE);p.setShader(previewShader==null?placeholder:previewShader);
            c.drawRoundRect(previewRect,8*density,8*density,p);p.setShader(null);
            if(previewShader==null)icon.draw(c);
            p.setColor(0x88d7eaff);p.setStrokeWidth(density);p.setStyle(Paint.Style.STROKE);
            c.drawRoundRect(previewRect,8*density,8*density,p);p.setStyle(Paint.Style.FILL);
            if(previewShader!=null&&kind==3){
                p.setColor(0xd51b2a3f);c.drawCircle(previewRect.right-15*density,previewRect.bottom-14*density,9*density,p);
                p.setColor(INK);c.drawPath(videoMark,p);
            }
            text.setColor(INK);text.setTextSize(titleSize());c.drawText(shortTitle,previewRect.left,previewRect.bottom+18*density,text);
            text.setColor(MUTED);text.setTextSize(10*density);c.drawText(shortDetail,previewRect.left,previewRect.bottom+34*density,text);
        }
    }
}
