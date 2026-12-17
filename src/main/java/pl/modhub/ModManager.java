package pl.modhub;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/** Operacje na plikach. Załadowane pliki bywają zablokowane (Windows), więc wtedy zmiana jest wykonywana po zamknięciu gry. */
public class ModManager {
    private static final List<Path[]> pending = new ArrayList<>(); // {from, to} = przenieś, {from} = usuń
    private static boolean hook;

    public static List<String> list(Kind k) {
        try (var s = Files.list(k.dir())) {
            return s.map(p -> p.getFileName().toString()).filter(k::matches)
                    .sorted(String.CASE_INSENSITIVE_ORDER).toList();
        } catch (IOException e) { return List.of(); }
    }

    /** true = zrobione od razu, false = zaplanowane na zamknięcie gry. */
    public static synchronized boolean delete(Path p, boolean queueOnly) {
        if (!queueOnly) {
            try { Files.delete(p); return true; } catch (IOException ignored) {}
        }
        add(new Path[]{p});
        return false;
    }

    public static synchronized boolean rename(Path from, Path to, boolean queueOnly) {
        if (!queueOnly) {
            try { Files.move(from, to); return true; } catch (IOException ignored) {}
        }
        add(new Path[]{from, to});
        return false;
    }

    private static void add(Path[] op) {
        pending.add(op);
        if (!hook) { hook = true; Runtime.getRuntime().addShutdownHook(new Thread(ModManager::run)); }
    }

    private static void run() {
        if (pending.isEmpty()) return;
        try {
            boolean win = System.getProperty("os.name").toLowerCase().contains("win");
            StringBuilder sb = new StringBuilder();
            if (win) {
                sb.append("@echo off\r\nping -n 4 127.0.0.1 >nul\r\n");
                for (Path[] o : pending) {
                    if (o.length == 2) sb.append("move /Y \"").append(o[0]).append("\" \"").append(o[1]).append("\"\r\n");
                    else sb.append("del /F /Q \"").append(o[0]).append("\"\r\n");
                }
                sb.append("del \"%~f0\"\r\n");
                Path bat = Files.createTempFile("modhub", ".bat");
                Files.writeString(bat, sb.toString());
                new ProcessBuilder("cmd", "/c", "start", "/min", "", bat.toString()).start();
            } else {
                sb.append("sleep 3;");
                for (Path[] o : pending) {
                    if (o.length == 2) sb.append(" mv -f ").append(q(o[0])).append(' ').append(q(o[1])).append(';');
                    else sb.append(" rm -f ").append(q(o[0])).append(';');
                }
                new ProcessBuilder("sh", "-c", "(" + sb + ") >/dev/null 2>&1 &").start();
            }
        } catch (Exception ignored) {}
    }

    private static String q(Path p) { return "'" + p.toString().replace("'", "'\\''") + "'"; }
}
