package xiao.bu.channel.bl;

import android.graphics.*;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.Executor;
import org.json.*;

/** Comment browser shared by video details and the player drawer. */
final class BlCommentsView extends FrameLayout {
    private final BlUi ui;
    private final BlImages images;
    private final BlApi api;
    private final long aid;
    private final Executor jobs;
    private final Runnable close;
    private final SimpleDateFormat date=new SimpleDateFormat("yyyy-MM-dd",Locale.CHINA);
    private final Page main;
    private Page thread;
    private View detail;
    private boolean disposed;

    BlCommentsView(BlUi ui,BlImages images,BlApi api,Executor jobs,long aid,Runnable close){
        super(ui.context);
        this.ui=ui;this.images=images;this.api=api;this.aid=aid;this.jobs=jobs;this.close=close;
        setBackgroundDrawable(ui.fill(ui.theme.surface,12));
        setPadding(ui.px(20),ui.px(14),ui.px(20),ui.px(12));
        main=new Page(null);
        addView(main);
        main.load(1);
    }

    void dispose(){disposed=true;}
    boolean back(){
        if(detail!=null){
            removeView(detail);detail=null;
            Page page=thread!=null?thread:main;
            page.setVisibility(VISIBLE);page.restore();
        }else if(thread!=null){
            removeView(thread);thread=null;main.setVisibility(VISIBLE);main.restore();
        }else return false;
        return true;
    }

    private String body(JSONObject row){
        JSONObject content=row.optJSONObject("content");
        return content==null?"":content.optString("message","").trim();
    }

    private void open(Page page,JSONObject row,int selected){
        page.selection=selected;
        page.setVisibility(GONE);
        if(page==main&&replies(row)>0&&row.optLong("rpid")>0){
            thread=new Page(row);addView(thread);thread.load(1);
        }else{
            LinearLayout full=ui.vertical();
            Button back=ui.button("‹  返回");back.setOnClickListener(v->back());
            full.addView(back);
            Row text=new Row();text.bind(row,true);
            ScrollView scroll=ui.scroll(text);scroll.setFocusable(true);
            full.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
            addView(full);detail=full;scroll.requestFocusFromTouch();
        }
    }

    private static int replies(JSONObject row){return row.optInt("rcount",row.optInt("count"));}
    private final class Page extends LinearLayout {
        final JSONObject parent;
        final ListView list;
        final Button prev,next,exit;
        final TextView count,number,notice;
        int current,selection;
        boolean loading;
        Page(JSONObject root){
            super(ui.context);
            parent=root;
            setOrientation(VERTICAL);
            LinearLayout header=ui.horizontal();
            TextView title=ui.title(parent==null?"热门评论":"评论回复");
            header.addView(title);
            count=ui.text("",17,ui.theme.muted);
            count.setPadding(ui.px(12),0,0,0);
            header.addView(count,new LinearLayout.LayoutParams(0,-2,1));
            exit=ui.button("返回");exit.setOnClickListener(v->{if(!back())close.run();});
            header.addView(exit);addView(header);
            notice=ui.text("",19,ui.theme.muted);notice.setGravity(Gravity.CENTER);
            addView(notice,new LinearLayout.LayoutParams(-1,0,1));
            list=new ListView(ui.context);
            list.setPadding(0,ui.px(10),0,ui.px(8));
            list.setDivider(new ColorDrawable(ui.theme.tint(28)));
            list.setDividerHeight(Math.max(1,ui.px(1)));
            list.setSelector(new ColorDrawable(Color.TRANSPARENT));
            list.setVerticalScrollBarEnabled(false);
            list.setOnItemClickListener((a,v,i,id)->open(this,(JSONObject)a.getItemAtPosition(i),i));
            addView(list,new LinearLayout.LayoutParams(-1,0,1));
            LinearLayout footer=ui.horizontal();
            prev=ui.button("上一页");next=ui.button("下一页");
            prev.setOnClickListener(v->load(current-1));
            next.setOnClickListener(v->load(current+1));
            number=ui.text("",17,ui.theme.muted);number.setGravity(Gravity.CENTER);
            footer.addView(prev);footer.addView(number,new LinearLayout.LayoutParams(0,-2,1));footer.addView(next);
            addView(footer);
        }

        void restore(){
            if(list.getCount()>0){list.requestFocusFromTouch();list.setSelection(selection);}
            else exit.requestFocusFromTouch();
        }

        void load(final int page){
            if(loading||page<1)return;
            loading=true;
            if(current==0){
                list.setVisibility(GONE);notice.setText("正在加载评论…");
                prev.setVisibility(INVISIBLE);next.setVisibility(INVISIBLE);exit.requestFocusFromTouch();
            }else number.setText("正在加载…");
            jobs.execute(()->{
                try{
                    BlApi.Page data=api.commentPage(aid,parent==null?0:parent.optLong("rpid"),page);
                    post(()->{if(visiblePage())show(data,page);});
                }catch(Exception failure){
                    api.diagnostics.record("加载评论",failure,"");
                    post(()->{
                        if(!visiblePage())return;
                        loading=false;
                        if(current==0){
                            notice.setText("评论暂时无法加载");
                            next.setText("重试");next.setVisibility(VISIBLE);next.requestFocusFromTouch();
                        }else number.setText("加载失败，请重试");
                    });
                }
            });
        }

