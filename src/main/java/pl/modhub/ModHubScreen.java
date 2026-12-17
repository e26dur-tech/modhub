package pl.modhub;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gl.RenderPipelines;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.Identifier;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

public class ModHubScreen extends Screen {
    enum Mode { SEARCH, INSTALLED, CONFIG }
    enum St { IDLE, LOADING, DONE, ERROR }

    static final String[] FPS_PACK = {"sodium", "lithium", "ferrite-core", "modernfix", "entityculling", "immediatelyfast"};
    static final int CH = 38, PITCH = 42, LIST_Y = 62;
    static final int WHITE = 0xFFFFFFFF, GRAY = 0xFFA0A8B0, DIM = 0xFF7F8A94, GREEN = 0xFF55FF77, RED = 0xFFFF6B6B;

    final Screen parent;
    Mode mode = Mode.SEARCH;
    String query = "";
    int page = 0, per = 4, lastPer = -1, perInst = 5, left, pw;
    boolean loaded = false;
    volatile List<ModrinthApi.Hit> hits = List.of();
    volatile String status = "";
    volatile int statusColor = WHITE;
    final Map<String, St> states = new ConcurrentHashMap<>();
    TextFieldWidget box;

    public ModHubScreen(Screen parent) { super(Text.literal("Mod Hub")); this.parent = parent; }

    void refresh() { MinecraftClient.getInstance().execute(this::clearAndInit); }
    void setStatus(String t, int c) { status = t; statusColor = c; }

    ButtonWidget btn(Text t, int x, int y, int w, Runnable r) {
        ButtonWidget b = ButtonWidget.builder(t, bb -> r.run()).dimensions(x, y, w, 20).build();
        addDrawableChild(b);
        return b;
    }

    String trim(String s, int w) { return textRenderer.trimToWidth(s, Math.max(10, w)); }

