package ro.utcluj.ssatr.tracker;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;

public class CtpApiClient {
    public record LineInfo(int routeId, String line, String name, String type) {}
    public record StopInfo(int id, String name, double lat, double lon, String headsign) {}

    private final HttpClient http = HttpClient.newHttpClient();

    private String getJson(String path) throws Exception {
        String url = Config.API_BASE + path;
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .header("X-API-Key", Config.API_KEY)
                .GET()
                .build();
        HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() != 200) {
            throw new RuntimeException("HTTP " + resp.statusCode() + " pe " + path + ": " + resp.body());
        }
        return resp.body();
    }

    public List<LineInfo> fetchLines() throws Exception {
        JSONObject root = new JSONObject(getJson("/api/lines"));
        JSONArray arr = root.optJSONArray("lines");
        List<LineInfo> result = new ArrayList<>();
        if (arr == null) return result;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject obj = arr.getJSONObject(i);
            result.add(new LineInfo(
                    obj.optInt("route_id", -1),
                    obj.optString("line", "?"),
                    obj.optString("name", ""),
                    obj.optString("type", "")
            ));
        }
        return result;
    }

    public List<StopInfo> fetchStops(int routeId) throws Exception {
        JSONObject root = new JSONObject(getJson("/api/line?route_id=" + routeId));
        JSONArray dirs = root.optJSONArray("directions");
        List<StopInfo> result = new ArrayList<>();
        if (dirs == null) return result;
        for (int d = 0; d < dirs.length(); d++) {
            JSONObject dir = dirs.getJSONObject(d);
            String headsign = dir.optString("headsign", "");
            JSONArray stops = dir.optJSONArray("stops");
            if (stops == null) continue;
            for (int s = 0; s < stops.length(); s++) {
                JSONObject st = stops.getJSONObject(s);
                if (!st.isNull("lat") && !st.isNull("lon")) {
                    result.add(new StopInfo(
                            st.optInt("id", -1),
                            st.optString("name", "Statie"),
                            st.getDouble("lat"),
                            st.getDouble("lon"),
                            headsign
                    ));
                }
            }
        }
        return result;
    }
}