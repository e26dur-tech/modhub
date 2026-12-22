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
    public record Page(List<Hit> hits, int total) {}
    public record Proj(String id, String slug, String title, String iconUrl, String type) {}

    /** Szczegóły projektu do podglądu. */
    public static class Detail {
        public String title = "", desc = "", body = "", author = "", license = "", versionName = "", iconUrl, error;
        public int downloads, followers;
        public List<String> categories = new ArrayList<>(), versions = new ArrayList<>(), deps = new ArrayList<>();
    }

    /** Zainstalowany plik (mod / resource pack / shader), rozpoznany po sumie SHA-1 w Modrinth. */
    public static class Item {
        public Path path;
        public String file, hash, projectId, title, iconUrl, versionId, versionName, newName, note;
        public int noteColor;
        public boolean disabled;
        public Set<String> requires = new HashSet<>(); // wymagane zależności (id projektów)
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
    public static Page search(String q, int offset, int limit, Kind kind, String sort, String category) throws Exception {
        var c = ModHubConfig.get();
        StringBuilder f = new StringBuilder("[[\"project_type:" + kind.type + "\"],[\"versions:" + c.gameVersion() + "\"]");
        if (kind == Kind.MOD) f.append(",[\"categories:").append(c.loader).append("\"]");
        if (category != null && !category.isEmpty()) f.append(",[\"categories:").append(category).append("\"]");
        f.append("]");
        String index = (sort == null || sort.isEmpty()) ? (q.isBlank() ? "downloads" : "relevance") : sort;
        var o = json(BASE + "/search?query=" + enc(q) + "&limit=" + limit + "&offset=" + offset
                + "&index=" + index + "&facets=" + enc(f.toString())).getAsJsonObject();
        List<Hit> out = new ArrayList<>();
        for (var e : o.getAsJsonArray("hits")) {
            var h = e.getAsJsonObject();
            out.add(new Hit(h.get("slug").getAsString(), h.get("title").getAsString(), h.get("description").getAsString(),
                    h.get("downloads").getAsInt(), iconOf(h)));
        }
        return new Page(out, o.get("total_hits").getAsInt());
    }

    static String str(JsonObject o, String k) {
        return o.has(k) && !o.get(k).isJsonNull() ? o.get(k).getAsString() : "";
    }

    static String clean(String md) {
        String s = md.replaceAll("!\\[[^\\]]*\\]\\([^)]*\\)", "")
                .replaceAll("\\[([^\\]]*)\\]\\([^)]*\\)", "$1")
                .replaceAll("<[^>]+>", " ")
                .replaceAll("https?://\\S+", "")
                .replaceAll("[#*_`>~|]", "")
                .replaceAll("\\s+", " ").trim();
        return s.length() > 900 ? s.substring(0, 900) + "…" : s;
    }

    /** Pobiera opis, statystyki i wymagane zależności projektu (do podglądu przed instalacją). */
    public static Detail detail(String slug, Kind kind) {
        Detail d = new Detail();
        try {
            var p = json(BASE + "/project/" + enc(slug)).getAsJsonObject();
            d.title = str(p, "title");
            d.desc = str(p, "description");
            d.body = clean(str(p, "body"));
            d.downloads = p.get("downloads").getAsInt();
            d.followers = p.get("followers").getAsInt();
            d.iconUrl = iconOf(p);
            for (var e : p.getAsJsonArray("categories")) d.categories.add(e.getAsString());
            var gv = p.getAsJsonArray("game_versions");
            for (int i = Math.max(0, gv.size() - 5); i < gv.size(); i++) d.versions.add(gv.get(i).getAsString());
            if (p.has("license") && p.get("license").isJsonObject()) {
                var l = p.getAsJsonObject("license");
                d.license = !str(l, "name").isEmpty() ? str(l, "name") : str(l, "id");
            }
            String pid = p.get("id").getAsString();
            try {
                for (var m : json(BASE + "/project/" + pid + "/members").getAsJsonArray()) {
                    var mo = m.getAsJsonObject();
                    String name = mo.getAsJsonObject("user").get("username").getAsString();
                    if (d.author.isEmpty()) d.author = name;
                    if ("Owner".equalsIgnoreCase(str(mo, "role"))) { d.author = name; break; }
                }
            } catch (Exception ignored) {}
            try {
                var ver = latestVersion(slug, kind);
                d.versionName = str(ver, "version_number");
                List<String> ids = new ArrayList<>();
                for (var x : ver.getAsJsonArray("dependencies")) {
                    var o = x.getAsJsonObject();
                    if ("required".equals(str(o, "dependency_type")) && o.has("project_id") && !o.get("project_id").isJsonNull())
                        ids.add(o.get("project_id").getAsString());
                }
                if (!ids.isEmpty())
                    for (var x : json(BASE + "/projects?ids=" + enc(arr(ids).toString())).getAsJsonArray())
                        d.deps.add(str(x.getAsJsonObject(), "title"));
            } catch (Exception e) { d.error = e.getMessage(); }
        } catch (Exception e) { d.error = e.getMessage(); }
        return d;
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
        for (var e : json(url).getAsJsonArray()) {
            var v = e.getAsJsonObject();
            if (compatible(v, kind)) return v;
        }
        throw new IOException("Brak wersji dla " + (kind == Kind.MOD ? c.loader + " " : "") + c.gameVersion());
    }

    static boolean has(JsonObject v, String key, String val) {
        if (!v.has(key) || !v.get(key).isJsonArray()) return false;
        for (var e : v.getAsJsonArray(key)) if (e.getAsString().equalsIgnoreCase(val)) return true;
        return false;
    }

    /** Wersja musi pasować do wersji MC, a dla modów także do loadera (Fabric). */
    static boolean compatible(JsonObject v, Kind kind) {
        var c = ModHubConfig.get();
        return has(v, "game_versions", c.gameVersion()) && (kind != Kind.MOD || has(v, "loaders", c.loader));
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

    /** Informacje o projektach po ID (tytuł, ikona, typ). */
    public static Map<String, Proj> projects(Collection<String> ids) throws Exception {
        Map<String, Proj> m = new HashMap<>();
        List<String> all = new ArrayList<>(ids);
        for (int i = 0; i < all.size(); i += 50) {
            var sub = all.subList(i, Math.min(all.size(), i + 50));
            var res = json(BASE + "/projects?ids=" + enc(arr(sub).toString())).getAsJsonArray();
            for (var x : res) {
                var o = x.getAsJsonObject();
                m.put(str(o, "id"), new Proj(str(o, "id"), str(o, "slug"), str(o, "title"), iconOf(o), str(o, "project_type")));
            }
        }
        return m;
    }

    /** Instaluje projekt po ID, pomijając to, co już jest (have = ID zainstalowanych projektów). */
    public static List<String> installById(String id, Kind kind, Set<String> have, int depth) throws Exception {
        List<String> done = new ArrayList<>();
        if (have.contains(id)) return done;
        var ver = latestVersion(id, kind);
        done.add(download(ver, kind));
        have.add(id);
        if (kind == Kind.MOD && ModHubConfig.get().autoDependencies && depth < 3) {
            for (var d : ver.getAsJsonArray("dependencies")) {
                var o = d.getAsJsonObject();
                if (!"required".equals(str(o, "dependency_type")) || !o.has("project_id") || o.get("project_id").isJsonNull()) continue;
                String pid = o.get("project_id").getAsString();
                if (pid.equals(Profiles.FABRIC_API) && FabricLoader.getInstance().isModLoaded("fabric-api")) continue;
                if (have.contains(pid)) continue;
                try { done.addAll(installById(pid, Kind.MOD, have, depth + 1)); } catch (Exception ignored) {}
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
                if (o.has("dependencies"))
                    for (var d : o.getAsJsonArray("dependencies")) {
                        var dd = d.getAsJsonObject();
                        if ("required".equals(str(dd, "dependency_type")) && dd.has("project_id") && !dd.get("project_id").isJsonNull())
                            it.requires.add(dd.get("project_id").getAsString());
                    }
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
                if (!n.get("id").getAsString().equals(it.versionId) && compatible(n, kind)) {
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
