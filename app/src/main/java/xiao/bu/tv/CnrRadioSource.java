package xiao.bu.tv;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

import okhttp3.HttpUrl;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

final class CnrRadioSource {
    private static final String DETAIL_PATH = "/subpages/pages/audioDetails/audioDetails";
    private static final String CATALOG_URL =
            "https://pacc.cnr.cn/ygw/getlivebytype/v2?chanType=1&pageIndex=1&perPage=30";

    private CnrRadioSource() { }

    static String stationId(String pageUrl) {
        HttpUrl page = pageUrl == null ? null : HttpUrl.parse(pageUrl);
        if (page == null || !page.isHttps() || page.port() != 443
                || !"m.cnr.cn".equals(page.host()) || !"/".equals(page.encodedPath())) {
            return null;
        }
        String fragment = page.encodedFragment();
        if (fragment == null || !fragment.startsWith(DETAIL_PATH + "?")) return null;
        HttpUrl route = page.newBuilder().fragment(null)
                .encodedQuery(fragment.substring(DETAIL_PATH.length() + 1)).build();
        if (!"0".equals(route.queryParameter("tabsIndex"))) return null;
        String id = route.queryParameter("id");
        return id != null && id.matches("[0-9]+") ? id : null;
    }

    static String resolve(String stationId) throws IOException {
        Request request = new Request.Builder().url(CATALOG_URL).build();
        try (Response response = NetworkClient.sharedClient().newBuilder()
                .callTimeout(8, TimeUnit.SECONDS).build().newCall(request).execute()) {
            ResponseBody body = response.body();
            if (!response.isSuccessful() || body == null) {
                throw new IOException("央广电台接口 HTTP " + response.code());
            }
            return findStream(new JSONObject(body.string()), stationId);
        } catch (JSONException error) {
            throw new IOException("央广电台列表无效", error);
        }
    }

    private static String findStream(JSONObject catalog, String stationId)
            throws IOException, JSONException {
        if (!"200".equals(catalog.optString("code"))) {
            throw new IOException("央广电台目录暂不可用");
        }
        JSONArray categories = catalog.getJSONObject("data").getJSONArray("categories");
        // Cold entry into the web player may pick the first station in this list.
        // Match the fragment's station ID, which is stable across list reordering.
        for (int category = 0; category < categories.length(); category++) {
            JSONArray stations = categories.getJSONObject(category).optJSONArray("detail");
            if (stations == null) continue;
            for (int station = 0; station < stations.length(); station++) {
                JSONObject entry = stations.getJSONObject(station);
                if (!stationId.equals(entry.optString("id"))) continue;
                String stream = hlsUrl(entry.optJSONArray("other_info11"));
                if (stream != null) return stream;
            }
        }
        throw new IOException("央广未返回电台 " + stationId + " 的直播流");
    }

    private static String hlsUrl(JSONArray streams) {
        if (streams == null) return null;
        for (int i = 0; i < streams.length(); i++) {
            JSONObject stream = streams.optJSONObject(i);
            if (stream == null) continue;
            HttpUrl url = HttpUrl.parse(stream.optString("url"));
            if (url != null && url.isHttps() && url.port() == 443
                    && url.host().endsWith(".cnr.cn") && url.encodedPath().endsWith(".m3u8")) {
                return url.toString();
            }
        }
        return null;
    }
}
