package xiao.bu.channel.bl;

/** Pure Java regression checks for the pre-Choreographer animation fallback. */
public final class DanmakuPacingTest {
    private static void check(boolean ok){if(!ok)throw new AssertionError();}

    private static int sample(BlDanmakuPacing pacing,long start,int step){
        int delay=0;
        for(int i=0;i<=12;i++)delay=pacing.delay(start+(long)i*step,true);
        return delay;
    }

    public static void main(String[] args){
        BlDanmakuPacing p=new BlDanmakuPacing();
        for(int sdk:new int[]{16,19,25,34}){
            p.videoSize(sdk,1920,1080);
            check(sample(p,0,52)==0);
        }
        p.videoSize(15,1280,720);
        check(sample(p,0,53)==0);
        p.videoSize(15,1920,1080);
        check(sample(p,0,17)==0);
        check(sample(p,1000,33)==0);
        for(int i=0;i<10;i++)check(p.delay(2000+i*55,true)==0);
        check(p.delay(2600,false)==0);
        check(p.delay(2650,true)==0);
        check(p.delay(2700,true)==0);
        check(p.delay(3500,true)==0);
        check(sample(p,4000,52)>0);
        p.videoSize(15,1920,1080); // duplicate size callback must not restart the probe
        check(p.delay(4700,true)>0);
        p.videoSize(15,640,360);
        check(p.delay(4800,true)==0);
        p.videoSize(14,1080,1920);
        check(sample(p,5000,55)>0);
        p.reset();
        check(sample(p,6000,16)==0);
        p.videoSize(15,0,0);
        check(sample(p,7000,50)==0);
        System.out.println("PASS: frame pacing, transient stalls, pause, source change, video dimensions and SDK gates");
    }
}
