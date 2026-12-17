package pl.modhub;

import com.google.gson.*;
import net.fabricmc.loader.api.FabricLoader;
import java.nio.file.*;

public class ModHubConfig {
    public boolean autoDependencies = true;
    public String loader = "fabric";
    public String versionOverride = "";
    private static ModHubConfig inst;

    static Path file() { return FabricLoader.getInstance().getConfigDir().resolve("modhub.json"); }

    public static ModHubConfig get() {
        if (inst == null) {
            try { inst = new Gson().fromJson(Files.readString(file()), ModHubConfig.class); } catch (Exception ignored) {}
            if (inst == null) inst = new ModHubConfig();
        }
        return inst;
    }

    public static void save() {
        try { Files.writeString(file(), new GsonBuilder().setPrettyPrinting().create().toJson(get())); } catch (Exception ignored) {}
    }

    public String gameVersion() {
        return versionOverride.isBlank() ? net.fabricmc.loader.api.FabricLoader.getInstance().getModContainer("minecraft").get().getMetadata().getVersion().getFriendlyString() : versionOverride;
    }
}
