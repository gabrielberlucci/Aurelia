package dev.aurelia.knowledge;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Full-text token-scored search index over parsed Patchouli, GuideME, and Modonomicon entries.
 * Returns concise contextual snippets capped for Muse's token budget.
 * Pure Java with no Minecraft runtime dependencies.
 */
public final class BookIndex {

    public static final int DEFAULT_LIMIT = 10;
    public static final int MAX_LIMIT = 50;
    public static final int SNIPPET_MAX_CHARS = 240;

    public static final Set<String> VALID_SOURCES = Set.of(
            GuidebookParser.SOURCE_PATCHOULI,
            GuidebookParser.SOURCE_GUIDEME,
            GuidebookParser.SOURCE_MODONOMICON
    );

    private final List<BookEntry> entries;

    public BookIndex(List<BookEntry> rawEntries) {
        Map<String, BookEntry> dedup = new LinkedHashMap<>();
        if (rawEntries != null) {
            for (BookEntry entry : rawEntries) {
                if (entry == null || entry.id() == null || entry.id().isBlank()) {
                    continue;
                }
                dedup.putIfAbsent(entry.id(), entry.normalized());
            }
        }
        List<BookEntry> sorted = new ArrayList<>(dedup.values());
        sorted.sort(Comparator.comparing(BookEntry::id));
        this.entries = List.copyOf(sorted);
    }

    public static BookIndex empty() {
        return new BookIndex(List.of());
    }

    public int size() {
        return entries.size();
    }

    public List<BookEntry> entries() {
        return entries;
    }

    public SearchResult search(BookSearchQuery query) {
        int limit = Math.clamp(query.limit() > 0 ? query.limit() : DEFAULT_LIMIT, 1, MAX_LIMIT);
        String q = clean(query.q());
        String modFilter = clean(query.mod());
        String bookFilter = clean(query.book());
        String sourceFilter = clean(query.source());

        List<String> tokens = q.isEmpty() ? List.of() : RecipeIndex.tokenize(q);
        List<ScoredBook> scored = new ArrayList<>();

        for (BookEntry entry : entries) {
            if (!modFilter.isEmpty() && !entry.modId().equals(modFilter)) {
                continue;
            }
            if (!sourceFilter.isEmpty() && !entry.source().equals(sourceFilter)) {
                continue;
            }
            if (!bookFilter.isEmpty() && !matchesBook(entry, bookFilter)) {
                continue;
            }

            int score = 1;
            if (!tokens.isEmpty()) {
                score = scoreEntry(entry, q, tokens);
                if (score <= 0) {
                    continue;
                }
            }
            String snippet = buildSnippet(entry.body(), tokens);
            scored.add(new ScoredBook(entry, score, snippet));
        }

        scored.sort(Comparator.comparingInt(ScoredBook::score).reversed()
                .thenComparing(sb -> sb.entry().title())
                .thenComparing(sb -> sb.entry().id()));

        int totalMatches = scored.size();
        boolean truncated = totalMatches > limit;
        List<ScoredBook> limited = truncated ? List.copyOf(scored.subList(0, limit)) : List.copyOf(scored);
        return new SearchResult(totalMatches, truncated, limited);
    }

    public static Map<String, Object> toResultMap(ScoredBook scored) {
        BookEntry entry = scored.entry();
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", entry.id());
        map.put("source", entry.source());
        map.put("mod_id", entry.modId());
        map.put("book_id", entry.bookId());
        map.put("book_title", entry.bookTitle());
        map.put("category", entry.category());
        map.put("title", entry.title());
        map.put("snippet", scored.snippet());
        map.put("referenced_items", entry.referencedItems());
        map.put("score", scored.score());
        return map;
    }

    private static boolean matchesBook(BookEntry entry, String bookFilter) {
        return entry.bookId().equals(bookFilter)
                || (entry.modId() + ":" + entry.bookId()).equals(bookFilter)
                || entry.bookTitle().toLowerCase(Locale.ROOT).contains(bookFilter);
    }

