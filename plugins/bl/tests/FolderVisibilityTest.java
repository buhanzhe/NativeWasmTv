package xiao.bu.channel.bl;

import android.content.SharedPreferences;
import java.io.IOException;
import java.lang.reflect.Proxy;
import okhttp3.*;
import org.json.JSONObject;

/** A folder can be public even when its owner's space hides the folder list. */
public final class FolderVisibilityTest {
    private static void check(boolean value,String message){
        if(!value)throw new AssertionError(message);
    }
    private static final class Fixture implements Interceptor {
        int lookups;
        public Response intercept(Chain chain)throws IOException{
            Request request=chain.request();
            HttpUrl url=request.url();
            String json;
            if(url.encodedPath().equals("/x/v3/fav/folder/created/list-all")){
                switch(url.queryParameter("up_mid")){
                    case "1":
                        json="{\"code\":0,\"data\":{\"list\":[{\"id\":10,\"attr\":2},"
                            +"{\"id\":11,\"attr\":3},{\"id\":12,\"is_private\":true},{\"id\":0}]}}";
                        break;
                    case "2":json="{\"code\":0,\"data\":null}";break;
                    case "5":json="{\"code\":-403}";break;
                    case "6":json="{\"code\":-101}";break;
                    case "7":json="{\"code\":-352}";break;
                    default:json="{\"code\":0,\"data\":{\"list\":[]}}";
                }
            }else{
                check(url.encodedPath().equals("/x/space/setting"),"Unexpected path");
                lookups++;
                switch(url.queryParameter("mid")){
                    case "2":json="{\"code\":0,\"data\":{\"privacy\":{\"fav_video\":0}}}";break;
                    case "3":json="{\"code\":0,\"data\":{\"privacy\":{\"fav_video\":1}}}";break;
                    case "4":throw new IOException("Settings unavailable");
                    case "8":json="{\"code\":0,\"data\":{\"privacy\":{}}}";break;
                    default:throw new AssertionError("Unexpected privacy request");
                }
            }
            return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200)
                .message("OK").body(ResponseBody.create(MediaType.parse("application/json"),json)).build();
        }
    }
    public static void main(String[] args)throws Exception{
        Fixture fixture=new Fixture();
        OkHttpClient client=new OkHttpClient.Builder().addInterceptor(fixture).build();
        SharedPreferences prefs=(SharedPreferences)Proxy.newProxyInstance(FolderVisibilityTest.class.getClassLoader(),
            new Class[]{SharedPreferences.class},(proxy,method,values)->method.getName().equals("getString")?values[1]:null);
        BlApi api=new BlApi(client,prefs,new JSONObject().put("apiOrigin","https://fixture.invalid"));
        try{
            BlApi.Page visible=api.publicFolders(1);
            check(visible.rows.length()==1&&visible.rows.getJSONObject(0).getLong("id")==10,"Private/invalid folder leaked");
            check(!visible.more&&visible.emptyNotice.isEmpty()&&fixture.lookups==0,"Visible lists must not wait for settings");
            check(api.publicFolders(2).emptyNotice.contains("隐藏"),"Hidden list misreported");
            check(api.publicFolders(3).emptyNotice.contains("暂无公开"),"Visible empty list misreported");
            check(api.publicFolders(4).emptyNotice.contains("当前看不到"),"Unavailable settings misreported");
            check(api.publicFolders(5).emptyNotice.contains("无权"),"Permission error misreported");
            for(int id:new int[]{6,7}){
                try{api.publicFolders(id);throw new AssertionError("API failure swallowed");}
                catch(BlApi.ApiException error){check(error.code==(id==6?-101:-352),"Wrong API error");}
            }
            check(api.publicFolders(8).emptyNotice.contains("当前看不到"),"Missing flag misreported");
            check(fixture.lookups==4,"Unexpected settings request count");
            System.out.println("PASS: folder visibility, hidden/empty/unknown, permissions, login and API failures");
        }finally{api.close();client.dispatcher().executorService().shutdown();client.connectionPool().evictAll();}
    }
}
