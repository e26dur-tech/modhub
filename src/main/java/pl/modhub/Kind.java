package pl.modhub;

import net.fabricmc.loader.api.FabricLoader;
import java.nio.file.Path;

public enum Kind {
    MOD("Mody", "mod", "mods"),
    PACK("Tekstury", "resourcepack", "resourcepacks"),
    SHADER("Shadery", "shader", "shaderpacks");

    public final String label, type, folder;

    Kind(String label, String type, String folder) { this.label = label; this.type = type; this.folder = folder; }

    public static Kind ofType(String t) {
        for (Kind k : values()) if (k.type.equals(t)) return k;
        return null;
    }

    public Path dir() { return FabricLoader.getInstance().getGameDir().resolve(folder); }

    public boolean matches(String name) {
        return this == MOD ? (name.endsWith(".jar") || name.endsWith(".jar.disabled")) : name.endsWith(".zip");
    }
}
