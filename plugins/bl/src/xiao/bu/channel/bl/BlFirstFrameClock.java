package xiao.bu.channel.bl;

/** API 14/15 can report the requested seek time before decoding the actual keyframe. */
final class BlFirstFrameClock {
    private long requested,anchor,anchorTime;
    private boolean seekComplete;

    void reset(long target){
        requested=target;
        anchor=-1;
        seekComplete=false;
    }

    void seekComplete(){
        seekComplete=true;
        anchor=-1;
    }

    boolean advanced(long position,long now){
        if(requested==0||!seekComplete)return position>=requested+120;
        // A stationary target is a placeholder, not a decoded frame. A seek may land
        // on either side of it. Require real progress from that landing position.
        if(position<0||position==requested){
            anchor=-1;
            return false;
        }
        if(anchor<0||position<anchor||position-anchor>now-anchorTime+150){
            anchor=position;
            anchorTime=now;
            return false;
        }
        return position-anchor>=120&&now-anchorTime>=80;
    }
}
