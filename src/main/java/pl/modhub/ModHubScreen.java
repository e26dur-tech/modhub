package pl.modhub;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gl.RenderPipelines;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.ConfirmScreen;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.Identifier;
import org.lwjgl.glfw.GLFW;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

public class ModHubScreen extends Screen {
    enum Mode { SEARCH, INSTALLED, CONFIG }
    enum St { IDLE, LOADING, DONE, ERROR }

    static final String[] FPS_PACK = {"sodium", "lithium", "ferrite-core", "modernfix", "entityculling", "immediatelyfast"};
    static final String[][] SORTS = {{"Auto", ""}, {"Pobrania", "downloads"}, {"Trafność", "relevance"},
            {"Obserwujący", "follows"}, {"Najnowsze", "newest"}, {"Ostatnio zaktualizowane", "updated"}};
    static final Map<Kind, String[]> CATS = Map.of(
            Kind.MOD, new String[]{"", "optimization", "utility", "technology", "magic", "adventure", "decoration", "equipment",
                    "food", "game-mechanics", "library", "management", "mobs", "storage", "transportation", "worldgen",
                    "social", "minigame", "cursed", "economy"},
            Kind.PACK, new String[]{"", "vanilla-like", "realistic", "simplistic", "cartoon", "fantasy", "tweaks", "combat",
                    "utility", "decoration", "16x", "32x", "64x", "128x"},
            Kind.SHADER, new String[]{"", "vanilla-like", "realistic", "semi-realistic", "cartoon", "fantasy", "atmosphere",
                    "path-tracing", "potato", "low"});

    static final int CH = 38, PITCH = 42, LS = 106, LI = 58, CHUNK = 20;
    static final int WHITE = 0xFFFFFFFF, GRAY = 0xFFA0A8B0, DIM = 0xFF7F8A94, GREEN = 0xFF55FF77, RED = 0xFFFF6B6B, YELLOW = 0xFFFFD866;

    final Screen parent;
    Mode mode = Mode.SEARCH;
    Kind cat = Kind.MOD;
    String typed = "", query = "";
    int per = 3, perI = 3, left, pw, scrollS = 0, scrollI = 0, sortIdx = 0;
    final int[] catIdx = new int[3];
    boolean loaded = false, focusBox = false, enterDown = false;
    volatile boolean scanning = false, more = false, loadingMore = false;
    volatile int gen = 0;
    volatile List<ModrinthApi.Hit> results = new CopyOnWriteArrayList<>();
    volatile String status = "";
    volatile int statusColor = WHITE;
    final Map<String, St> states = new ConcurrentHashMap<>();
    final Map<Kind, ModrinthApi.Scan> scans = new ConcurrentHashMap<>();
    TextFieldWidget box;

    public ModHubScreen(Screen parent) { super(Text.literal("Mod Hub")); this.parent = parent; }

    void refresh() { MinecraftClient.getInstance().execute(this::clearAndInit); }
    void setStatus(String t, int c) { status = t; statusColor = c; }

    ButtonWidget btn(Text t, int x, int y, int w, int h, Runnable r) {
        ButtonWidget b = ButtonWidget.builder(t, bb -> r.run()).dimensions(x, y, w, h).build();
        addDrawableChild(b);
        return b;
    }
    ButtonWidget btn(Text t, int x, int y, int w, Runnable r) { return btn(t, x, y, w, 20, r); }

    String trim(String s, int w) { return textRenderer.trimToWidth(s, Math.max(10, w)); }

    @Override
    protected void init() {
        pw = Math.min(width - 24, 360);
        left = (width - pw) / 2;
        int tw = (pw - 12) / 4;
        tab("Szukaj", Mode.SEARCH, left, tw);
        tab("Zainstalowane", Mode.INSTALLED, left + tw + 4, tw);
        btn(Text.literal("Profile"), left + 2 * (tw + 4), 8, tw, () -> MinecraftClient.getInstance().setScreen(new ProfilesScreen(this)));
        tab("Config", Mode.CONFIG, left + 3 * (tw + 4), tw);
        if (mode != Mode.CONFIG) cats();
        switch (mode) {
            case SEARCH -> initSearch();
            case INSTALLED -> initInstalled();
            case CONFIG -> initConfig();
        }
    }

    void tab(String t, Mode m, int x, int w) {
        ButtonWidget b = btn(Text.literal(t), x, 8, w, () -> { mode = m; clearAndInit(); });
        b.active = mode != m;
    }

