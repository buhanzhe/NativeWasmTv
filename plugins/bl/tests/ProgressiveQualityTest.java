package xiao.bu.channel.bl;

import java.util.Arrays;
import java.util.List;
import org.json.JSONObject;
import org.json.JSONArray;

public final class ProgressiveQualityTest {
    private static void expect(JSONObject data,Integer... expected) {
        List<Integer> actual=BlStreams.progressiveQualities(data);
        if(!actual.equals(Arrays.asList(expected)))throw new AssertionError(actual.toString());
    }

    public static void main(String[] args)throws Exception{
        // These MP4 responses can come from two different 1080p uploads.
        JSONObject data=new JSONObject().put("quality",64)
                .put("durl",new JSONArray().put(new JSONObject().put("url","https://fixture.invalid/video.mp4")))
                .put("accept_quality",new JSONArray("[64,16]"));
        expect(data,64,16);
        data.put("dash",new JSONObject().put("video",new JSONArray().put(
                new JSONObject().put("id",116).put("baseUrl","https://fixture.invalid/only-video"))));
        expect(data,64,16);
        if(!BlStreams.qualities(data).equals(Arrays.asList(116)))throw new AssertionError("DASH grades");
        data.put("accept_quality",new JSONArray("[16,80,80,0,125,127]")).put("quality",16);
        expect(data,80,16);
        data.put("accept_quality",new JSONArray("[16,64]")).put("quality",80);
        expect(data,80,64,16);
        data.remove("durl");
        expect(data,64,16);
        data.remove("accept_quality");
        expect(data);
        expect(null);
        System.out.println("PASS: progressive MP4 choices, delivered quality, missing metadata, separation from DASH");
    }
}
