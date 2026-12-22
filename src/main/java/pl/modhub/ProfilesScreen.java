package pl.modhub;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.ConfirmScreen;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import org.lwjgl.glfw.GLFW;
import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/** Profile modów: zapis obecnych, przełączanie, eksport/import kodu. */
public class ProfilesScreen extends Screen {
    enum View { LIST, IMPORT }
    enum RS { HAVE_ON, HAVE_OFF, MISSING, LOADING, DONE, ERROR }

    static class Row {
        ModrinthApi.Proj proj;
        Kind kind;
        volatile RS st;
        volatile String note = "";
    }

    static class Plan {
        List<ModrinthApi.Item> enable = new ArrayList<>(), disable = new ArrayList<>();
        List<Profiles.Entry> missing = new ArrayList<>();
        Map<Kind, Set<String>> have = new EnumMap<>(Kind.class);
        int unknown;
    }

    static final int RP = 26, LY = 62, IY = 84, IP = 36;

    final ModHubScreen hub;
    View view = View.LIST;
    int left, pw, per = 3, scroll = 0;
    String nameTyped = "", codeTyped = "", importName = "";
    volatile String status = "";
    volatile int statusColor = ModHubScreen.WHITE;
    volatile boolean busy = false;
    volatile List<Row> rows = List.of();
    Profiles.Profile imported;
    final Map<Kind, Set<String>> have = new ConcurrentHashMap<>();
    TextFieldWidget nameBox, codeBox, impNameBox;

    public ProfilesScreen(ModHubScreen hub) { super(Text.literal("Profile")); this.hub = hub; }

    void refresh() { MinecraftClient.getInstance().execute(this::clearAndInit); }
    void setStatus(String t, int c) { status = t; statusColor = c; }

    ButtonWidget btn(Text t, int x, int y, int w, Runnable r) {
        ButtonWidget b = ButtonWidget.builder(t, bb -> r.run()).dimensions(x, y, w, 20).build();
        addDrawableChild(b);
        return b;
    }

    String trim(String s, int w) { return textRenderer.trimToWidth(s, Math.max(10, w)); }

    void ask(String title, String msg, String yes, Runnable onYes) {
        MinecraftClient mc = MinecraftClient.getInstance();
        mc.setScreen(new ConfirmScreen(ok -> { mc.setScreen(this); if (ok) onYes.run(); },
                Text.literal(title), Text.literal(msg), Text.literal(yes), Text.literal("Anuluj")));
    }

    @Override
    protected void init() {
        pw = Math.min(width - 24, 360);
        left = (width - pw) / 2;
        int tw = (pw - 12) / 4;
        String[] names = {"Szukaj", "Zainstalowane", "Profile", "Config"};
        ModHubScreen.Mode[] modes = {ModHubScreen.Mode.SEARCH, ModHubScreen.Mode.INSTALLED, null, ModHubScreen.Mode.CONFIG};
        for (int i = 0; i < 4; i++) {
            ModHubScreen.Mode mm = modes[i];
            ButtonWidget b = btn(Text.literal(names[i]), left + i * (tw + 4), 8, tw, () -> {
                if (mm != null) { hub.mode = mm; MinecraftClient.getInstance().setScreen(hub); }
            });
            b.active = mm != null;
        }
        if (view == View.LIST) initList(); else initImport();
    }

    // ================= LISTA PROFILI =================
    void initList() {
        var d = Profiles.get();
        nameBox = new TextFieldWidget(textRenderer, left, 34, pw - 134, 20, Text.empty());
        nameBox.setMaxLength(32);
        nameBox.setPlaceholder(Text.literal("Nazwa nowego profilu"));
        nameBox.setChangedListener(t -> nameTyped = t);
        nameBox.setText(nameTyped);
        addDrawableChild(nameBox);
        ButtonWidget add = btn(Text.literal("+ Zapisz obecne"), left + pw - 130, 34, 130, this::saveCurrent);
        add.active = !busy && d.profiles.size() < Profiles.MAX;

        var ps = d.profiles;
        for (int i = 0; i < ps.size(); i++) {
            var p = ps.get(i);
            int y = LY + i * RP, bx = left + pw - 150;
            ButtonWidget sw = btn(Text.literal("Przełącz"), bx, y + 2, 56, () -> switchTo(p));
            sw.active = !busy;
            btn(Text.literal("Eksport"), bx + 60, y + 2, 48, () -> exportCode(p));
            btn(Text.literal("Usuń").formatted(Formatting.RED), bx + 112, y + 2, 34, () -> deleteProfile(p));
        }
        btn(Text.literal("Importuj kod"), left, height - 28, 100, () -> { view = View.IMPORT; scroll = 0; clearAndInit(); });
        btn(Text.literal("Zamknij"), left + pw - 70, height - 28, 70, hub::close);
    }