    void cats() {
        int tw = (pw - 8) / 3, i = 0;
        for (Kind k : Kind.values()) {
            ButtonWidget b = btn(Text.literal(k.label), left + i * (tw + 4), 32, tw, () -> {
                cat = k; scrollS = 0; scrollI = 0; loaded = false; results = new CopyOnWriteArrayList<>();
                setStatus(k == Kind.SHADER ? "Shadery wymagają moda Iris Shaders (zakładka Mody)" : "", DIM);
                clearAndInit();
            });
            b.active = cat != k;
            i++;
        }
    }

    void closeBtn() { btn(Text.literal("Zamknij"), left + pw - 70, height - 28, 70, this::close); }

    // ---------- SZUKAJ ----------
    int fromS() { return Math.max(0, Math.min(scrollS, results.size() - per)); }

    void initSearch() {
        per = Math.max(2, Math.min(8, (height - 48 - LS) / PITCH));
        box = new TextFieldWidget(textRenderer, left, 56, pw - 84, 20, Text.empty());
        box.setMaxLength(64);
        box.setPlaceholder(Text.literal("Szukaj: " + cat.label.toLowerCase() + "…  (Enter)"));
        box.setChangedListener(t -> typed = t);
        box.setText(typed);
        addDrawableChild(box);
        if (focusBox) setFocused(box);
        btn(Text.literal("Szukaj"), left + pw - 80, 56, 80, this::applySearch);

        int hw = (pw - 4) / 2;
        btn(Text.literal("Sortuj: " + SORTS[sortIdx][0]), left, 80, hw,
                () -> { sortIdx = (sortIdx + 1) % SORTS.length; loaded = false; scrollS = 0; clearAndInit(); });
        String[] cl = CATS.get(cat);
        int ci = catIdx[cat.ordinal()];
        btn(Text.literal("Kategoria: " + (cl[ci].isEmpty() ? "wszystkie" : cl[ci])), left + hw + 4, 80, hw,
                () -> { catIdx[cat.ordinal()] = (ci + 1) % cl.length; loaded = false; scrollS = 0; clearAndInit(); });

        var list = results;
        int from = fromS();
        for (int i = from; i < Math.min(list.size(), from + per); i++) {
            var h = list.get(i);
            int y = LS + (i - from) * PITCH;
            if (!states.containsKey(h.slug()) && ModrinthApi.alreadyInstalled(h.slug(), cat)) states.put(h.slug(), St.DONE);
            St st = states.getOrDefault(h.slug(), St.IDLE);
            Text label = switch (st) {
                case IDLE -> Text.literal("Zainstaluj");
                case LOADING -> Text.literal("Pobieranie…");
                case DONE -> Text.literal("✔ Gotowe").formatted(Formatting.GREEN);
                case ERROR -> Text.literal("Ponów").formatted(Formatting.RED);
            };
            ButtonWidget b = btn(label, left + pw - 80, y + 2, 74, 17, () -> install(h));
            b.active = st == St.IDLE || st == St.ERROR;
            btn(Text.literal("Szczegóły"), left + pw - 80, y + 21, 74, 17,
                    () -> MinecraftClient.getInstance().setScreen(new ModDetailScreen(this, h, cat)));
        }
        if (cat == Kind.MOD) btn(Text.literal("Pakiet FPS"), left, height - 28, 100, this::installFpsPack);
        closeBtn();

        if (!loaded) { loaded = true; fetch(true); }
        else if (more && !loadingMore && from + per >= list.size() - 1) fetch(false);
    }

    void applySearch() { query = typed; scrollS = 0; fetch(true); }

    /** reset = nowe wyszukiwanie od początku, inaczej dociąga kolejną porcję wyników (nieskończone przewijanie). */
    void fetch(boolean reset) {
        if (reset) { gen++; results = new CopyOnWriteArrayList<>(); more = false; }
        int g = gen, off = results.size();
        String qq = query, sort = SORTS[sortIdx][1], cg = CATS.get(cat)[catIdx[cat.ordinal()]];
        Kind k = cat;
        var target = results;
        loadingMore = true;
        setStatus(reset ? "Szukam…" : "Wczytuję więcej…", WHITE);
        CompletableFuture.runAsync(() -> {
            try {
                var p = ModrinthApi.search(qq, off, CHUNK, k, sort, cg);
                if (g == gen) {
                    target.addAll(p.hits());
                    more = !p.hits().isEmpty() && off + p.hits().size() < p.total();
                    setStatus("Wyniki: " + target.size() + " z " + p.total(), DIM);
                }
            } catch (Exception e) {
                if (g == gen) { more = false; setStatus("✖ Błąd wyszukiwania: " + e.getMessage(), RED); }
            }
            loadingMore = false;
            refresh();
        });
    }

