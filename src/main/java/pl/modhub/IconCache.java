package pl.modhub;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.texture.NativeImageBackedTexture;
import net.minecraft.util.Identifier;
import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.http.HttpResponse.BodyHandlers;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/** Pobiera ikony modów z Modrinth i zamienia je na tekstury 32x32. Zwraca null, dopóki ikona się nie wczyta. */
public class IconCache {
    private static final Map<String, Identifier> ready = new ConcurrentHashMap<>();
    private static final Set<String> busy = ConcurrentHashMap.newKeySet();
    private static int counter = 0;

    public static Identifier get(String url) {
        if (url == null || url.isBlank()) return null;
        Identifier id = ready.get(url);
        if (id != null) return id;
        if (busy.add(url)) CompletableFuture.runAsync(() -> load(url));
        return null;
    }

    private static void load(String url) {
        try {
            byte[] raw = ModrinthApi.HTTP.send(ModrinthApi.req(url), BodyHandlers.ofByteArray()).body();
            BufferedImage src = ImageIO.read(new ByteArrayInputStream(raw));
            if (src == null) {
                // Java nie czyta WebP: pobierz tę samą ikonę przekonwertowaną na PNG przez wsrv.nl
                String proxy = "https://wsrv.nl/?url=" + ModrinthApi.enc(url) + "&w=64&h=64&output=png";
                raw = ModrinthApi.HTTP.send(ModrinthApi.req(proxy), BodyHandlers.ofByteArray()).body();
                src = ImageIO.read(new ByteArrayInputStream(raw));
            }
            if (src == null) return; // nadal nieczytelna -> zostaje zastępczy kafelek z literą
            BufferedImage dst = new BufferedImage(32, 32, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = dst.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(src, 0, 0, 32, 32, null);
            g.dispose();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(dst, "png", out);
            NativeImage img = NativeImage.read(new ByteArrayInputStream(out.toByteArray()));
            MinecraftClient mc = MinecraftClient.getInstance();
            mc.execute(() -> {
                Identifier id = Identifier.of("modhub", "icon/" + (counter++));
                mc.getTextureManager().registerTexture(id, new NativeImageBackedTexture(() -> "modhub icon", img));
                ready.put(url, id);
            });
        } catch (Exception ignored) {}
    }
}