    void saveCurrent() {
        if (busy) return;
        var d = Profiles.get();
        String name = Profiles.uniqueName(nameTyped.isBlank() ? "Profil " + (d.profiles.size() + 1) : nameTyped);
        busy = true;
        setStatus("Zapisuję obecne mody, tekstury i shadery…", ModHubScreen.WHITE);
        clearAndInit();
        CompletableFuture.runAsync(() -> {
            var cfg = ModHubConfig.get();
            Profiles.Profile p = new Profiles.Profile();
            p.name = name;
            p.mc = cfg.gameVersion();
            p.loader = cfg.loader;
            String err = null;
            for (Kind k : Kind.values()) {
                var sc = hub.scans.get(k);
                if (sc == null) { sc = ModrinthApi.scan(k); hub.scans.put(k, sc); }
                if (sc.error() != null) err = sc.error();
                for (var it : sc.items()) {
                    if (it.projectId == null) continue;
                    if (k == Kind.MOD && it.disabled) continue;
                    p.items.add(new Profiles.Entry(it.projectId, k, it.title));
                }
            }
            if (p.items.isEmpty()) {
                setStatus(err != null ? "✖ Nie udało się odczytać plików: " + err : "✖ Brak plików rozpoznanych w Modrinth do zapisania", ModHubScreen.RED);
            } else {
                d.profiles.add(p);
                d.active = p.name;
                Profiles.save();
                nameTyped = "";
                setStatus("✔ Zapisano profil „" + p.name + "” (" + p.items.size() + " pozycji)", ModHubScreen.GREEN);
            }
            busy = false;
            refresh();
        });
    }

    void exportCode(Profiles.Profile p) {
        String code = Profiles.export(p);
        long w = MinecraftClient.getInstance().getWindow().getHandle();
        GLFW.glfwSetClipboardString(w, code);
        setStatus("✔ Skopiowano kod profilu „" + p.name + "” (" + code.length() + " znaków) — wyślij go komuś", ModHubScreen.GREEN);
    }

    void deleteProfile(Profiles.Profile p) {
        ask("Usunąć profil „" + p.name + "”?", "Usunie tylko zapisany zestaw. Pliki modów zostają bez zmian.", "Usuń", () -> {
            var d = Profiles.get();
            d.profiles.remove(p);
            if (p.name.equals(d.active)) d.active = "";
            Profiles.save();
            setStatus("Usunięto profil „" + p.name + "”", ModHubScreen.GRAY);
            clearAndInit();
        });
    }

    // ================= PRZEŁĄCZANIE =================
    static boolean isSelf(ModrinthApi.Item it) { return it.file.toLowerCase().startsWith("modhub"); }

    Plan buildPlan(Profiles.Profile p) throws Exception {
        Plan pl = new Plan();
        Set<String> keep = new HashSet<>();
        for (var e : p.items) if (e.kindEnum() == Kind.MOD) keep.add(e.id);
        keep.add(Profiles.FABRIC_API);

        Map<Kind, ModrinthApi.Scan> sc = new EnumMap<>(Kind.class);
        for (Kind k : Kind.values()) {
            boolean need = k == Kind.MOD || p.items.stream().anyMatch(e -> e.kindEnum() == k);
            if (!need) continue;
            var s = ModrinthApi.scan(k);
            if (s.error() != null) throw new IOException("nie udało się odczytać plików (" + k.label + "): " + s.error());
            sc.put(k, s);
            hub.scans.put(k, s);
            Set<String> h = new HashSet<>();
            for (var it : s.items()) if (it.projectId != null) h.add(it.projectId);
            pl.have.put(k, h);
        }
        for (var e : p.items) if (!pl.have.get(e.kindEnum()).contains(e.id)) pl.missing.add(e);

        // brakujące mody mogą wymagać bibliotek, które już leżą (nie wolno ich wyłączyć)
        for (var e : pl.missing) {
            if (e.kindEnum() != Kind.MOD) continue;
            try {
                var ver = ModrinthApi.latestVersion(e.id, Kind.MOD);
                for (var x : ver.getAsJsonArray("dependencies")) {
                    var o = x.getAsJsonObject();
                    if ("required".equals(ModrinthApi.str(o, "dependency_type")) && o.has("project_id") && !o.get("project_id").isJsonNull())
                        keep.add(o.get("project_id").getAsString());
                }
            } catch (Exception ignored) {}
        }

        var items = sc.get(Kind.MOD).items();
        boolean changed = true;
        while (changed) {
            changed = false;
            for (var it : items)
                if (it.projectId != null && keep.contains(it.projectId)) changed |= keep.addAll(it.requires);
        }
        Set<String> active = new HashSet<>();
        for (var it : items) if (it.projectId != null && !it.disabled) active.add(it.projectId);
        for (var it : items) {
            if (isSelf(it)) continue;
            if (it.projectId == null) { if (!it.disabled) pl.unknown++; continue; }
            if (keep.contains(it.projectId)) {
                if (it.disabled && !active.contains(it.projectId)) { pl.enable.add(it); active.add(it.projectId); }
            } else if (!it.disabled) {
                pl.disable.add(it);
            }
        }
        return pl;
    }