    void install(ModrinthApi.Hit h) {
        Kind k = cat;
        states.put(h.slug(), St.LOADING);
        setStatus("Pobieranie: " + h.title() + "…", WHITE);
        clearAndInit();
        CompletableFuture.runAsync(() -> {
            try {
                var files = ModrinthApi.install(h.slug(), 0, k);
                states.put(h.slug(), St.DONE);
                scans.remove(k);
                String hint = k == Kind.MOD ? " — zrestartuj grę" : " — włącz w ustawieniach gry";
                setStatus(files.isEmpty() ? "✔ " + h.title() + " jest już zainstalowany"
                        : "✔ Pobrano: " + String.join(", ", files) + hint, GREEN);
            } catch (Exception e) {
                states.put(h.slug(), St.ERROR);
                setStatus("✖ " + h.title() + ": " + e.getMessage(), RED);
            }
            refresh();
        });
    }

    void installFpsPack() {
        setStatus("Pakiet FPS: start…", WHITE);
        CompletableFuture.runAsync(() -> {
            int ok = 0, n = 0;
            for (String s : FPS_PACK) {
                n++;
                setStatus("Pakiet FPS: " + n + "/" + FPS_PACK.length + " (" + s + ")…", WHITE);
                try { ModrinthApi.install(s, 0, Kind.MOD); ok++; } catch (Exception ignored) {}
            }
            scans.remove(Kind.MOD);
            setStatus("✔ Pakiet FPS: pobrano " + ok + "/" + FPS_PACK.length + " — zrestartuj grę", ok > 0 ? GREEN : RED);
            refresh();
        });
    }

    // ---------- ZAINSTALOWANE ----------
    int fromI(int size) { return Math.max(0, Math.min(scrollI, size - perI)); }

    void initInstalled() {
        perI = Math.max(2, Math.min(8, (height - 48 - LI) / PITCH));
        var sc = scans.get(cat);
        if (sc == null) {
            if (!scanning) scan();
            closeBtn();
            return;
        }
        var items = sc.items();
        int from = fromI(items.size());
        for (int i = from; i < Math.min(items.size(), from + perI); i++) {
            var it = items.get(i);
            if (it.note != null) continue;
            int y = LI + (i - from) * PITCH, bx = left + pw - 80;
            if (it.newer != null)
                btn(Text.literal("↑ Aktualizuj").formatted(Formatting.GREEN), bx, y + 2, 74, 17, () -> confirmUpdate(it));
            if (cat == Kind.MOD) {
                btn(Text.literal(it.disabled ? "Włącz" : "Wyłącz"), bx, y + 21, 40, 17, () -> toggle(it));
                btn(Text.literal("Usuń").formatted(Formatting.RED), bx + 42, y + 21, 32, 17, () -> confirmDelete(it));
            } else {
                btn(Text.literal("Usuń").formatted(Formatting.RED), bx, y + 21, 74, 17, () -> confirmDelete(it));
            }
        }
        long n = items.stream().filter(i -> i.newer != null && i.note == null).count();
        ButtonWidget all = btn(Text.literal("↑ Aktualizuj wszystko (" + n + ")"), left, height - 28, 170, this::confirmUpdateAll);
        all.active = n > 0;
        closeBtn();
    }

    void scan() {
        scanning = true;
        setStatus("Sprawdzam zainstalowane pliki i aktualizacje…", WHITE);
        Kind k = cat;
        CompletableFuture.runAsync(() -> {
            var r = ModrinthApi.scan(k);
            scans.put(k, r);
            scanning = false;
            long up = r.items().stream().filter(i -> i.newer != null).count();
            if (r.error() != null) setStatus("✖ Nie udało się sprawdzić aktualizacji: " + r.error(), RED);
            else setStatus(up > 0 ? "↑ Dostępne aktualizacje: " + up : "✔ Wszystko aktualne", up > 0 ? YELLOW : GREEN);
            refresh();
        });
    }

    void ask(String title, String msg, String yes, Runnable onYes) {
        MinecraftClient mc = MinecraftClient.getInstance();
        mc.setScreen(new ConfirmScreen(ok -> { mc.setScreen(this); if (ok) onYes.run(); },
                Text.literal(title), Text.literal(msg), Text.literal(yes), Text.literal("Anuluj")));
    }

