package pl.modhub;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.text.Text;
import java.util.List;
import java.util.concurrent.CompletableFuture;

public class ModHubScreen extends Screen {
    enum Mode { SEARCH, INSTALLED, CONFIG }
    static final int PER = 5;
    static final String[] FPS_PACK = {"sodium", "lithium", "ferrite-core", "modernfix", "entityculling", "immediatelyfast"};

    final Screen parent;
    Mode mode = Mode.SEARCH;
    String query = "";
    int page = 0;
    boolean loaded = false;
    volatile List<ModrinthApi.Hit> hits = List.of();
    volatile String status = "";
    TextFieldWidget box;

    public ModHubScreen(Screen parent) { super(Text.literal("Mod Hub")); this.parent = parent; }

    void refresh() { MinecraftClient.getInstance().execute(this::clearAndInit); }

    void btn(String t, int x, int y, int w, Runnable r) {
        addDrawableChild(ButtonWidget.builder(Text.literal(textRenderer.trimToWidth(t, w - 8)), b -> r.run())
                .dimensions(x, y, w, 20).build());
    }

    @Override
    protected void init() {
        int cx = width / 2, left = cx - 150;
        btn("Szukaj", left, 10, 98, () -> { mode = Mode.SEARCH; page = 0; clearAndInit(); });
        btn("Zainstalowane", left + 101, 10, 98, () -> { mode = Mode.INSTALLED; page = 0; clearAndInit(); });
        btn("Config", left + 202, 10, 98, () -> { mode = Mode.CONFIG; clearAndInit(); });
        btn("Zamknij", cx - 50, height - 28, 100, this::close);
        switch (mode) {
            case SEARCH -> initSearch(left);
            case INSTALLED -> initInstalled(left);
            case CONFIG -> initConfig(left);
        }
    }

    void initSearch(int left) {
        box = new TextFieldWidget(textRenderer, left, 38, 210, 20, Text.empty());
        box.setText(query);
        addDrawableChild(box);
        btn("Szukaj", left + 214, 38, 86, () -> { query = box.getText(); page = 0; search(); });
        int y = 64;
        for (var h : hits) {
            btn("Zainstaluj: " + h.title() + " (" + h.downloads() / 1000 + "k)", left, y, 300, () -> install(h.slug()));
            y += 22;
        }
        btn("<", left, 180, 40, () -> { if (page > 0) { page--; search(); } });
        btn(">", left + 44, 180, 40, () -> { page++; search(); });
        btn("Pakiet FPS", left + 150, 180, 150, this::installFpsPack);
        if (!loaded) { loaded = true; search(); }
    }

    void initInstalled(int left) {
        var all = ModManager.list();
        int from = page * PER, y = 40;
        for (int i = from; i < Math.min(all.size(), from + PER); i++) {
            String n = all.get(i);
            String label = (n.endsWith(".disabled") ? "[OFF] " : "[ON] ") + (ModManager.isPending(n) ? "* " : "") + n;
            btn(label, left, y, 250, () -> { ModManager.queueToggle(n); status = "Zmiana po restarcie gry"; clearAndInit(); });
            btn("Usuń", left + 254, y, 46, () -> { ModManager.queueDelete(n); status = "Usunięcie po restarcie gry"; clearAndInit(); });
            y += 22;
        }
        btn("<", left, 160, 40, () -> { if (page > 0) { page--; clearAndInit(); } });
        btn(">", left + 44, 160, 40, () -> { if ((page + 1) * PER < all.size()) { page++; clearAndInit(); } });
    }

    void initConfig(int left) {
        var c = ModHubConfig.get();
        btn("Auto-zależności: " + (c.autoDependencies ? "TAK" : "NIE"), left, 44, 300,
                () -> { c.autoDependencies = !c.autoDependencies; ModHubConfig.save(); clearAndInit(); });
        btn("Loader: " + c.loader, left, 68, 300,
                () -> { c.loader = c.loader.equals("fabric") ? "quilt" : "fabric"; ModHubConfig.save(); clearAndInit(); });
        btn("Wersja MC: " + c.gameVersion() + (c.versionOverride.isBlank() ? " (auto)" : " (ręczna)"), left, 92, 300,
                () -> { c.versionOverride = ""; ModHubConfig.save(); clearAndInit(); });
    }

    void search() {
        status = "Szukam…";
        CompletableFuture.runAsync(() -> {
            try { hits = ModrinthApi.search(query, page * PER, PER); status = "Wyniki: " + hits.size() + " (strona " + (page + 1) + ")"; }
            catch (Exception e) { status = "Błąd: " + e.getMessage(); }
            refresh();
        });
    }

    void install(String slug) {
        status = "Instaluję " + slug + "…";
        CompletableFuture.runAsync(() -> {
            try {
                var l = ModrinthApi.install(slug, 0);
                status = l.isEmpty() ? "Już zainstalowany" : "Zainstalowano: " + String.join(", ", l) + " (restart gry)";
            } catch (Exception e) { status = "Błąd: " + e.getMessage(); }
            refresh();
        });
    }

    void installFpsPack() {
        status = "Instaluję pakiet FPS…";
        CompletableFuture.runAsync(() -> {
            int ok = 0;
            for (String s : FPS_PACK) {
                try { ModrinthApi.install(s, 0); ok++; } catch (Exception ignored) {}
            }
            status = "Pakiet FPS: " + ok + "/" + FPS_PACK.length + " (restart gry)";
            refresh();
        });
    }

    @Override
    public void render(DrawContext ctx, int mx, int my, float delta) {
        super.render(ctx, mx, my, delta);
        ctx.drawCenteredTextWithShadow(textRenderer, Text.literal(textRenderer.trimToWidth(status, width - 20)),
                width / 2, height - 42, 0xFFFFFF);
    }

    @Override
    public void close() { MinecraftClient.getInstance().setScreen(parent); }
}