    void switchTo(Profiles.Profile p) {
        if (busy) return;
        busy = true;
        setStatus("Sprawdzam, co trzeba zmienić…", ModHubScreen.WHITE);
        clearAndInit();
        CompletableFuture.runAsync(() -> {
            try {
                Plan pl = buildPlan(p);
                busy = false;
                MinecraftClient.getInstance().execute(() -> {
                    if (pl.enable.isEmpty() && pl.disable.isEmpty() && pl.missing.isEmpty()) {
                        Profiles.get().active = p.name;
                        Profiles.save();
                        setStatus("✔ Profil „" + p.name + "” jest już zastosowany — nic do zmiany", ModHubScreen.GREEN);
                        clearAndInit();
                        return;
                    }
                    var cfg = ModHubConfig.get();
                    String warn = (!p.mc.isEmpty() && !p.mc.equals(cfg.gameVersion()) ? " UWAGA: profil z Minecrafta " + p.mc + ", a masz " + cfg.gameVersion() + "." : "")
                            + (!p.loader.isEmpty() && !p.loader.equalsIgnoreCase(cfg.loader) ? " Inny loader: " + p.loader + "." : "");
                    String msg = "Włączy: " + pl.enable.size() + ", wyłączy: " + pl.disable.size() + ", pobierze: " + pl.missing.size() + "."
                            + (pl.unknown > 0 ? " Mody spoza Modrinth (" + pl.unknown + ") zostają bez zmian." : "")
                            + " Zmiany w działających modach wejdą w życie po zamknięciu gry." + warn;
                    ask("Przełączyć na profil „" + p.name + "”?", msg, "Przełącz", () -> applyPlan(p, pl));
                });
            } catch (Exception e) {
                busy = false;
                setStatus("✖ " + e.getMessage(), ModHubScreen.RED);
                refresh();
            }
        });
    }

    void applyPlan(Profiles.Profile p, Plan pl) {
        busy = true;
        clearAndInit();
        CompletableFuture.runAsync(() -> {
            int queued = 0, on = 0, off = 0, ok = 0, fail = 0, n = 0;
            for (var it : pl.enable) {
                String f = it.file.endsWith(".disabled") ? it.file.substring(0, it.file.length() - 9) : it.file;
                Path to = it.path.resolveSibling(f);
                if (!ModManager.rename(it.path, to, false)) queued++;
                on++;
            }
            for (var it : pl.disable) {
                Path to = it.path.resolveSibling(it.file + ".disabled");
                if (!ModManager.rename(it.path, to, false)) queued++;
                off++;
            }
            for (var e : pl.missing) {
                n++;
                setStatus("Pobieram " + n + "/" + pl.missing.size() + "…", ModHubScreen.WHITE);
                try {
                    ModrinthApi.installById(e.id, e.kindEnum(), pl.have.get(e.kindEnum()), 0);
                    ok++;
                } catch (Exception ex) { fail++; }
            }
            for (Kind k : Kind.values()) hub.scans.remove(k);
            Profiles.get().active = p.name;
            Profiles.save();
            setStatus("✔ Profil „" + p.name + "”: włączono " + on + ", wyłączono " + off + ", pobrano " + ok
                    + (fail > 0 ? ", błędy: " + fail : "") + (queued > 0 ? " (" + queued + " zmian po zamknięciu gry)" : "")
                    + " — zrestartuj grę", fail > 0 ? ModHubScreen.YELLOW : ModHubScreen.GREEN);
            busy = false;
            refresh();
        });
    }

