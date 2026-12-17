package pl.modhub;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.text.OrderedText;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/** Podgląd: więcej informacji o modzie / teksturach / shaderach przed instalacją. */
public class ModDetailScreen extends Screen {
    final ModHubScreen parent;
    final ModrinthApi.Hit hit;
    final Kind kind;
    volatile ModrinthApi.Detail d;
    ModHubScreen.St last = ModHubScreen.St.IDLE;
    int left, pw;
    List<OrderedText> descLines = List.of(), bodyLines = List.of();

    public ModDetailScreen(ModHubScreen parent, ModrinthApi.Hit hit, Kind kind) {
        super(Text.literal(hit.title()));
        this.parent = parent;
        this.hit = hit;
        this.kind = kind;
        CompletableFuture.runAsync(() -> {
            d = ModrinthApi.detail(hit.slug(), kind);
            MinecraftClient.getInstance().execute(this::clearAndInit);
        });
    }

    @Override
    protected void init() {
        pw = Math.min(width - 24, 360);
        left = (width - pw) / 2;
        last = parent.states.getOrDefault(hit.slug(), ModHubScreen.St.IDLE);
        Text label = switch (last) {
            case IDLE -> Text.literal("Zainstaluj");
            case LOADING -> Text.literal("Pobieranie…");
            case DONE -> Text.literal("✔ Gotowe").formatted(Formatting.GREEN);
            case ERROR -> Text.literal("Ponów").formatted(Formatting.RED);
        };
        ButtonWidget install = ButtonWidget.builder(label, b -> parent.install(hit))
                .dimensions(left + pw - 130, height - 28, 130, 20).build();
        install.active = last == ModHubScreen.St.IDLE || last == ModHubScreen.St.ERROR;
        addDrawableChild(install);
        addDrawableChild(ButtonWidget.builder(Text.literal("← Wstecz"), b -> close())
                .dimensions(left, height - 28, 80, 20).build());
        var dd = d;
        if (dd != null) {
            descLines = textRenderer.wrapLines(Text.literal(dd.desc), pw - 20);
            bodyLines = dd.body.isEmpty() ? List.of() : textRenderer.wrapLines(Text.literal(dd.body), pw - 20);
        }
    }

    @Override
    public void tick() {
        super.tick();
        if (parent.states.getOrDefault(hit.slug(), ModHubScreen.St.IDLE) != last) clearAndInit();
    }

    String trim(String s) { return textRenderer.trimToWidth(s, pw - 20); }

    @Override
    public void renderBackground(DrawContext ctx, int mx, int my, float delta) {
        super.renderBackground(ctx, mx, my, delta);
        ctx.fill(left - 8, 4, left + pw + 8, height - 4, 0xC0101418);
        var dd = d;
        int x = left + 10, y = 12;
        ModHubScreen.drawIconTile(ctx, textRenderer, dd != null && dd.iconUrl != null ? dd.iconUrl : hit.iconUrl(), hit.title(), x, y);
        ctx.drawTextWithShadow(textRenderer, Text.literal(trim(hit.title())), x + 40, y + 2, ModHubScreen.WHITE);
        if (dd == null) {
            ctx.drawTextWithShadow(textRenderer, Text.literal("Wczytywanie szczegółów…"), x + 40, y + 14, ModHubScreen.DIM);
        } else {
            ctx.drawTextWithShadow(textRenderer, Text.literal(trim("autor: " + (dd.author.isEmpty() ? "?" : dd.author)
                    + (dd.versionName == null || dd.versionName.isEmpty() ? "" : "  •  wersja " + dd.versionName))), x + 40, y + 13, ModHubScreen.GRAY);
            ctx.drawTextWithShadow(textRenderer, Text.literal("↓ " + ModHubScreen.fmt(dd.downloads) + " pobrań  •  "
                    + ModHubScreen.fmt(dd.followers) + " obserwujących"), x + 40, y + 24, ModHubScreen.DIM);

            int ty = y + 42, maxY = height - 50;
            String[] info = {
                    "Kategorie: " + (dd.categories.isEmpty() ? "—" : String.join(", ", dd.categories)),
                    "Wersje MC: " + (dd.versions.isEmpty() ? "—" : String.join(", ", dd.versions)),
                    "Licencja: " + (dd.license.isEmpty() ? "—" : dd.license),
                    kind == Kind.MOD ? "Wymaga: " + (dd.deps.isEmpty() ? "nic dodatkowego" : String.join(", ", dd.deps)) : ""
            };
            for (String line : info) {
                if (line.isEmpty()) continue;
                ctx.drawTextWithShadow(textRenderer, Text.literal(trim(line)), x, ty, ModHubScreen.GRAY);
                ty += 11;
            }
            ty += 4;
            for (OrderedText l : descLines) {
                if (ty > maxY) break;
                ctx.drawTextWithShadow(textRenderer, l, x, ty, ModHubScreen.WHITE);
                ty += 11;
            }
            ty += 4;
            for (OrderedText l : bodyLines) {
                if (ty > maxY) break;
                ctx.drawTextWithShadow(textRenderer, l, x, ty, ModHubScreen.DIM);
                ty += 11;
            }
            if (dd.error != null)
                ctx.drawTextWithShadow(textRenderer, Text.literal(trim("✖ " + dd.error)), x, height - 62, ModHubScreen.RED);
        }
        ctx.drawTextWithShadow(textRenderer, Text.literal(trim(parent.status)), left, height - 42, parent.statusColor);
    }

    @Override
    public void close() { MinecraftClient.getInstance().setScreen(parent); }
}
