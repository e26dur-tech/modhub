package pl.modhub;

import com.google.gson.*;
import net.fabricmc.loader.api.FabricLoader;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.*;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

public class ModrinthApi {
    static final HttpClient HTTP = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build();
    public record Hit(String slug, String title, String desc, int downloads, String iconUrl) {}

    static String enc(String s) { return URLEncoder.encode(s, StandardCharsets.UTF_8); }
    static HttpRequest req(String url) {
        return HttpRequest.newBuilder(URI.create(url)).header("User-Agent", "ModHub/1.0 (fabric mod)").build();
    }
    static JsonElement json(String url) throws Exception {
        var r = HTTP.send(req(url), BodyHandlers.ofString());
        if (r.statusCode() >= 400) throw new IOException("HTTP " + r.statusCode());
        return JsonParser.parseString(r.body());
    }

    public static List<Hit> search(String q, int offset, int limit) throws Exception {
        var c = ModHubConfig.get();
        String facets = "[[\"project_type:mod\"],[\"versions:" + c.gameVersion() + "\"],[\"categories:" + c.loader + "\"]]";
        var o = json("https://api.modrinth.com/v2/search?query=" + enc(q) + "&limit=" + limit + "&offset=" + offset
                + "&index=" + (q.isBlank() ? "downloads" : "relevance") + "&facets=" + enc(facets)).getAsJsonObject();
        List<Hit> out = new ArrayList<>();
        for (var e : o.getAsJsonArray("hits")) {
            var h = e.getAsJsonObject();
            String icon = h.has("icon_url") && !h.get("icon_url").isJsonNull() ? h.get("icon_url").getAsString() : null;
            out.add(new Hit(h.get("slug").getAsString(), h.get("title").getAsString(),
                    h.get("description").getAsString(), h.get("downloads").getAsInt(), icon));
        }
        return out;
    }

    static boolean alreadyInstalled(String slug) {
        String s = slug.toLowerCase().replace("-", "");
        for (String n : ModManager.list())
            if (n.toLowerCase().replace("-", "").contains(s)) return true;
        return false;
    }

    /** Instaluje mod (i wymagane zależności). Zwraca nazwy pobranych plików. */
    public static List<String> install(String idOrSlug, int depth) throws Exception {
        List<String> done = new ArrayList<>();
        if (alreadyInstalled(idOrSlug)) return done;
        var c = ModHubConfig.get();
        var vs = json("https://api.modrinth.com/v2/project/" + enc(idOrSlug) + "/version?game_versions="
                + enc("[\"" + c.gameVersion() + "\"]") + "&loaders=" + enc("[\"" + c.loader + "\"]")).getAsJsonArray();
        if (vs.isEmpty()) throw new IOException("Brak wersji dla " + c.loader + " " + c.gameVersion());
        var ver = vs.get(0).getAsJsonObject();
        var files = ver.getAsJsonArray("files");
        JsonObject file = files.get(0).getAsJsonObject();
        for (var f : files) if (f.getAsJsonObject().get("primary").getAsBoolean()) { file = f.getAsJsonObject(); break; }
        String name = file.get("filename").getAsString();
        Path dest = ModManager.dir().resolve(name);
        Files.createDirectories(dest.getParent());
        if (!Files.exists(dest)) HTTP.send(req(file.get("url").getAsString()), BodyHandlers.ofFile(dest));
        done.add(name);
        if (c.autoDependencies && depth < 2) {
            for (var d : ver.getAsJsonArray("dependencies")) {
                var o = d.getAsJsonObject();
                if (!"required".equals(o.get("dependency_type").getAsString()) || o.get("project_id").isJsonNull()) continue;
                String pid = o.get("project_id").getAsString();
                if (pid.equals("P7dR8mSH") && FabricLoader.getInstance().isModLoaded("fabric-api")) continue;
                try { done.addAll(install(pid, depth + 1)); } catch (Exception ignored) {}
            }
        }
        return done;
    }
}