    private static int scoreEntry(BookEntry entry, String rawQuery, List<String> tokens) {
        String title = entry.title().toLowerCase(Locale.ROOT);
        String bookTitle = entry.bookTitle().toLowerCase(Locale.ROOT);
        String category = entry.category().toLowerCase(Locale.ROOT);
        String body = entry.body().toLowerCase(Locale.ROOT);
        String refs = String.join(" ", entry.referencedItems()).toLowerCase(Locale.ROOT);

        int score = 0;
        for (String tok : tokens) {
            int tokScore = 0;
            if (title.contains(tok)) {
                tokScore += title.equals(tok) ? 10 : 6;
            }
            if (refs.contains(tok)) {
                tokScore += 5;
            }
            if (bookTitle.contains(tok)) {
                tokScore += 3;
            }
            if (category.contains(tok)) {
                tokScore += 3;
            }
            if (body.contains(tok)) {
                tokScore += 1 + Math.min(3, countOccurrences(body, tok) - 1);
            }
            if (tokScore == 0) {
                return 0;
            }
            score += tokScore;
        }
        if (title.contains(rawQuery)) {
            score += 8;
        } else if (body.contains(rawQuery)) {
            score += 3;
        }
        return score;
    }

    static String buildSnippet(String body, List<String> tokens) {
        if (body == null || body.isBlank()) {
            return "";
        }
        String singleLine = body.replace('\n', ' ').replaceAll("\\s+", " ").trim();
        if (singleLine.length() <= SNIPPET_MAX_CHARS) {
            return singleLine;
        }
        int matchIdx = -1;
        String lower = singleLine.toLowerCase(Locale.ROOT);
        for (String tok : tokens) {
            int idx = lower.indexOf(tok);
            if (idx >= 0) {
                matchIdx = idx;
                break;
            }
        }
        if (matchIdx <= 0) {
            return singleLine.substring(0, SNIPPET_MAX_CHARS).trim() + "...";
        }
        int start = Math.max(0, matchIdx - 70);
        int end = Math.min(singleLine.length(), start + SNIPPET_MAX_CHARS);
        if (end - start < SNIPPET_MAX_CHARS && start > 0) {
            start = Math.max(0, end - SNIPPET_MAX_CHARS);
        }
        String prefix = start > 0 ? "..." : "";
        String suffix = end < singleLine.length() ? "..." : "";
        return prefix + singleLine.substring(start, end).trim() + suffix;
    }

    private static int countOccurrences(String haystack, String needle) {
        int count = 0;
        int idx = 0;
        while ((idx = haystack.indexOf(needle, idx)) >= 0 && count < 10) {
            count++;
            idx += needle.length();
        }
        return count;
    }

    private static String clean(@Nullable String raw) {
        return raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
    }

    public record BookEntry(
            String id,
            String source,
            String modId,
            String bookId,
            String bookTitle,
            String category,
            String title,
            String body,
            List<String> referencedItems,
            String resourcePath
    ) {
        public BookEntry normalized() {
            return new BookEntry(
                    id.trim().toLowerCase(Locale.ROOT),
                    source == null ? "" : source.trim().toLowerCase(Locale.ROOT),
                    modId == null ? "" : modId.trim().toLowerCase(Locale.ROOT),
                    bookId == null ? "" : bookId.trim().toLowerCase(Locale.ROOT),
                    bookTitle == null ? "" : bookTitle.trim(),
                    category == null ? "" : category.trim(),
                    title == null ? "" : title.trim(),
                    body == null ? "" : body.trim(),
                    referencedItems == null ? List.of() : List.copyOf(referencedItems),
                    resourcePath == null ? "" : resourcePath
            );
        }
    }

    public record BookSearchQuery(
            @Nullable String q,
            @Nullable String mod,
            @Nullable String book,
            @Nullable String source,
            int limit
    ) {
    }

    public record ScoredBook(BookEntry entry, int score, String snippet) {
    }

    public record SearchResult(int totalMatches, boolean truncated, List<ScoredBook> entries) {
    }
}