    void confirmDelete(ModrinthApi.Item it) {
        Kind k = cat;
        String warn = "";
        var sc0 = scans.get(k);
        if (it.projectId != null && sc0 != null) {
            var names = sc0.items().stream()
                    .filter(o -> o != it && !o.disabled && o.note == null && o.requires.contains(it.projectId))
                    .map(ModrinthApi.Item::name).toList();
            if (!names.isEmpty())
                warn = " UWAGA: wymagają go inne mody: " + String.join(", ", names) + " — gra może się nie uruchomić.";
        }
        ask("Usunąć „" + it.name() + "”?", "Plik: " + it.file + ". Tej operacji nie można cofnąć." + warn, "Usuń", () -> {
            boolean now = ModManager.delete(it.path, false);
            if (now) {
                var sc = scans.get(k);
                if (sc != null) sc.items().remove(it);
                setStatus("✔ Usunięto: " + it.name() + (k == Kind.MOD ? " — zrestartuj grę" : ""), GREEN);
            } else {
                it.note = "Usunięcie po zamknięciu gry";
                it.noteColor = YELLOW;
                setStatus("Plik jest używany przez grę — zostanie usunięty po jej zamknięciu: " + it.name(), YELLOW);
            }
            clearAndInit();
        });
    }

    void toggle(ModrinthApi.Item it) {
        String n = it.file;
        String to = n.endsWith(".disabled") ? n.substring(0, n.length() - 9) : n + ".disabled";
        Path target = it.path.resolveSibling(to);
        boolean now = ModManager.rename(it.path, target, false);
        if (now) {
            it.path = target;
            it.file = to;
            it.disabled = !it.disabled;
            setStatus("✔ " + (it.disabled ? "Wyłączono" : "Włączono") + ": " + it.name() + " — zrestartuj grę", GREEN);
        } else {
            it.note = (it.disabled ? "Włączenie" : "Wyłączenie") + " po zamknięciu gry";
            it.noteColor = YELLOW;
            setStatus(it.note + ": " + it.name(), YELLOW);
        }
        clearAndInit();
    }

    /** Pobiera nową wersję i usuwa starą. Rzuca wyjątek przy błędzie pobierania. */
    void updateOne(ModrinthApi.Item it, Kind k) throws Exception {
        it.note = "Pobieranie " + it.newName + "…";
        it.noteColor = WHITE;
        ModrinthApi.download(it.newer, k);
        ModManager.delete(it.path, false);
        it.note = "✔ Zaktualizowano do " + it.newName + (k == Kind.MOD ? " (restart gry)" : "");
        it.noteColor = GREEN;
        it.newer = null;
    }

    void confirmUpdate(ModrinthApi.Item it) {
        Kind k = cat;
        ask("Zaktualizować „" + it.name() + "”?",
                it.versionName + " → " + it.newName + " (Minecraft " + ModHubConfig.get().gameVersion()
                        + "). Stara wersja zostanie usunięta" + (k == Kind.MOD ? " po zamknięciu gry." : "."),
                "Aktualizuj", () -> {
                    it.note = "Pobieranie " + it.newName + "…";
                    it.noteColor = WHITE;
                    clearAndInit();
                    CompletableFuture.runAsync(() -> {
                        try {
                            updateOne(it, k);
                            setStatus("✔ " + it.name() + " zaktualizowany" + (k == Kind.MOD ? " — zrestartuj grę" : ""), GREEN);
                        } catch (Exception e) {
                            it.note = null;
                            setStatus("✖ Aktualizacja nieudana: " + e.getMessage(), RED);
                        }
                        refresh();
                    });
                });
    }

