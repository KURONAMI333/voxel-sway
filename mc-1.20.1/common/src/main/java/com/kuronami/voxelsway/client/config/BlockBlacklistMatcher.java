package com.kuronami.voxelsway.client.config;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Immutable matcher for user-configured {@code blockBlacklist} entries supporting both exact block
 * IDs ({@code "modid:block_name"}) and namespace wildcards ({@code "modid:*"}).
 */
public final class BlockBlacklistMatcher {

    public static final BlockBlacklistMatcher EMPTY = new BlockBlacklistMatcher(List.of(), Set.of(), Set.of());

    private final List<String> normalizedEntries;
    private final Set<String> exactIds;
    private final Set<String> wildcardNamespaces;

    private BlockBlacklistMatcher(List<String> normalizedEntries,
                                  Set<String> exactIds,
                                  Set<String> wildcardNamespaces) {
        this.normalizedEntries = normalizedEntries;
        this.exactIds = exactIds;
        this.wildcardNamespaces = wildcardNamespaces;
    }

    public static BlockBlacklistMatcher compile(List<? extends String> entries) {
        if (entries == null || entries.isEmpty()) {
            return EMPTY;
        }
        List<String> normalized = new ArrayList<>(entries.size());
        Set<String> exact = new HashSet<>();
        Set<String> wildcards = new HashSet<>();
        for (String raw : entries) {
            if (raw == null) {
                continue;
            }
            String s = raw.trim().toLowerCase(Locale.ROOT);
            if (s.isEmpty()) {
                continue;
            }
            int colon = s.indexOf(':');
            if (colon <= 0 || colon == s.length() - 1) {
                continue;
            }
            String ns = s.substring(0, colon).trim();
            String path = s.substring(colon + 1).trim();
            if (ns.isEmpty() || path.isEmpty()) {
                continue;
            }
            if ("*".equals(path)) {
                wildcards.add(ns);
                normalized.add(ns + ":*");
            } else {
                String canonical = ns + ":" + path;
                exact.add(canonical);
                normalized.add(canonical);
            }
        }
        if (normalized.isEmpty()) {
            return EMPTY;
        }
        return new BlockBlacklistMatcher(
                List.copyOf(normalized),
                Set.copyOf(exact),
                Set.copyOf(wildcards));
    }

    public boolean isEmpty() {
        return exactIds.isEmpty() && wildcardNamespaces.isEmpty();
    }

    public List<String> normalizedEntries() {
        return normalizedEntries;
    }

    public boolean matches(String namespace, String path) {
        if (isEmpty() || namespace == null || path == null) {
            return false;
        }
        String ns = namespace.toLowerCase(Locale.ROOT);
        if (wildcardNamespaces.contains(ns)) {
            return true;
        }
        return exactIds.contains(ns + ":" + path.toLowerCase(Locale.ROOT));
    }

    public boolean matches(String blockId) {
        if (isEmpty() || blockId == null) {
            return false;
        }
        int colon = blockId.indexOf(':');
        if (colon <= 0 || colon == blockId.length() - 1) {
            return false;
        }
        return matches(blockId.substring(0, colon), blockId.substring(colon + 1));
    }

    @Override
    public boolean equals(Object o) {
        return this == o
                || (o instanceof BlockBlacklistMatcher other
                && normalizedEntries.equals(other.normalizedEntries));
    }

    @Override
    public int hashCode() {
        return normalizedEntries.hashCode();
    }
}
