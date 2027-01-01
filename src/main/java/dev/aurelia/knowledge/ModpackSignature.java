package dev.aurelia.knowledge;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collection;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeSet;

/**
 * Computes deterministic SHA-256 modpack signatures from schema version, installed mod versions,
 * and enabled datapack IDs. Pure Java with no Minecraft runtime dependencies.
 */
public final class ModpackSignature {

    public static final int SCHEMA_VERSION = 2;
    private static final HexFormat HEX = HexFormat.of();

    private ModpackSignature() {
    }

    /**
     * Computes the full modpack signature combining schema version, sorted {@code mod_id=version}
     * pairs, and sorted enabled pack IDs.
     */
    public static String compute(
            int schemaVersion,
            Collection<String> modIdVersions,
            Collection<String> enabledPackIds
    ) {
        TreeSet<String> sortedMods = normalizeEntries(modIdVersions);
        TreeSet<String> sortedPacks = normalizeEntries(enabledPackIds);

        StringBuilder canonical = new StringBuilder(256);
        canonical.append("schema=").append(schemaVersion).append('\n');
        canonical.append("mods=").append(String.join("\n", sortedMods)).append('\n');
        canonical.append("packs=").append(String.join("\n", sortedPacks)).append('\n');
        return sha256Hex(canonical.toString());
    }

    /**
     * Convenience overload accepting a map of {@code mod_id -> version}.
     */
    public static String compute(
            int schemaVersion,
            Map<String, String> modVersions,
            Collection<String> enabledPackIds
    ) {
        TreeSet<String> entries = new TreeSet<>();
        if (modVersions != null) {
            for (Map.Entry<String, String> e : modVersions.entrySet()) {
                if (e.getKey() == null || e.getKey().isBlank()) {
                    continue;
                }
                String version = e.getValue() == null ? "unknown" : e.getValue().trim();
                entries.add(e.getKey().trim() + "=" + version);
            }
        }
        return compute(schemaVersion, entries, enabledPackIds);
    }

    /**
     * Computes a mods-only signature used to match optional client-side enrichment deltas
     * (JEI/EMI recipes and client block colors) even when server datapack IDs differ from client packs.
     */
    public static String computeModsOnly(int schemaVersion, Collection<String> modIdVersions) {
        TreeSet<String> sortedMods = normalizeEntries(modIdVersions);
        StringBuilder canonical = new StringBuilder(256);
        canonical.append("schema=").append(schemaVersion).append('\n');
        canonical.append("mods_only=").append(String.join("\n", sortedMods)).append('\n');
        return sha256Hex(canonical.toString());
    }

    public static String shortHash(String signature) {
        if (signature == null || signature.isEmpty()) {
            return "none";
        }
        return signature.length() <= 12 ? signature : signature.substring(0, 12);
    }

    private static TreeSet<String> normalizeEntries(Collection<String> raw) {
        TreeSet<String> sorted = new TreeSet<>();
        if (raw == null) {
            return sorted;
        }
        for (String item : raw) {
            if (item == null) {
                continue;
            }
            String trimmed = item.trim();
            if (!trimmed.isEmpty()) {
                sorted.add(trimmed);
            }
        }
        return sorted;
    }

    private static String sha256Hex(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            return HEX.formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 MessageDigest unavailable", e);
        }
    }
}