    void confirmUpdateAll() {
        var sc = scans.get(cat);
        if (sc == null) return;
        Kind k = cat;
        List<ModrinthApi.Item> todo = sc.items().stream().filter(i -> i.newer != null && i.note == null).toList();
        if (todo.isEmpty()) return;
        String names = String.join(", ", todo.stream().limit(5).map(ModrinthApi.Item::name).toList()) + (todo.size() > 5 ? "…" : "");
        ask("Zaktualizować wszystko (" + todo.size() + ")?",
                names + ". Stare wersje zostaną usunięte" + (k == Kind.MOD ? " po zamknięciu gry." : "."),
                "Aktualizuj wszystko", () -> {
                    for (var it : todo) { it.note = "Oczekuje…"; it.noteColor = DIM; }
                    clearAndInit();
                    CompletableFuture.runAsync(() -> {
                        int ok = 0, fail = 0, n = 0;
                        for (var it : todo) {
                            n++;
                            setStatus("Aktualizuję " + n + "/" + todo.size() + ": " + it.name() + "…", WHITE);
                            try { updateOne(it, k); ok++; }
                            catch (Exception e) { it.note = "✖ " + e.getMessage(); it.noteColor = RED; fail++; }
                            refresh();
                        }
                        setStatus("✔ Zaktualizowano " + ok + "/" + todo.size() + (fail > 0 ? " (błędy: " + fail + ")" : "")
                                + (k == Kind.MOD ? " — zrestartuj grę" : ""), fail > 0 ? YELLOW : GREEN);
                        refresh();
                    });
                });
    }

    // ---------- CONFIG ----------
    void initConfig() {
        var c = ModHubConfig.get();
        btn(Text.literal("Auto-zależności: " + (c.autoDependencies ? "TAK" : "NIE")), left, 44, pw,
                () -> { c.autoDependencies = !c.autoDependencies; ModHubConfig.save(); clearAndInit(); });
        btn(Text.literal("Loader: " + c.loader), left, 68, pw, () -> {
            c.loader = c.loader.equals("fabric") ? "quilt" : "fabric";
            ModHubConfig.save(); loaded = false; scans.clear(); clearAndInit();
        });
        ButtonWidget v = btn(Text.literal("Wersja MC: " + c.gameVersion()), left, 92, pw, () -> {});
        v.active = false;
        closeBtn();
    }

    // ---------- ENTER i KÓŁKO MYSZY ----------
    @Override
    public void tick() {
        super.tick();
        if (mode == Mode.SEARCH && box != null) {
            focusBox = box.isFocused();
            long w = MinecraftClient.getInstance().getWindow().getHandle();
            boolean down = GLFW.glfwGetKey(w, GLFW.GLFW_KEY_ENTER) == GLFW.GLFW_PRESS
                    || GLFW.glfwGetKey(w, GLFW.GLFW_KEY_KP_ENTER) == GLFW.GLFW_PRESS;
            if (down && !enterDown && focusBox) applySearch();
            enterDown = down;
        }
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        int step = verticalAmount > 0 ? -1 : 1;
        if (mode == Mode.SEARCH) {
            int n = Math.max(0, Math.min(Math.max(0, results.size() - per), fromS() + step));
            if (n != scrollS) { scrollS = n; clearAndInit(); }
            return true;
        }
        if (mode == Mode.INSTALLED) {
            var sc = scans.get(cat);
            if (sc != null) {
                int n = Math.max(0, Math.min(Math.max(0, sc.items().size() - perI), fromI(sc.items().size()) + step));
                if (n != scrollI) { scrollI = n; clearAndInit(); }
            }
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount);
    }

    // ---------- RYSOWANIE ----------
    static String fmt(int n) {
        if (n >= 1_000_000) return String.format("%.1fM", n / 1_000_000.0);
        if (n >= 1_000) return (n / 1_000) + "k";
        return String.valueOf(n);
    }

    static void drawIconTile(DrawContext ctx, TextRenderer tr, String url, String title, int x, int y) {
        Identifier ic = IconCache.get(url);
        if (ic != null) {
            ctx.drawTexture(RenderPipelines.GUI_TEXTURED, ic, x, y, 0f, 0f, 32, 32, 32, 32);
        } else {
            int col = 0xFF000000 | ((title.hashCode() & 0x7F7F7F) + 0x303030);
            ctx.fill(x, y, x + 32, y + 32, col);
            String l = title.isEmpty() ? "?" : title.substring(0, 1).toUpperCase();
            ctx.drawCenteredTextWithShadow(tr, Text.literal(l), x + 16, y + 12, WHITE);
        }
    }

    void scrollbar(DrawContext ctx, int top, int rows, int total, int from) {
        if (total <= rows) return;
        int h = rows * PITCH - 4, x = left + pw + 3;
        ctx.fill(x, top, x + 3, top + h, 0xFF2A2F36);
        int th = Math.max(10, h * rows / total);
        int ty = top + (h - th) * from / (total - rows);
        ctx.fill(x, ty, x + 3, ty + th, 0xFF7A8794);
    }