        boolean visiblePage(){return !disposed&&(this==main||this==thread);}
        void show(BlApi.Page data,int page){
            loading=false;current=page;selection=0;
            List<JSONObject> rows=new ArrayList<>();
            if(parent!=null&&page==1)rows.add(parent);
            for(int i=0;i<data.rows.length();i++){
                JSONObject row=data.rows.optJSONObject(i);
                if(row!=null&&!body(row).isEmpty())rows.add(row);
            }
            count.setText(data.total>=0?BlUi.count(data.total)+" 条":"");
            notice.setVisibility(rows.isEmpty()?VISIBLE:GONE);
            notice.setText(parent==null?"暂无评论":"暂无回复");
            list.setVisibility(rows.isEmpty()?GONE:VISIBLE);
            list.setAdapter(new BaseAdapter(){
                public int getCount(){return rows.size();}
                public Object getItem(int i){return rows.get(i);}
                public long getItemId(int i){return rows.get(i).optLong("rpid",i);}
                public View getView(int i,View view,ViewGroup group){
                    Row card=view instanceof Row?(Row)view:new Row();
                    card.bind(rows.get(i),false);
                    return card;
                }
            });
            prev.setVisibility(page>1?VISIBLE:INVISIBLE);
            next.setText("下一页");next.setVisibility(data.more?VISIBLE:INVISIBLE);
            number.setText("第 "+page+" 页");
            restore();
        }
    }

    private final class Row extends LinearLayout{
        final ImageView avatar;
        final TextView name,time,text,likes,link;
        Row(){
            super(ui.context);setOrientation(HORIZONTAL);
            setBackgroundDrawable(ui.focus(Color.TRANSPARENT));
            setPadding(ui.px(12),ui.px(14),ui.px(12),ui.px(14));
            avatar=new ImageView(ui.context){
                private Bitmap bitmap;
                private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
                protected void onDraw(Canvas canvas){
                    if(!(getDrawable() instanceof BitmapDrawable))return;
                    Bitmap image=((BitmapDrawable)getDrawable()).getBitmap();
                    if(image==null||image.isRecycled())return;
                    if(bitmap!=image){
                        bitmap=image;
                        BitmapShader shader=new BitmapShader(image,Shader.TileMode.CLAMP,Shader.TileMode.CLAMP);
                        Matrix matrix=new Matrix();matrix.setScale(getWidth()/(float)image.getWidth(),getHeight()/(float)image.getHeight());
                        shader.setLocalMatrix(matrix);paint.setShader(shader);
                    }
                    float radius=getWidth()/2f;canvas.drawCircle(radius,radius,radius,paint);
                }
            };
            addView(avatar,new LinearLayout.LayoutParams(ui.px(44),ui.px(44)));
            ui.gap(this,12);
            LinearLayout labels=ui.vertical(),meta=ui.horizontal(),bottom=ui.horizontal();
            name=ui.text("",18,ui.theme.accent);name.setSingleLine();name.setEllipsize(TextUtils.TruncateAt.END);
            name.setTypeface(null,Typeface.BOLD);
            time=ui.text("",15,ui.theme.muted);
            meta.addView(name,new LinearLayout.LayoutParams(0,-2,1));ui.gap(meta,8);meta.addView(time);
            labels.addView(meta);
            text=ui.text("",20,ui.theme.text);text.setLineSpacing(ui.px(3),1);
            text.setPadding(0,ui.px(7),0,ui.px(8));labels.addView(text);
            likes=ui.text("",16,ui.theme.muted);link=ui.text("",16,ui.theme.accent);
            bottom.addView(likes,new LinearLayout.LayoutParams(0,-2,1));bottom.addView(link);
            labels.addView(bottom);addView(labels,new LinearLayout.LayoutParams(0,-2,1));
        }
        void bind(JSONObject row,boolean full){
            JSONObject user=row.optJSONObject("member");
            name.setText(user==null?"用户":user.optString("uname","用户"));
            images.load(avatar,user==null?"":user.optString("avatar"),false);
            long stamp=row.optLong("ctime");
            time.setText(stamp>0?date.format(new Date(stamp*1000L)):"");
            text.setMaxLines(full?Integer.MAX_VALUE:3);
            text.setEllipsize(full?null:TextUtils.TruncateAt.END);text.setText(body(row));
            likes.setText(BlUi.count(row.optLong("like"))+" 赞");
            boolean nested=thread==null&&replies(row)>0;
            link.setText(full?"":nested?BlUi.count(replies(row))+" 条回复  ›":"");
            if(!full&&!nested)text.post(()->{
                if(text.getTag()!=row)return;
                android.text.Layout layout=text.getLayout();
                if(layout!=null&&layout.getLineCount()>0&&layout.getEllipsisCount(layout.getLineCount()-1)>0)
                    link.setText("查看全文  ›");
            });
            text.setTag(row);
        }
    }
}