    // ================= IMPORT =================
    void initImport() {
        per = Math.max(2, Math.min(8, (height - 48 - IY) / IP));
        codeBox = new TextFieldWidget(textRenderer, left, 34, pw - 176, 20, Text.empty());
        codeBox.setMaxLength(8000);
        codeBox.setPlaceholder(Text.literal("Wklej kod profilu (MH1:…)"));
        codeBox.setChangedListener(t -> codeTyped = t);
        codeBox.setText(codeTyped);
        addDrawableChild(codeBox);
        btn(Text.literal("Wklej"), left + pw - 172, 34, 80, () -> {
            long w = MinecraftClient.getInstance().getWindow().getHandle();
            String c = GLFW.glfwGetClipboardString(w);
            if (c != null) { codeTyped = c.trim(); clearAndInit(); }
        });
        ButtonWidget load = btn(Text.literal("Wczytaj"), left + pw - 88, 34, 88, this::loadImport);
        load.active = !busy;

        impNameBox = new TextFieldWidget(textRenderer, left, 58, pw, 20, Text.empty());
        impNameBox.setMaxLength(32);
        impNameBox.setPlaceholder(Text.literal("Nazwa profilu (opcjonalnie)"));
        impNameBox.setChangedListener(t -> importName = t);
        impNameBox.setText(importName);
        addDrawableChild(impNameBox);

        var list = rows;
        int from = Math.max(0, Math.min(scroll, list.size() - per));
        for (int i = from; i < Math.min(list.size(), from + per); i++) {
            var r = list.get(i);
            if (r.st == RS.MISSING || r.st == RS.ERROR) {
                int y = IY + (i - from) * IP;
                btn(Text.literal(r.st == RS.ERROR ? "Ponów" : "Pobierz"), left + pw - 80, y + 8, 74, () -> downloadRow(r));
            }
        }
        long miss = list.stream().filter(r -> r.st == RS.MISSING || r.st == RS.ERROR).count();
        ButtonWidget all = btn(Text.literal("Pobierz brakujące (" + miss + ")"), left, height - 28, 150, this::downloadAll);
        all.active = miss > 0 && !busy;
        ButtonWidget save = btn(Text.literal("Zapisz profil"), left + 154, height - 28, 100, this::saveImported);
        save.active = imported != null;
        btn(Text.literal("Wróć"), left + pw - 70, height - 28, 70, () -> { view = View.LIST; clearAndInit(); });
    }

    void loadImport() {
        if (busy) return;
        String code = codeTyped.trim();
        busy = true;
        setStatus("Wczytuję kod…", ModHubScreen.WHITE);
        clearAndInit();
        CompletableFuture.runAsync(() -> {
            try {
                var p = Profiles.decode(code);
                var projs = ModrinthApi.projects(p.items.stream().map(e -> e.id).toList());
                Map<Kind, Set<String>> on = new EnumMap<>(Kind.class), off = new EnumMap<>(Kind.class);
                for (Kind k : Kind.values()) {
                    var s = ModrinthApi.scan(k);
                    Set<String> a = new HashSet<>(), b = new HashSet<>(), all = new HashSet<>();
                    for (var it : s.items()) {
                        if (it.projectId == null) continue;
                        all.add(it.projectId);
                        (it.disabled ? b : a).add(it.projectId);
                    }
                    on.put(k, a);
                    off.put(k, b);
                    have.put(k, all);
                }
                List<Row> rs = new ArrayList<>();
                var kept = new Profiles.Profile();
                kept.name = p.name;
                kept.mc = p.mc;
                kept.loader = p.loader;
                int skipped = 0;
                for (var e : p.items) {
                    var pr = projs.get(e.id);
                    Kind k = pr == null ? null : Kind.ofType(pr.type());
                    if (k == null) { skipped++; continue; }
                    Row r = new Row();
                    r.proj = pr;
                    r.kind = k;
                    r.st = on.get(k).contains(e.id) ? RS.HAVE_ON : off.get(k).contains(e.id) ? RS.HAVE_OFF : RS.MISSING;
                    rs.add(r);
                    kept.items.add(new Profiles.Entry(e.id, k, pr.title()));
                }
                if (rs.isEmpty()) throw new IllegalArgumentException("żaden projekt z kodu nie istnieje w Modrinth");
                imported = kept;
                rows = rs;
                scroll = 0;
                importName = p.name;
                var cfg = ModHubConfig.get();
                String warn = (!p.mc.equals(cfg.gameVersion()) ? " • MC profilu: " + p.mc + " (masz " + cfg.gameVersion() + ")" : "")
                        + (!p.loader.equalsIgnoreCase(cfg.loader) ? " • loader: " + p.loader : "");
                setStatus("Profil „" + p.name + "”: " + rs.size() + " pozycji" + (skipped > 0 ? " (pominięto " + skipped + ")" : "") + warn,
                        warn.isEmpty() ? ModHubScreen.GREEN : ModHubScreen.YELLOW);
            } catch (Exception e) {
                setStatus("✖ Nieprawidłowy kod: " + e.getMessage(), ModHubScreen.RED);
            }
            busy = false;
            refresh();
        });
    }