    @Override
    public void renderBackground(DrawContext ctx, int mx, int my, float delta) {
        super.renderBackground(ctx, mx, my, delta);
        ctx.fill(left - 8, 4, left + pw + 8, height - 4, 0xC0101418);
        if (mode == Mode.SEARCH) drawSearchCards(ctx, mx, my);
        if (mode == Mode.INSTALLED) drawInstalledCards(ctx, mx, my);
        if (mode == Mode.CONFIG)
            ctx.drawTextWithShadow(textRenderer, Text.literal("Zmiana loadera dotyczy wyszukiwania i instalacji modów."), left, 120, DIM);
        String hint = mode == Mode.CONFIG ? "" : "kółko myszy = przewijanie";
        int hw = textRenderer.getWidth(hint);
        ctx.drawTextWithShadow(textRenderer, Text.literal(trim(status, pw - hw - 8)), left, height - 42, statusColor);
        if (!hint.isEmpty()) ctx.drawTextWithShadow(textRenderer, Text.literal(hint), left + pw - hw, height - 42, DIM);
    }

    void card(DrawContext ctx, int y, boolean hov, int accent) {
        ctx.fill(left, y, left + pw, y + CH, hov ? 0xFF2B343E : 0xFF1E252C);
        ctx.fill(left, y, left + 2, y + CH, accent);
    }

    void drawSearchCards(DrawContext ctx, int mx, int my) {
        var list = results;
        int from = fromS();
        for (int i = from; i < Math.min(list.size(), from + per); i++) {
            var h = list.get(i);
            int y = LS + (i - from) * PITCH;
            St st = states.getOrDefault(h.slug(), St.IDLE);
            card(ctx, y, mx >= left && mx < left + pw && my >= y && my < y + CH,
                    st == St.DONE ? 0xFF3DDC6B : st == St.ERROR ? 0xFFE05555 : 0xFF3A4651);
            drawIconTile(ctx, textRenderer, h.iconUrl(), h.title(), left + 7, y + 3);
            int tw = pw - 46 - 88;
            ctx.drawTextWithShadow(textRenderer, Text.literal(trim(h.title(), tw)), left + 46, y + 5, WHITE);
            ctx.drawTextWithShadow(textRenderer, Text.literal(trim(h.desc(), tw)), left + 46, y + 16, GRAY);
            ctx.drawTextWithShadow(textRenderer, Text.literal("↓ " + fmt(h.downloads()) + " pobrań"), left + 46, y + 27, DIM);
        }
        scrollbar(ctx, LS, per, list.size(), from);
    }

    void drawInstalledCards(DrawContext ctx, int mx, int my) {
        var sc = scans.get(cat);
        if (sc == null) return;
        var items = sc.items();
        if (items.isEmpty()) {
            ctx.drawCenteredTextWithShadow(textRenderer, Text.literal("Brak plików w folderze „" + cat.folder + "”"), width / 2, LI + 20, DIM);
            return;
        }
        int from = fromI(items.size());
        for (int i = from; i < Math.min(items.size(), from + perI); i++) {
            var it = items.get(i);
            int y = LI + (i - from) * PITCH;
            card(ctx, y, mx >= left && mx < left + pw && my >= y && my < y + CH,
                    it.note != null ? 0xFF3DDC6B : it.newer != null ? 0xFFFFD866 : 0xFF3A4651);
            drawIconTile(ctx, textRenderer, it.iconUrl, it.name(), left + 7, y + 3);
            int tw = pw - 46 - 88;
            String title = (it.disabled ? "[OFF] " : "") + it.name();
            ctx.drawTextWithShadow(textRenderer, Text.literal(trim(title, tw)), left + 46, y + 5, it.disabled ? DIM : WHITE);
            ctx.drawTextWithShadow(textRenderer, Text.literal(trim(it.file, tw)), left + 46, y + 16, GRAY);
            String l3; int c3;
            if (it.note != null) { l3 = it.note; c3 = it.noteColor; }
            else if (it.newer != null) { l3 = "↑ " + it.versionName + " → " + it.newName; c3 = YELLOW; }
            else if (it.projectId != null) { l3 = "✔ aktualna (" + it.versionName + ")"; c3 = GREEN; }
            else { l3 = "spoza Modrinth"; c3 = DIM; }
            ctx.drawTextWithShadow(textRenderer, Text.literal(trim(l3, tw)), left + 46, y + 27, c3);
        }
        scrollbar(ctx, LI, perI, items.size(), from);
    }

    @Override
    public void close() { MinecraftClient.getInstance().setScreen(parent); }
}
