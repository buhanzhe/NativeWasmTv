package xiao.bu.channel.bl;

/** Keep headroom for the video overlay on ICS when the UI misses frames persistently. */
final class BlDanmakuPacing {
    private static final int WINDOW=12, SLOW_MS=40, LEGACY_INTERVAL_MS=68;
    private boolean watch,limited;
    private int intervals,slow;
    private long previous=-1;

    void videoSize(int sdk,int width,int height){
        boolean next=sdk<16 && (long)width*height>1280L*720;
        if(next==watch)return;
        watch=next;
        reset();
    }

    void reset(){
        previous=-1;
        intervals=slow=0;
        limited=false;
    }

    /** Zero uses the normal display clock. Timing follows media time at either cadence. */
    int delay(long now,boolean moving){
        if(!watch)return 0;
        if(!moving){
            previous=-1;
            intervals=slow=0;
            return 0;
        }
        if(limited)return LEGACY_INTERVAL_MS;
        long delta=now-previous;
        if(previous>=0&&delta>0&&delta<200){
            if(delta>=SLOW_MS)slow++;
            if(++intervals==WINDOW){
                limited=slow>=9;
                intervals=slow=0;
            }
        }else{
            intervals=slow=0;
        }
        previous=now;
        return limited?LEGACY_INTERVAL_MS:0;
    }
}