    @Override
    protected void init() {
        pw = Math.min(width - 24, 360);
        left = (width - pw) / 2;
        int tw = (pw - 8) / 3;
        tab("Szukaj", Mode.SEARCH, left, tw);
        tab("Zainstalowane", Mode.INSTALLED, left + tw + 4, tw);
        tab("Config", Mode.CONFIG, left + 2 * (tw + 4), tw);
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

    void footer(Runnable prev, Runnable next) {
        btn(Text.literal("<"), left, height - 28, 28, prev);
        btn(Text.literal(">"), left + 32, height - 28, 28, next);
        btn(Text.literal("Zamknij"), left + pw - 70, height - 28, 70, this::close);
    }

    // ---------- SZUKAJ ----------
    void initSearch() {
        per = Math.max(2, Math.min(6, (height - 48 - LIST_Y) / PITCH));
        box = new TextFieldWidget(textRenderer, left, 34, pw - 84, 20, Text.empty());
        box.setPlaceholder(Text.literal("Szukaj modów…"));
        box.setText(query);
        addDrawableChild(box);
        btn(Text.literal("Szukaj"), left + pw - 80, 34, 80, () -> { query = box.getText(); page = 0; search(); });

        var list = hits;
        for (int i = 0; i < Math.min(list.size(), per); i++) {
            var h = list.get(i);
            if (!states.containsKey(h.slug()) && ModrinthApi.alreadyInstalled(h.slug())) states.put(h.slug(), St.DONE);
            St st = states.getOrDefault(h.slug(), St.IDLE);
            Text label = switch (st) {
                case IDLE -> Text.literal("Zainstaluj");
                case LOADING -> Text.literal("Pobieranie…");
                case DONE -> Text.literal("✔ Gotowe").formatted(Formatting.GREEN);
                case ERROR -> Text.literal("Ponów").formatted(Formatting.RED);
            };
            ButtonWidget b = btn(label, left + pw - 80, LIST_Y + i * PITCH + 9, 74, () -> install(h));
            b.active = st == St.IDLE || st == St.ERROR;
        }
        footer(() -> { if (page > 0) { page--; search(); } },
               () -> { if (hits.size() >= per) { page++; search(); } });
        btn(Text.literal("Pakiet FPS"), left + pw - 174, height - 28, 100, this::installFpsPack);

        if (!loaded || per != lastPer) { loaded = true; lastPer = per; search(); }
    }

    void search() {
        setStatus("Szukam…", WHITE);
        String qq = query; int pg = page, pp = per;
        CompletableFuture.runAsync(() -> {
            try {
                hits = ModrinthApi.search(qq, pg * pp, pp);
                setStatus("Wyniki: " + hits.size() + "  •  strona " + (pg + 1), DIM);
            } catch (Exception e) { setStatus("✖ Błąd wyszukiwania: " + e.getMessage(), RED); }
            refresh();
        });
    }

    void install(ModrinthApi.Hit h) {
        states.put(h.slug(), St.LOADING);
        setStatus("Pobieranie: " + h.title() + "…", WHITE);
        clearAndInit();
        CompletableFuture.runAsync(() -> {
            try {
                var files = ModrinthApi.install(h.slug(), 0);
                states.put(h.slug(), St.DONE);
                setStatus(files.isEmpty() ? "✔ " + h.title() + " jest już zainstalowany"
                        : "✔ Pobrano: " + String.join(", ", files) + " — zrestartuj grę", GREEN);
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
                try { ModrinthApi.install(s, 0); ok++; } catch (Exception ignored) {}
            }
            setStatus("✔ Pakiet FPS: pobrano " + ok + "/" + FPS_PACK.length + " — zrestartuj grę", ok > 0 ? GREEN : RED);
            refresh();
        });
    }

    // ---------- ZAINSTALOWANE ----------
    void initInstalled() {
        var all = ModManager.list();
        perInst = Math.max(2, (height - 48 - 38) / 24);
        int from = page * perInst;
        for (int i = from; i < Math.min(all.size(), from + perInst); i++) {
            String n = all.get(i);
            boolean off = n.endsWith(".disabled");
            Text label = Text.literal(off ? "✖ " : "✔ ").formatted(off ? Formatting.RED : Formatting.GREEN)
                    .append(Text.literal((ModManager.isPending(n) ? "* " : "") + trim(n, pw - 90)).formatted(Formatting.WHITE));
            int y = 38 + (i - from) * 24;
            btn(label, left, y, pw - 54, () -> { ModManager.queueToggle(n); setStatus("Zmiana zadziała po zamknięciu gry", GREEN); clearAndInit(); });
            btn(Text.literal("Usuń").formatted(Formatting.RED), left + pw - 50, y, 50,
                    () -> { ModManager.queueDelete(n); setStatus("Usunięcie nastąpi po zamknięciu gry", GREEN); clearAndInit(); });
        }
        footer(() -> { if (page > 0) { page--; clearAndInit(); } },
               () -> { if ((page + 1) * perInst < all.size()) { page++; clearAndInit(); } });
    }

    // ---------- CONFIG ----------
    void initConfig() {
        var c = ModHubConfig.get();
        btn(Text.literal("Auto-zależności: " + (c.autoDependencies ? "TAK" : "NIE")), left, 44, pw,
                () -> { c.autoDependencies = !c.autoDependencies; ModHubConfig.save(); clearAndInit(); });
        btn(Text.literal("Loader: " + c.loader), left, 68, pw,
                () -> { c.loader = c.loader.equals("fabric") ? "quilt" : "fabric"; ModHubConfig.save(); loaded = false; clearAndInit(); });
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

    @Override
    public void renderBackground(DrawContext ctx, int mx, int my, float delta) {
        super.renderBackground(ctx, mx, my, delta);
        ctx.fill(left - 8, 4, left + pw + 8, height - 4, 0xC0101418);
        if (mode == Mode.SEARCH) drawCards(ctx, mx, my);
        if (mode == Mode.CONFIG)
            ctx.drawTextWithShadow(textRenderer, Text.literal("Zmiana loadera dotyczy wyszukiwania i instalacji modów."), left, 120, DIM);
        ctx.drawTextWithShadow(textRenderer, Text.literal(trim(status, pw)), left, height - 42, statusColor);
        if (mode != Mode.CONFIG)
            ctx.drawTextWithShadow(textRenderer, Text.literal("Strona " + (page + 1)), left + 66, height - 22, DIM);
    }

    void drawCards(DrawContext ctx, int mx, int my) {
        var list = hits;
        for (int i = 0; i < Math.min(list.size(), per); i++) {
            var h = list.get(i);
            int y = LIST_Y + i * PITCH;
            boolean hov = mx >= left && mx < left + pw && my >= y && my < y + CH;
            St st = states.getOrDefault(h.slug(), St.IDLE);
            ctx.fill(left, y, left + pw, y + CH, hov ? 0xFF2B343E : 0xFF1E252C);
            ctx.fill(left, y, left + 2, y + CH, st == St.DONE ? 0xFF3DDC6B : st == St.ERROR ? 0xFFE05555 : 0xFF3A4651);

            Identifier ic = IconCache.get(h.iconUrl());
            if (ic != null) {
                ctx.drawTexture(RenderPipelines.GUI_TEXTURED, ic, left + 7, y + 3, 0f, 0f, 32, 32, 32, 32);
            } else {
                int col = 0xFF000000 | ((h.title().hashCode() & 0x7F7F7F) + 0x303030);
                ctx.fill(left + 7, y + 3, left + 39, y + 35, col);
                String l = h.title().isEmpty() ? "?" : h.title().substring(0, 1).toUpperCase();
                ctx.drawCenteredTextWithShadow(textRenderer, Text.literal(l), left + 23, y + 15, WHITE);
            }
            int tw = pw - 46 - 88;
            ctx.drawTextWithShadow(textRenderer, Text.literal(trim(h.title(), tw)), left + 46, y + 5, WHITE);
            ctx.drawTextWithShadow(textRenderer, Text.literal(trim(h.desc(), tw)), left + 46, y + 16, GRAY);
            ctx.drawTextWithShadow(textRenderer, Text.literal("↓ " + fmt(h.downloads()) + " pobrań"), left + 46, y + 27, DIM);
        }
    }

    @Override
    public void close() { MinecraftClient.getInstance().setScreen(parent); }
}
