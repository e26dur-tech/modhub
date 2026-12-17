package pl.modhub;

import com.google.gson.*;
import net.fabricmc.loader.api.FabricLoader;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.*;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;

public class ModrinthApi {
    static final HttpClient HTTP = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build();
    static final String BASE = "https://api.modrinth.com/v2";

    public record Hit(String slug, String title, String desc, int downloads, String iconUrl) {}
    public record Scan(List<Item> items, String error) {}

    /** Zainstalowany plik (mod / resource pack / shader), rozpoznany po sumie SHA-1 w Modrinth. */
    public static class Item {
        public Path path;
        public String file, hash, projectId, title, iconUrl, versionId, versionName, newName, note;
        public int noteColor;
        public boolean disabled;
        public JsonObject newer;
        public String name() {
            if (title != null) return title;
            return file.endsWith(".disabled") ? file.substring(0, file.length() - 9) : file;
        }
    }

    static String enc(String s) { return URLEncoder.encode(s, StandardCharsets.UTF_8); }
    static HttpRequest.Builder rb(String url) {
        return HttpRequest.newBuilder(URI.create(url)).header("User-Agent", "ModHub/1.0 (fabric mod)");
    }
    static HttpRequest req(String url) { return rb(url).build(); }
    static JsonElement json(String url) throws Exception {
        var r = HTTP.send(req(url), BodyHandlers.ofString());
        if (r.statusCode() >= 400) throw new IOException("HTTP " + r.statusCode());
        return JsonParser.parseString(r.body());
    }
    static JsonElement post(String url, JsonElement body) throws Exception {
        var r = HTTP.send(rb(url).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build(), BodyHandlers.ofString());
        if (r.statusCode() >= 400) throw new IOException("HTTP " + r.statusCode());
        return JsonParser.parseString(r.body());
    }
    static JsonArray arr(Collection<String> c) { JsonArray a = new JsonArray(); for (String s : c) a.add(s); return a; }

    // ---------- wyszukiwanie ----------
    public static List<Hit> search(String q, int offset, int limit, Kind kind) throws Exception {
        var c = ModHubConfig.get();
        StringBuilder f = new StringBuilder("[[\"project_type:" + kind.type + "\"],[\"versions:" + c.gameVersion() + "\"]");
        if (kind == Kind.MOD) f.append(",[\"categories:").append(c.loader).append("\"]");
        f.append("]");
        var o = json(BASE + "/search?query=" + enc(q) + "&limit=" + limit + "&offset=" + offset
                + "&index=" + (q.isBlank() ? "downloads" : "relevance") + "&facets=" + enc(f.toString())).getAsJsonObject();
        List<Hit> out = new ArrayList<>();
        for (var e : o.getAsJsonArray("hits")) {
            var h = e.getAsJsonObject();
            out.add(new Hit(h.get("slug").getAsString(), h.get("title").getAsString(), h.get("description").getAsString(),
                    h.get("downloads").getAsInt(), iconOf(h)));
        }
        return out;
    }

    static String iconOf(JsonObject o) {
        return o.has("icon_url") && !o.get("icon_url").isJsonNull() ? o.get("icon_url").getAsString() : null;
    }

    // ---------- instalacja ----------
    static boolean alreadyInstalled(String slug, Kind kind) {
        String s = slug.toLowerCase().replace("-", "");
        for (String n : ModManager.list(kind))
            if (n.toLowerCase().replace("-", "").contains(s)) return true;
        return false;
    }

    static JsonObject latestVersion(String idOrSlug, Kind kind) throws Exception {
        var c = ModHubConfig.get();
        String url = BASE + "/project/" + enc(idOrSlug) + "/version?game_versions=" + enc("[\"" + c.gameVersion() + "\"]")
                + (kind == Kind.MOD ? "&loaders=" + enc("[\"" + c.loader + "\"]") : "");
        var vs = json(url).getAsJsonArray();
        if (vs.isEmpty()) throw new IOException("Brak wersji dla " + c.gameVersion());
        return vs.get(0).getAsJsonObject();
    }