    void downloadRow(Row r) {
        r.st = RS.LOADING;
        clearAndInit();
        CompletableFuture.runAsync(() -> {
            try {
                ModrinthApi.installById(r.proj.id(), r.kind, have.computeIfAbsent(r.kind, k -> new HashSet<>()), 0);
                r.st = RS.DONE;
                setStatus("✔ Pobrano: " + r.proj.title() + (r.kind == Kind.MOD ? " — zrestartuj grę" : ""), ModHubScreen.GREEN);
            } catch (Exception e) {
                r.st = RS.ERROR;
                r.note = String.valueOf(e.getMessage());
                setStatus("✖ " + r.proj.title() + ": " + e.getMessage(), ModHubScreen.RED);
            }
            hub.scans.remove(r.kind);
            refresh();
        });
    }

    void downloadAll() {
        if (busy) return;
        var todo = rows.stream().filter(r -> r.st == RS.MISSING || r.st == RS.ERROR).toList();
        if (todo.isEmpty()) return;
        busy = true;
        for (var r : todo) r.st = RS.LOADING;
        clearAndInit();
        CompletableFuture.runAsync(() -> {
            int ok = 0, fail = 0, n = 0;
            for (var r : todo) {
                n++;
                setStatus("Pobieram " + n + "/" + todo.size() + ": " + r.proj.title() + "…", ModHubScreen.WHITE);
                try {
                    ModrinthApi.installById(r.proj.id(), r.kind, have.computeIfAbsent(r.kind, k -> new HashSet<>()), 0);
                    r.st = RS.DONE;
                    ok++;
                } catch (Exception e) {
                    r.st = RS.ERROR;
                    r.note = String.valueOf(e.getMessage());
                    fail++;
                }
                refresh();
            }
            for (Kind k : Kind.values()) hub.scans.remove(k);
            setStatus("✔ Pobrano " + ok + "/" + todo.size() + (fail > 0 ? " (błędy: " + fail + ")" : "") + " — zrestartuj grę",
                    fail > 0 ? ModHubScreen.YELLOW : ModHubScreen.GREEN);
            busy = false;
            refresh();
        });
    }

    void saveImported() {
        var d = Profiles.get();
        if (imported == null) return;
        if (d.profiles.size() >= Profiles.MAX) {
            setStatus("✖ Limit " + Profiles.MAX + " profili — usuń któryś, aby zapisać ten", ModHubScreen.RED);
            return;
        }
        imported.name = Profiles.uniqueName(importName.isBlank() ? imported.name : importName);
        d.profiles.add(imported);
        Profiles.save();
        setStatus("✔ Zapisano profil „" + imported.name + "” — użyj „Przełącz”, aby go włączyć", ModHubScreen.GREEN);
        imported = null;
        rows = List.of();
        codeTyped = "";
        importName = "";
        view = View.LIST;
        clearAndInit();
    }

