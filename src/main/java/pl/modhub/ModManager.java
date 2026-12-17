package pl.modhub;

import net.fabricmc.loader.api.FabricLoader;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/** Załadowane .jar są zablokowane (zwłaszcza na Windows), więc zmiany wykonujemy po zamknięciu gry. */
public class ModManager {
    private static final List<String[]> pending = new ArrayList<>();
    private static final Set<String> pendingNames = new HashSet<>();
    private static boolean hook;

    public static Path dir() { return FabricLoader.getInstance().getGameDir().resolve("mods"); }

    public static List<String> list() {
        try (var s = Files.list(dir())) {
            return s.map(p -> p.getFileName().toString())
                    .filter(n -> n.endsWith(".jar") || n.endsWith(".jar.disabled"))
                    .sorted(String.CASE_INSENSITIVE_ORDER).toList();
        } catch (IOException e) { return List.of(); }
    }

    public static synchronized boolean isPending(String n) { return pendingNames.contains(n); }

    public static synchronized void queueToggle(String name) {
        String to = name.endsWith(".disabled") ? name.substring(0, name.length() - 9) : name + ".disabled";
        add(new String[]{"mv", name, to}, name);
    }

    public static synchronized void queueDelete(String name) { add(new String[]{"rm", name}, name); }

    private static void add(String[] op, String name) {
        if (pendingNames.add(name)) pending.add(op);
        if (!hook) { hook = true; Runtime.getRuntime().addShutdownHook(new Thread(ModManager::run)); }
    }

    private static void run() {
        if (pending.isEmpty()) return;
        try {
            boolean win = System.getProperty("os.name").toLowerCase().contains("win");
            Path d = dir();
            StringBuilder sb = new StringBuilder();
            if (win) {
                sb.append("@echo off\r\nping -n 4 127.0.0.1 >nul\r\n");
                for (String[] o : pending) {
                    if (o[0].equals("mv")) sb.append("move /Y \"").append(d.resolve(o[1])).append("\" \"").append(d.resolve(o[2])).append("\"\r\n");
                    else sb.append("del /F /Q \"").append(d.resolve(o[1])).append("\"\r\n");
                }
                sb.append("del \"%~f0\"\r\n");
                Path bat = Files.createTempFile("modhub", ".bat");
                Files.writeString(bat, sb.toString());
                new ProcessBuilder("cmd", "/c", "start", "/min", "", bat.toString()).start();
            } else {
                sb.append("sleep 3;");
                for (String[] o : pending) {
                    if (o[0].equals("mv")) sb.append(" mv -f ").append(q(d.resolve(o[1]))).append(' ').append(q(d.resolve(o[2]))).append(';');
                    else sb.append(" rm -f ").append(q(d.resolve(o[1]))).append(';');
                }
                new ProcessBuilder("sh", "-c", "(" + sb + ") >/dev/null 2>&1 &").start();
            }
        } catch (Exception ignored) {}
    }

    private static String q(Path p) { return "'" + p.toString().replace("'", "'\\''") + "'"; }
}