    /** Pobiera główny plik danej wersji do właściwego folderu. Zwraca nazwę pliku. */
    public static String download(JsonObject ver, Kind kind) throws Exception {
        var files = ver.getAsJsonArray("files");
        JsonObject file = files.get(0).getAsJsonObject();
        for (var f : files) if (f.getAsJsonObject().get("primary").getAsBoolean()) { file = f.getAsJsonObject(); break; }
        String name = file.get("filename").getAsString();
        Path dest = kind.dir().resolve(name);
        Files.createDirectories(dest.getParent());
        if (!Files.exists(dest)) HTTP.send(req(file.get("url").getAsString()), BodyHandlers.ofFile(dest));
        return name;
    }

    public static List<String> install(String idOrSlug, int depth, Kind kind) throws Exception {
        List<String> done = new ArrayList<>();
        if (alreadyInstalled(idOrSlug, kind)) return done;
        var c = ModHubConfig.get();
        var ver = latestVersion(idOrSlug, kind);
        done.add(download(ver, kind));
        if (kind == Kind.MOD && c.autoDependencies && depth < 2) {
            for (var d : ver.getAsJsonArray("dependencies")) {
                var o = d.getAsJsonObject();
                if (!"required".equals(o.get("dependency_type").getAsString()) || o.get("project_id").isJsonNull()) continue;
                String pid = o.get("project_id").getAsString();
                if (pid.equals("P7dR8mSH") && FabricLoader.getInstance().isModLoaded("fabric-api")) continue;
                try { done.addAll(install(pid, depth + 1, Kind.MOD)); } catch (Exception ignored) {}
            }
        }
        return done;
    }

    // ---------- zainstalowane + aktualizacje ----------
    static String sha1(Path p) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-1");
        try (InputStream in = Files.newInputStream(p)) {
            byte[] buf = new byte[65536];
            int r;
            while ((r = in.read(buf)) > 0) md.update(buf, 0, r);
        }
        return HexFormat.of().formatHex(md.digest());
    }

    public static Scan scan(Kind kind) {
        List<Item> items = new ArrayList<>();
        for (String n : ModManager.list(kind)) {
            Item it = new Item();
            it.file = n;
            it.path = kind.dir().resolve(n);
            it.disabled = n.endsWith(".disabled");
            try { it.hash = sha1(it.path); } catch (Exception ignored) {}
            items.add(it);
        }
        try {
            List<String> hashes = new ArrayList<>();
            for (Item it : items) if (it.hash != null) hashes.add(it.hash);
            if (hashes.isEmpty()) return new Scan(items, null);

            JsonObject b = new JsonObject();
            b.add("hashes", arr(hashes));
            b.addProperty("algorithm", "sha1");
            JsonObject map = post(BASE + "/version_files", b).getAsJsonObject();

            Set<String> pids = new LinkedHashSet<>();
            List<String> known = new ArrayList<>();
            for (Item it : items) {
                if (it.hash == null || !map.has(it.hash)) continue;
                JsonObject o = map.getAsJsonObject(it.hash);
                it.projectId = o.get("project_id").getAsString();
                it.versionId = o.get("id").getAsString();
                it.versionName = o.get("version_number").getAsString();
                pids.add(it.projectId);
                known.add(it.hash);
            }
            if (pids.isEmpty()) return new Scan(items, null);

            Map<String, JsonObject> pm = new HashMap<>();
            for (var p : json(BASE + "/projects?ids=" + enc(arr(pids).toString())).getAsJsonArray())
                pm.put(p.getAsJsonObject().get("id").getAsString(), p.getAsJsonObject());
            for (Item it : items) {
                var p = it.projectId == null ? null : pm.get(it.projectId);
                if (p != null) { it.title = p.get("title").getAsString(); it.iconUrl = iconOf(p); }
            }

            var c = ModHubConfig.get();
            JsonObject ub = new JsonObject();
            ub.add("hashes", arr(known));
            ub.addProperty("algorithm", "sha1");
            if (kind == Kind.MOD) ub.add("loaders", arr(List.of(c.loader)));
            ub.add("game_versions", arr(List.of(c.gameVersion())));
            JsonObject up = post(BASE + "/version_files/update", ub).getAsJsonObject();
            for (Item it : items) {
                if (it.projectId == null || !up.has(it.hash)) continue;
                JsonObject n = up.getAsJsonObject(it.hash);
                if (!n.get("id").getAsString().equals(it.versionId)) {
                    it.newer = n;
                    it.newName = n.get("version_number").getAsString();
                }
            }
            return new Scan(items, null);
        } catch (Exception e) {
            return new Scan(items, e.getMessage());
        }
    }
}