    // ================= RYSOWANIE =================
    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        if (view == View.IMPORT) {
            int max = Math.max(0, rows.size() - per);
            int n = Math.max(0, Math.min(max, Math.min(scroll, max) + (verticalAmount > 0 ? -1 : 1)));
            if (n != scroll) { scroll = n; clearAndInit(); }
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount);
    }

    @Override
    public void renderBackground(DrawContext ctx, int mx, int my, float delta) {
        super.renderBackground(ctx, mx, my, delta);
        ctx.fill(left - 8, 4, left + pw + 8, height - 4, 0xC0101418);
        if (view == View.LIST) drawList(ctx, mx, my); else drawImport(ctx, mx, my);
        ctx.drawTextWithShadow(textRenderer, Text.literal(trim(status, pw)), left, height - 42, statusColor);
    }

    void drawList(DrawContext ctx, int mx, int my) {
        var d = Profiles.get();
        var ps = d.profiles;
        ctx.drawTextWithShadow(textRenderer, Text.literal("Profile: " + ps.size() + "/" + Profiles.MAX), left, 52, ModHubScreen.DIM);
        if (ps.isEmpty()) {
            ctx.drawCenteredTextWithShadow(textRenderer, Text.literal("Brak profili — zapisz obecne mody albo zaimportuj kod."),
                    width / 2, LY + 24, ModHubScreen.DIM);
            return;
        }
        for (int i = 0; i < ps.size(); i++) {
            var p = ps.get(i);
            int y = LY + i * RP;
            boolean act = p.name.equals(d.active);
            ctx.fill(left, y, left + pw, y + 24, 0xFF1E252C);
            ctx.fill(left, y, left + 2, y + 24, act ? 0xFF3DDC6B : 0xFF3A4651);
            int tw = pw - 150 - 16;
            ctx.drawTextWithShadow(textRenderer, Text.literal(trim((act ? "✔ " : "") + p.name, tw)), left + 8, y + 3,
                    act ? ModHubScreen.GREEN : ModHubScreen.WHITE);
            String info = p.count(Kind.MOD) + " modów • " + p.count(Kind.PACK) + " tekstur • " + p.count(Kind.SHADER)
                    + " shaderów • MC " + p.mc;
            ctx.drawTextWithShadow(textRenderer, Text.literal(trim(info, tw)), left + 8, y + 13, ModHubScreen.GRAY);
        }
    }

    void drawImport(DrawContext ctx, int mx, int my) {
        var list = rows;
        if (list.isEmpty()) {
            ctx.drawCenteredTextWithShadow(textRenderer, Text.literal("Wklej kod i kliknij „Wczytaj”, aby zobaczyć zawartość profilu."),
                    width / 2, IY + 24, ModHubScreen.DIM);
            return;
        }
        int from = Math.max(0, Math.min(scroll, list.size() - per));
        for (int i = from; i < Math.min(list.size(), from + per); i++) {
            var r = list.get(i);
            int y = IY + (i - from) * IP;
            int accent = switch (r.st) {
                case HAVE_ON, DONE -> 0xFF3DDC6B;
                case HAVE_OFF, MISSING, LOADING -> 0xFFFFD866;
                case ERROR -> 0xFFE05555;
            };
            ctx.fill(left, y, left + pw, y + 34, mx >= left && mx < left + pw && my >= y && my < y + 34 ? 0xFF2B343E : 0xFF1E252C);
            ctx.fill(left, y, left + 2, y + 34, accent);
            ModHubScreen.drawIconTile(ctx, textRenderer, r.proj.iconUrl(), r.proj.title(), left + 7, y + 1);
            int tw = pw - 46 - 88;
            ctx.drawTextWithShadow(textRenderer, Text.literal(trim(r.proj.title(), tw)), left + 46, y + 4, ModHubScreen.WHITE);
            String kindLabel = r.kind == Kind.MOD ? "Mod" : r.kind == Kind.PACK ? "Tekstury" : "Shader";
            ctx.drawTextWithShadow(textRenderer, Text.literal(kindLabel), left + 46, y + 14, ModHubScreen.GRAY);
            String s; int c;
            switch (r.st) {
                case HAVE_ON -> { s = "✔ masz (włączony)"; c = ModHubScreen.GREEN; }
                case HAVE_OFF -> { s = "masz, ale wyłączony"; c = ModHubScreen.YELLOW; }
                case MISSING -> { s = "↓ do pobrania"; c = ModHubScreen.YELLOW; }
                case LOADING -> { s = "Pobieranie…"; c = ModHubScreen.WHITE; }
                case DONE -> { s = "✔ pobrano"; c = ModHubScreen.GREEN; }
                default -> { s = "✖ " + r.note; c = ModHubScreen.RED; }
            }
            ctx.drawTextWithShadow(textRenderer, Text.literal(trim(s, tw)), left + 46, y + 24, c);
        }
        if (list.size() > per) {
            int h = per * IP - 2, x = left + pw + 3;
            ctx.fill(x, IY, x + 3, IY + h, 0xFF2A2F36);
            int th = Math.max(10, h * per / list.size());
            int ty = IY + (h - th) * from / (list.size() - per);
            ctx.fill(x, ty, x + 3, ty + th, 0xFF7A8794);
        }
    }

    @Override
    public void close() { hub.close(); }
}
