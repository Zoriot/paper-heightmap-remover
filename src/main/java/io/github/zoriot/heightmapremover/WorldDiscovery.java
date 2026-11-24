package io.github.zoriot.heightmapremover;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

final class WorldDiscovery {
    record World(Path root, List<Path> regions) {}

    static World discover(Path serverRoot, Path explicitWorld) throws IOException {
        Path root = explicitWorld != null ? explicitWorld : resolveConfiguredWorld(serverRoot);
        root = root.toAbsolutePath().normalize();
        if (!Files.isDirectory(root)) throw new IOException("World directory does not exist: " + root);
        List<Path> regions = new ArrayList<>();
        addRegionDirectory(root.resolve("region"), regions);
        addRegionDirectory(root.resolve("DIM-1").resolve("region"), regions);
        addRegionDirectory(root.resolve("DIM1").resolve("region"), regions);
        Path dimensions = root.resolve("dimensions");
        if (Files.isDirectory(dimensions)) {
            try (DirectoryStream<Path> namespaces = Files.newDirectoryStream(dimensions)) {
                for (Path namespace : namespaces) {
                    if (!Files.isDirectory(namespace)) continue;
                    try (DirectoryStream<Path> keys = Files.newDirectoryStream(namespace)) {
                        for (Path key : keys) addRegionDirectory(key.resolve("region"), regions);
                    }
                }
            }
        }
        if (regions.isEmpty()) throw new IOException("No Anvil region files found below " + root);
        regions.sort(Comparator.comparing(Path::toString));
        return new World(root, regions);
    }

    private static Path resolveConfiguredWorld(Path serverRoot) throws IOException {
        Path bukkit = serverRoot.resolve("bukkit.yml");
        Path properties = serverRoot.resolve("server.properties");
        String container = readYamlValue(bukkit, "world-container");
        String levelName = readPropertiesValue(properties, "level-name");
        if (levelName == null || levelName.isBlank()) levelName = "world";
        if (container == null || container.isBlank()) container = ".";
        Path containerPath = Paths.get(container);
        if (containerPath.isAbsolute()) throw new IOException("bukkit.yml world-container must be relative");
        Path resolvedServer = serverRoot.toAbsolutePath().normalize();
        Path world = resolvedServer.resolve(containerPath).resolve(levelName).normalize();
        if (!world.startsWith(resolvedServer)) throw new IOException("Configured world path escapes server directory");
        return world;
    }

    private static void addRegionDirectory(Path directory, List<Path> result) throws IOException {
        if (!Files.isDirectory(directory)) return;
        try (DirectoryStream<Path> files = Files.newDirectoryStream(directory, "r.*.*.mca")) {
            for (Path file : files) if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) result.add(file);
        }
    }

    private static String readPropertiesValue(Path file, String key) throws IOException {
        if (!Files.exists(file)) return null;
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            String trimmed = line.trim();
            if (trimmed.startsWith("#") || !trimmed.startsWith(key + "=")) continue;
            return trimmed.substring(key.length() + 1).trim();
        }
        return null;
    }

    private static String readYamlValue(Path file, String key) throws IOException {
        if (!Files.exists(file)) return null;
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            String trimmed = line.trim();
            if (trimmed.startsWith("#") || !trimmed.startsWith(key + ":")) continue;
            String value = trimmed.substring(key.length() + 1).trim();
            if (value.startsWith("\"") && value.endsWith("\"")) value = value.substring(1, value.length() - 1);
            if (value.startsWith("'") && value.endsWith("'")) value = value.substring(1, value.length() - 1);
            return value;
        }
        return null;
    }
}
