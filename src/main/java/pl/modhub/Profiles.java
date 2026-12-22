package pl.modhub;

import com.google.gson.*;
import net.fabricmc.loader.api.FabricLoader;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.Pattern;
import java.util.zip.*;

/** Profile modów (max 5): zapis w config/modhub-profiles.json oraz eksport/import jako krótki kod tekstowy. */
public class Profiles {
    public static final int MAX = 5;
    public static final String FABRIC_API = "P7dR8mSH";
    static final Pattern ID = Pattern.compile("[A-Za-z0-9]{8}");
    static final Pattern TAG = Pattern.compile("[0-9A-Za-z.\\-+_]{1,24}");

    public static class Entry {
        public String id, kind, title = "";
        public Entry() {}
        public Entry(String id, Kind k, String title) { this.id = id; this.kind = k.name(); this.title = title == null ? "" : title; }
        public Kind kindEnum() { try { return Kind.valueOf(kind); } catch (Exception e) { return Kind.MOD; } }
    }
    public static class Profile {
        public String name = "", mc = "", loader = "";
        public List<Entry> items = new ArrayList<>();
        public int count(Kind k) { int n = 0; for (Entry e : items) if (e.kindEnum() == k) n++; return n; }
    }
    public static class Data {
        public String active = "";
        public List<Profile> profiles = new ArrayList<>();
    }

    private static Data data;
    static Path file() { return FabricLoader.getInstance().getConfigDir().resolve("modhub-profiles.json"); }

    public static synchronized Data get() {
        if (data == null) {
            try { data = new Gson().fromJson(Files.readString(file()), Data.class); } catch (Exception ignored) {}
            if (data == null || data.profiles == null) data = new Data();
            if (data.active == null) data.active = "";
        }
        return data;
    }

    public static synchronized void save() {
        try { Files.writeString(file(), new GsonBuilder().setPrettyPrinting().create().toJson(get())); } catch (Exception ignored) {}
    }

    public static String cleanName(String s) {
        s = s == null ? "" : s.replaceAll("\\p{Cntrl}", "").trim();
        if (s.length() > 32) s = s.substring(0, 32).trim();
        return s.isEmpty() ? "Profil" : s;
    }

    public static String uniqueName(String base) {
        String n = cleanName(base);
        String cand = n;
        int i = 2;
        while (true) {
            final String c = cand;
            if (get().profiles.stream().noneMatch(p -> p.name.equalsIgnoreCase(c))) return cand;
            cand = n + " (" + i++ + ")";
        }
    }

    // ---------- kod profilu ----------
    static char letter(Kind k) { return k.name().charAt(0); } // M, P, S

    static Kind ofLetter(char c) {
        for (Kind k : Kind.values()) if (letter(k) == c) return k;
        return null;
    }

    /** Kod zawiera tylko ID projektów Modrinth (bez adresów i plików): "MH1:" + skompresowany tekst w base64. */
    public static String export(Profile p) {
        StringBuilder sb = new StringBuilder("MH1\n").append(cleanName(p.name)).append('\n')
                .append(p.mc).append('\n').append(p.loader);
        for (Entry e : p.items) sb.append('\n').append(letter(e.kindEnum())).append(':').append(e.id);
        byte[] raw = sb.toString().getBytes(StandardCharsets.UTF_8);
        Deflater d = new Deflater(9, true);
        d.setInput(raw);
        d.finish();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[1024];
        while (!d.finished()) out.write(buf, 0, d.deflate(buf));
        d.end();
        return "MH1:" + Base64.getUrlEncoder().withoutPadding().encodeToString(out.toByteArray());
    }

    static String tag(String s) { return TAG.matcher(s).matches() ? s : "?"; }

    public static Profile decode(String code) {
        String c = code == null ? "" : code.replaceAll("\\s+", "");
        if (!c.startsWith("MH1:")) throw new IllegalArgumentException("to nie jest kod Mod Hub (brak „MH1:” na początku)");
        byte[] comp;
        try { comp = Base64.getUrlDecoder().decode(c.substring(4)); }
        catch (IllegalArgumentException e) { throw new IllegalArgumentException("kod jest uszkodzony"); }
        String text = inflate(comp);
        String[] ln = text.split("\n");
        if (ln.length < 4 || !ln[0].equals("MH1")) throw new IllegalArgumentException("kod jest uszkodzony");
        Profile p = new Profile();
        p.name = cleanName(ln[1]);
        p.mc = tag(ln[2]);
        p.loader = tag(ln[3]);
        Set<String> seen = new HashSet<>();
        for (int i = 4; i < ln.length && p.items.size() < 150; i++) {
            String l = ln[i];
            if (l.length() != 10 || l.charAt(1) != ':') continue;
            Kind k = ofLetter(l.charAt(0));
            String id = l.substring(2);
            if (k == null || !ID.matcher(id).matches() || !seen.add(id)) continue;
            p.items.add(new Entry(id, k, ""));
        }
        if (p.items.isEmpty()) throw new IllegalArgumentException("kod nie zawiera żadnych pozycji");
        return p;
    }

    static String inflate(byte[] comp) {
        try {
            Inflater inf = new Inflater(true);
            inf.setInput(comp);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[2048];
            while (!inf.finished()) {
                int n = inf.inflate(buf);
                if (n == 0 && (inf.needsInput() || inf.needsDictionary())) break;
                out.write(buf, 0, n);
                if (out.size() > 32768) throw new IllegalArgumentException("kod jest zbyt duży");
            }
            inf.end();
            return out.toString(StandardCharsets.UTF_8);
        } catch (DataFormatException e) {
            throw new IllegalArgumentException("kod jest uszkodzony");
        }
    }
}
