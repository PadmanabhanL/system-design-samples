package com.dbbench.engine;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Container-level numbers the DB itself doesn't report: real memory use and on-disk size (incl. WAL/AOF).
 * "containers" may be a comma-separated list (a cluster); values are summed over all of them.
 */
public final class DockerProbe {

    private static final Pattern SIZE = Pattern.compile("([0-9.]+)\\s*([KMGT]?i?B)", Pattern.CASE_INSENSITIVE);

    private DockerProbe() {}

    private static List<String> names(String containers) {
        return Arrays.stream(containers.split(",")).map(String::trim).filter(n -> !n.isEmpty()).toList();
    }

    public static OptionalLong memoryBytes(String containers) {
        var cmd = new ArrayList<>(List.of("docker", "stats", "--no-stream", "--format", "{{.MemUsage}}"));
        cmd.addAll(names(containers));
        Optional<String> out = exec(cmd.toArray(String[]::new));
        if (out.isEmpty()) {
            return OptionalLong.empty();
        }
        long total = 0;
        for (String line : out.get().split("\\R")) {
            if (!line.isBlank()) {
                OptionalLong v = parseSize(line.split("/")[0].trim());
                if (v.isEmpty()) {
                    return OptionalLong.empty();
                }
                total += v.getAsLong();
            }
        }
        return OptionalLong.of(total);
    }

    /** Total bytes the containers have written to disk since they started (docker stats BLOCK I/O, write side). */
    public static OptionalLong blockWriteBytes(String containers) {
        var cmd = new ArrayList<>(List.of("docker", "stats", "--no-stream", "--format", "{{.BlockIO}}"));
        cmd.addAll(names(containers));
        Optional<String> out = exec(cmd.toArray(String[]::new));
        if (out.isEmpty()) {
            return OptionalLong.empty();
        }
        long total = 0;
        for (String line : out.get().split("\\R")) {
            if (!line.isBlank()) {
                OptionalLong v = parseBlockWrite(line);
                if (v.isEmpty()) {
                    return OptionalLong.empty();
                }
                total += v.getAsLong();
            }
        }
        return OptionalLong.of(total);
    }

    /** "1.04MB / 28.7kB" -> the part after the slash. */
    static OptionalLong parseBlockWrite(String blockIo) {
        int slash = blockIo.indexOf('/');
        return slash < 0 ? OptionalLong.empty() : parseSize(blockIo.substring(slash + 1).trim());
    }

    public static OptionalLong dataDirBytes(String containers, String dir) {
        long total = 0;
        for (String c : names(containers)) {
            Optional<String> out = exec("docker", "exec", c, "du", "-sk", dir);
            if (out.isEmpty()) {
                return OptionalLong.empty();
            }
            try {
                total += Long.parseLong(out.get().trim().split("\\s+")[0]) * 1024;
            } catch (NumberFormatException e) {
                return OptionalLong.empty();
            }
        }
        return OptionalLong.of(total);
    }

    static OptionalLong parseSize(String s) {
        Matcher m = SIZE.matcher(s);
        if (!m.find()) {
            return OptionalLong.empty();
        }
        double v = Double.parseDouble(m.group(1));
        String unit = m.group(2).toUpperCase();
        boolean binary = unit.contains("I");
        double base = binary ? 1024 : 1000;
        int power = switch (unit.charAt(0)) {
            case 'K' -> 1;
            case 'M' -> 2;
            case 'G' -> 3;
            case 'T' -> 4;
            default -> 0;
        };
        return OptionalLong.of((long) (v * Math.pow(base, power)));
    }

    private static Optional<String> exec(String... cmd) {
        try {
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            if (!p.waitFor(20, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return Optional.empty();
            }
            String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            return p.exitValue() == 0 ? Optional.of(out) : Optional.empty();
        } catch (IOException e) {
            return Optional.empty();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        }
    }

    /** Polls container memory in the background during a run and keeps the peak. */
    public static final class PeakMemorySampler implements AutoCloseable {
        private final String container;
        private final Thread thread;
        private volatile long peak = -1;

        public PeakMemorySampler(String container) {
            this.container = container;
            thread = Thread.ofPlatform().daemon().name("docker-mem").start(() -> {
                while (!Thread.currentThread().isInterrupted()) {
                    memoryBytes(container).ifPresent(b -> peak = Math.max(peak, b));
                    try {
                        Thread.sleep(2000);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
            });
        }

        /** Includes one final synchronous sample, so runs shorter than the poll interval still get a value. */
        public long peakBytes() {
            memoryBytes(container).ifPresent(b -> peak = Math.max(peak, b));
            return peak;
        }

        @Override
        public void close() {
            thread.interrupt();
        }
    }
}
