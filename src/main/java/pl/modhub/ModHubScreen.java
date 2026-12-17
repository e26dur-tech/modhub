package pl.modhub;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gl.RenderPipelines;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.ConfirmScreen;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.Identifier;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

public class ModHubScreen extends Screen {
    enum Mode { SEARCH, INSTALLED, CONFIG }
    enum St { IDLE, LOADING, DONE, ERROR }

    static final String[] FPS_PACK = {"sodium", "lithium", "ferrite-core", "modernfix", "entityculling", "immediatelyfast"};
    static final int CH = 38, PITCH = 42, LS = 82, LI = 58;
    static final int WHITE = 0xFFFFFFFF, GRAY = 0xFFA0A8B0, DIM = 0xFF7F8A94, GREEN = 0xFF55FF77, RED = 0xFFFF6B6B, YELLOW = 0xFFFFD866;

    final Screen parent;
    Mode mode = Mode.SEARCH;
    Kind cat = Kind.MOD;
    String query = "";
    int page = 0, per = 3, lastPer = -1, perInst = 3, left, pw;
    boolean loaded = false;
    volatile boolean scanning = false;
    volatile List<ModrinthApi.Hit> hits = List.of();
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
        int tw = (pw - 8) / 3;
        tab("Szukaj", Mode.SEARCH, left, tw);
        tab("Zainstalowane", Mode.INSTALLED, left + tw + 4, tw);
        tab("Config", Mode.CONFIG, left + 2 * (tw + 4), tw);
        if (mode != Mode.CONFIG) cats();
        switch (mode) {
            case SEARCH -> initSearch();
            case INSTALLED -> initInstalled();
            case CONFIG -> initConfig();
        }
    }

    void tab(String t, Mode m, int x, int w) {
        ButtonWidget b = btn(Text.literal(t), x, 8, w, () -> { mode = m; page = 0; clearAndInit(); });
        b.active = mode != m;
    }

    void cats() {
        int tw = (pw - 8) / 3, i = 0;
        for (Kind k : Kind.values()) {
            ButtonWidget b = btn(Text.literal(k.label), left + i * (tw + 4), 32, tw, () -> {
                cat = k; page = 0; loaded = false; hits = List.of();
                setStatus(k == Kind.SHADER ? "Shadery wymagają moda Iris Shaders (zakładka Mody)" : "", DIM);
                clearAndInit();
            });
            b.active = cat != k;
            i++;
        }
    }

    void footer(Runnable prev, Runnable next) {
        btn(Text.literal("<"), left, height - 28, 28, prev);
        btn(Text.literal(">"), left + 32, height - 28, 28, next);
        btn(Text.literal("Zamknij"), left + pw - 70, height - 28, 70, this::close);
    }

    // ---------- SZUKAJ ----------
    void initSearch() {
        per = Math.max(2, Math.min(6, (height - 48 - LS) / PITCH));
        box = new TextFieldWidget(textRenderer, left, 56, pw - 84, 20, Text.empty());
        box.setPlaceholder(Text.literal("Szukaj: " + cat.label.toLowerCase() + "…"));
        box.setText(query);
        addDrawableChild(box);
        btn(Text.literal("Szukaj"), left + pw - 80, 56, 80, () -> { query = box.getText(); page = 0; search(); });

        var list = hits;
        for (int i = 0; i < Math.min(list.size(), per); i++) {
            var h = list.get(i);
            if (!states.containsKey(h.slug()) && ModrinthApi.alreadyInstalled(h.slug(), cat)) states.put(h.slug(), St.DONE);
            St st = states.getOrDefault(h.slug(), St.IDLE);
            Text label = switch (st) {
                case IDLE -> Text.literal("Zainstaluj");
                case LOADING -> Text.literal("Pobieranie…");
                case DONE -> Text.literal("✔ Gotowe").formatted(Formatting.GREEN);
                case ERROR -> Text.literal("Ponów").formatted(Formatting.RED);
            };
            ButtonWidget b = btn(label, left + pw - 80, LS + i * PITCH + 9, 74, () -> install(h));
            b.active = st == St.IDLE || st == St.ERROR;
        }
        footer(() -> { if (page > 0) { page--; search(); } },
               () -> { if (hits.size() >= per) { page++; search(); } });
        if (cat == Kind.MOD) btn(Text.literal("Pakiet FPS"), left + pw - 174, height - 28, 100, this::installFpsPack);

        if (!loaded || per != lastPer) { loaded = true; lastPer = per; search(); }
    }

    void search() {
        setStatus("Szukam…", WHITE);
        String qq = query; int pg = page, pp = per; Kind k = cat;
        CompletableFuture.runAsync(() -> {
            try {
                hits = ModrinthApi.search(qq, pg * pp, pp, k);
                setStatus("Wyniki: " + hits.size() + "  •  strona " + (pg + 1), DIM);
            } catch (Exception e) { setStatus("✖ Błąd wyszukiwania: " + e.getMessage(), RED); }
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
    void initInstalled() {
        perInst = Math.max(2, Math.min(6, (height - 48 - LI) / PITCH));
        var sc = scans.get(cat);
        if (sc == null) {
            if (!scanning) scan();
        } else {
            var items = sc.items();
            int from = page * perInst;
            for (int i = from; i < Math.min(items.size(), from + perInst); i++) {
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
            footer(() -> { if (page > 0) { page--; clearAndInit(); } },
                   () -> { if ((page + 1) * perInst < items.size()) { page++; clearAndInit(); } });
            return;
        }
        footer(() -> {}, () -> {});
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
        ask("Usunąć „" + it.name() + "”?", "Plik: " + it.file + ". Tej operacji nie można cofnąć.", "Usuń", () -> {
            boolean now = ModManager.delete(it.path, k == Kind.MOD);
            it.note = now ? "✔ Usunięto" : "Usunięcie po zamknięciu gry";
            it.noteColor = now ? GREEN : YELLOW;
            setStatus(it.note + ": " + it.name(), it.noteColor);
            clearAndInit();
        });
    }

    void toggle(ModrinthApi.Item it) {
        String n = it.file;
        String to = n.endsWith(".disabled") ? n.substring(0, n.length() - 9) : n + ".disabled";
        Path target = it.path.resolveSibling(to);
        boolean now = ModManager.rename(it.path, target, true);
        it.note = (it.disabled ? "Włączenie" : "Wyłączenie") + " po zamknięciu gry";
        it.noteColor = YELLOW;
        setStatus(it.note + ": " + it.name(), YELLOW);
        clearAndInit();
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
                            ModrinthApi.download(it.newer, k);
                            boolean now = ModManager.delete(it.path, k == Kind.MOD);
                            it.note = "✔ Zaktualizowano do " + it.newName + (k == Kind.MOD ? " (restart gry)" : "");
                            it.noteColor = GREEN;
                            it.newer = null;
                            setStatus("✔ " + it.name() + " zaktualizowany" + (k == Kind.MOD ? " — zrestartuj grę" : ""), GREEN);
                        } catch (Exception e) {
                            it.note = null;
                            setStatus("✖ Aktualizacja nieudana: " + e.getMessage(), RED);
                        }
                        refresh();
                    });
                });
    }

    // ---------- CONFIG ----------
    void initConfig() {
        var c = ModHubConfig.get();
        btn(Text.literal("Auto-zależności: " + (c.autoDependencies ? "TAK" : "NIE")), left, 44, pw,
                () -> { c.autoDependencies = !c.autoDependencies; ModHubConfig.save(); clearAndInit(); });
        btn(Text.literal("Loader: " + c.loader), left, 68, pw,
                () -> { c.loader = c.loader.equals("fabric") ? "quilt" : "fabric"; ModHubConfig.save(); loaded = false; scans.clear(); clearAndInit(); });
        ButtonWidget v = btn(Text.literal("Wersja MC: " + c.gameVersion()), left, 92, pw, () -> {});
        v.active = false;
        btn(Text.literal("Zamknij"), left + pw - 70, height - 28, 70, this::close);
    }

    // ---------- RYSOWANIE ----------
    static String fmt(int n) {
        if (n >= 1_000_000) return String.format("%.1fM", n / 1_000_000.0);
        if (n >= 1_000) return (n / 1_000) + "k";
        return String.valueOf(n);
    }

    void drawIcon(DrawContext ctx, String url, String title, int x, int y) {
        Identifier ic = IconCache.get(url);
        if (ic != null) {
            ctx.drawTexture(RenderPipelines.GUI_TEXTURED, ic, x, y, 0f, 0f, 32, 32, 32, 32);
        } else {
            int col = 0xFF000000 | ((title.hashCode() & 0x7F7F7F) + 0x303030);
            ctx.fill(x, y, x + 32, y + 32, col);
            String l = title.isEmpty() ? "?" : title.substring(0, 1).toUpperCase();
            ctx.drawCenteredTextWithShadow(textRenderer, Text.literal(l), x + 16, y + 12, WHITE);
        }
    }

    @Override
    public void renderBackground(DrawContext ctx, int mx, int my, float delta) {
        super.renderBackground(ctx, mx, my, delta);
        ctx.fill(left - 8, 4, left + pw + 8, height - 4, 0xC0101418);
        if (mode == Mode.SEARCH) drawSearchCards(ctx, mx, my);
        if (mode == Mode.INSTALLED) drawInstalledCards(ctx, mx, my);
        if (mode == Mode.CONFIG)
            ctx.drawTextWithShadow(textRenderer, Text.literal("Zmiana loadera dotyczy wyszukiwania i instalacji modów."), left, 120, DIM);
        ctx.drawTextWithShadow(textRenderer, Text.literal(trim(status, pw)), left, height - 42, statusColor);
        if (mode != Mode.CONFIG)
            ctx.drawTextWithShadow(textRenderer, Text.literal("Strona " + (page + 1)), left + 66, height - 22, DIM);
    }

    void card(DrawContext ctx, int y, boolean hov, int accent) {
        ctx.fill(left, y, left + pw, y + CH, hov ? 0xFF2B343E : 0xFF1E252C);
        ctx.fill(left, y, left + 2, y + CH, accent);
    }

    void drawSearchCards(DrawContext ctx, int mx, int my) {
        var list = hits;
        for (int i = 0; i < Math.min(list.size(), per); i++) {
            var h = list.get(i);
            int y = LS + i * PITCH;
            St st = states.getOrDefault(h.slug(), St.IDLE);
            card(ctx, y, mx >= left && mx < left + pw && my >= y && my < y + CH,
                    st == St.DONE ? 0xFF3DDC6B : st == St.ERROR ? 0xFFE05555 : 0xFF3A4651);
            drawIcon(ctx, h.iconUrl(), h.title(), left + 7, y + 3);
            int tw = pw - 46 - 88;
            ctx.drawTextWithShadow(textRenderer, Text.literal(trim(h.title(), tw)), left + 46, y + 5, WHITE);
            ctx.drawTextWithShadow(textRenderer, Text.literal(trim(h.desc(), tw)), left + 46, y + 16, GRAY);
            ctx.drawTextWithShadow(textRenderer, Text.literal("↓ " + fmt(h.downloads()) + " pobrań"), left + 46, y + 27, DIM);
        }
    }

    void drawInstalledCards(DrawContext ctx, int mx, int my) {
        var sc = scans.get(cat);
        if (sc == null) return;
        var items = sc.items();
        if (items.isEmpty()) {
            ctx.drawCenteredTextWithShadow(textRenderer, Text.literal("Brak plików w folderze „" + cat.folder + "”"), width / 2, LI + 20, DIM);
            return;
        }
        int from = page * perInst;
        for (int i = from; i < Math.min(items.size(), from + perInst); i++) {
            var it = items.get(i);
            int y = LI + (i - from) * PITCH;
            card(ctx, y, mx >= left && mx < left + pw && my >= y && my < y + CH,
                    it.note != null ? 0xFF3DDC6B : it.newer != null ? 0xFFFFD866 : 0xFF3A4651);
            drawIcon(ctx, it.iconUrl, it.name(), left + 7, y + 3);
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
    }

    @Override
    public void close() { MinecraftClient.getInstance().setScreen(parent); }
}
