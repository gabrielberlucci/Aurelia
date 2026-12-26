package dev.aurelia.knowledge;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.jetbrains.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Zero-dependency parsers for Patchouli, GuideME, and Modonomicon guidebooks, including
 * {@code en_us} lang key resolution, markup stripping, and referenced item ID extraction.
 * Pure Java with no Minecraft runtime dependencies.
 */
public final class GuidebookParser {

    public static final String SOURCE_PATCHOULI = "patchouli";
    public static final String SOURCE_GUIDEME = "guideme";
    public static final String SOURCE_MODONOMICON = "modonomicon";

    private static final int MAX_BODY_CHARS = 6000;
    private static final Pattern PATCHOULI_FORMAT = Pattern.compile("\\$\\([^)]*\\)");
    private static final Pattern PATCHOULI_LINK = Pattern.compile("\\$\\(l:[^)]*\\)(.*?)\\$\\(/l\\)", Pattern.DOTALL);
    private static final Pattern MODONOMICON_LINK = Pattern.compile("\\[([^\\]]+)\\]\\(([^)]+)\\)");
    private static final Pattern ITEM_URI = Pattern.compile("item://([a-z0-9_.-]+:[a-z0-9_./-]+)");
    private static final Pattern JSX_ATTR_ID = Pattern.compile("\\b(?:id|recipe|item)\\s*=\\s*[\"']([a-z0-9_.-]+:[a-z0-9_./-]+)[\"']");
    private static final Pattern HTML_OR_JSX_TAG = Pattern.compile("</?[A-Za-z][A-Za-z0-9_.:-]*(\\s+[^>]*)?/?>");
    private static final Pattern ITEM_ID_PATTERN = Pattern.compile("^[a-z0-9_.-]+:[a-z0-9_./-]+$");
    private static final Pattern WHITESPACE = Pattern.compile("[ \\t\\r\\f\\u00a0]+");
    private static final Pattern MULTI_NEWLINE = Pattern.compile("\\n{3,}");
    private static final Pattern MARKDOWN_HEADING = Pattern.compile("^#+\\s+(.+?)\\s*$", Pattern.MULTILINE);

    private GuidebookParser() {
    }

    /**
     * Parses a collection of raw resource bytes (from {@code data/*} and mod JAR {@code assets/*})
     * into deduplicated {@link BookIndex.BookEntry} records.
     */
    public static List<BookIndex.BookEntry> parseAll(List<RawResource> resources) {
        if (resources == null || resources.isEmpty()) {
            return List.of();
        }

        // 1. Merge all en_us lang maps first so Modonomicon/Patchouli keys resolve cleanly
        Map<String, String> langMap = new HashMap<>();
        for (RawResource res : resources) {
            String path = normalizePath(res.path());
            if (isEnUsLangFile(path)) {
                mergeLangJson(res.bytes(), langMap);
            }
        }

        // 2. Gather book titles and category names for Patchouli & Modonomicon
        Map<String, String> patchouliBookTitles = new HashMap<>();
        Map<String, String> patchouliCategories = new HashMap<>();
        Map<String, String> modonomiconBookTitles = new HashMap<>();
        Map<String, String> modonomiconCategories = new HashMap<>();

        List<RawResource> patchouliEntries = new ArrayList<>();
        List<RawResource> guidemePages = new ArrayList<>();
        List<RawResource> modonomiconEntries = new ArrayList<>();

        for (RawResource res : resources) {
            String path = normalizePath(res.path());
            if (path.contains("/patchouli_books/") && path.endsWith(".json")) {
                if (path.endsWith("/book.json")) {
                    parsePatchouliBookMeta(path, res.bytes(), langMap, patchouliBookTitles);
                } else if (path.contains("/categories/") && isEnglishOrDataPath(path)) {
                    parsePatchouliCategoryMeta(path, res.bytes(), langMap, patchouliCategories);
                } else if (path.contains("/entries/") && isEnglishOrDataPath(path)) {
                    patchouliEntries.add(res);
                }
            } else if ((path.contains("/guides/") || path.contains("/ae2guide/")) && path.endsWith(".md")) {
                if (isEnglishOrDefaultGuidePath(path)) {
                    guidemePages.add(res);
                }
            } else if (path.contains("/modonomicon/books/") && path.endsWith(".json")) {
                if (path.endsWith("/book.json")) {
                    parseModonomiconBookMeta(path, res.bytes(), langMap, modonomiconBookTitles);
                } else if (path.contains("/categories/") && !path.contains("/entries/")) {
                    parseModonomiconCategoryMeta(path, res.bytes(), langMap, modonomiconCategories);
                } else if (path.contains("/entries/")) {
                    modonomiconEntries.add(res);
                }
            }
        }

        // 3. Parse entries and deduplicate by canonical entry key
        Map<String, BookIndex.BookEntry> dedup = new LinkedHashMap<>();

        for (RawResource res : patchouliEntries) {
            try {
                BookIndex.BookEntry entry = parsePatchouliEntry(
                        normalizePath(res.path()), res.bytes(), langMap, patchouliBookTitles, patchouliCategories
                );
                if (entry != null) {
                    dedup.putIfAbsent(entry.id(), entry);
                }
            } catch (Throwable ignored) {
            }
        }

        for (RawResource res : guidemePages) {
            try {
                BookIndex.BookEntry entry = parseGuideMeMarkdown(normalizePath(res.path()), res.bytes());
                if (entry != null) {
                    dedup.putIfAbsent(entry.id(), entry);
                }
            } catch (Throwable ignored) {
            }
        }

        for (RawResource res : modonomiconEntries) {
            try {
                BookIndex.BookEntry entry = parseModonomiconEntry(
                        normalizePath(res.path()), res.bytes(), langMap, modonomiconBookTitles, modonomiconCategories
                );
                if (entry != null) {
                    dedup.putIfAbsent(entry.id(), entry);
                }
            } catch (Throwable ignored) {
            }
        }

        return List.copyOf(dedup.values());
    }

    public static void mergeLangJson(byte[] bytes, Map<String, String> out) {
        if (bytes == null || bytes.length == 0) {
            return;
        }
        try {
            JsonElement root = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8));
            if (!root.isJsonObject()) {
                return;
            }
            for (Map.Entry<String, JsonElement> e : root.getAsJsonObject().entrySet()) {
                if (e.getValue().isJsonPrimitive() && e.getValue().getAsJsonPrimitive().isString()) {
                    out.putIfAbsent(e.getKey(), e.getValue().getAsString());
                }
            }
        } catch (Throwable ignored) {
        }
    }

    public static String resolveLang(@Nullable String valueOrKey, Map<String, String> langMap) {
        if (valueOrKey == null || valueOrKey.isBlank()) {
            return "";
        }
        String trimmed = valueOrKey.trim();
        return langMap.getOrDefault(trimmed, trimmed);
    }

    /**
     * Strips Patchouli/Modonomicon formatting codes ({@code $(li)}, {@code $(br)}, {@code $(item)}, etc.)
     * and converts inline markdown links cleanly.
     */
    public static String stripGuideMarkup(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String s = raw
                .replace("$(br2)", "\n\n")
                .replace("$(br)", "\n")
                .replace("$(li2)", "\n- ")
                .replace("$(li)", "\n- ")
                .replace("$(p)", "\n\n")
                .replace("$(n)", "\n")
                .replace("$(l)", "")
                .replace("$(/l)", "")
                .replace("$()", "");

        // Keep link label text when $(l:target)Label$(/l) appears
        Matcher linkMatcher = PATCHOULI_LINK.matcher(s);
        s = linkMatcher.replaceAll("$1");

        // Strip remaining $(...) tokens
        s = PATCHOULI_FORMAT.matcher(s).replaceAll("");

        // Convert [Label](target) -> Label
        s = MODONOMICON_LINK.matcher(s).replaceAll("$1");

        // Strip bold/italic/code markdown markers gently
        s = s.replace("**", "").replace("__", "").replace("`", "");
        s = WHITESPACE.matcher(s).replaceAll(" ");
        s = s.replace(" \n", "\n").replace("\n ", "\n");
        s = MULTI_NEWLINE.matcher(s).replaceAll("\n\n");
        return s.trim();
    }

    private static void parsePatchouliBookMeta(
            String path,
            byte[] bytes,
            Map<String, String> langMap,
            Map<String, String> titlesOut
    ) {
        String[] nsAndBook = extractNamespaceAndBook(path, "/patchouli_books/");
        if (nsAndBook == null) {
            return;
        }
        try {
            JsonObject obj = parseObject(bytes);
            String name = resolveLang(getString(obj, "name"), langMap);
            if (!name.isBlank()) {
                titlesOut.put(nsAndBook[0] + ":" + nsAndBook[1], stripGuideMarkup(name));
            }
        } catch (Throwable ignored) {
        }
    }

    private static void parsePatchouliCategoryMeta(
            String path,
            byte[] bytes,
            Map<String, String> langMap,
            Map<String, String> categoriesOut
    ) {
        String[] nsAndBook = extractNamespaceAndBook(path, "/patchouli_books/");
        if (nsAndBook == null) {
            return;
        }
        String catId = extractSubpathId(path, "/categories/");
        if (catId == null) {
            return;
        }
        try {
            JsonObject obj = parseObject(bytes);
            String name = stripGuideMarkup(resolveLang(getString(obj, "name"), langMap));
            if (!name.isBlank()) {
                String fullKey = nsAndBook[0] + ":" + nsAndBook[1] + ":" + catId;
                categoriesOut.put(fullKey, name);
                categoriesOut.putIfAbsent(nsAndBook[0] + ":" + catId, name);
            }
        } catch (Throwable ignored) {
        }
    }

    @Nullable
    private static BookIndex.BookEntry parsePatchouliEntry(
            String path,
            byte[] bytes,
            Map<String, String> langMap,
            Map<String, String> bookTitles,
            Map<String, String> categories
    ) {
        String[] nsAndBook = extractNamespaceAndBook(path, "/patchouli_books/");
        if (nsAndBook == null) {
            return null;
        }
        String ns = nsAndBook[0];
        String book = nsAndBook[1];
        String entrySubId = extractSubpathId(path, "/entries/");
        if (entrySubId == null) {
            return null;
        }

        JsonObject obj = parseObject(bytes);
        String rawTitle = resolveLang(getString(obj, "name"), langMap);
        String title = stripGuideMarkup(rawTitle);
        if (title.isBlank()) {
            title = prettifyId(entrySubId);
        }

        String rawCategory = getString(obj, "category");
        String category = resolveCategoryName(ns, book, rawCategory, langMap, categories);
        String bookKey = ns + ":" + book;
        String bookTitle = bookTitles.getOrDefault(bookKey, prettifyId(book));

        LinkedHashSet<String> refItems = new LinkedHashSet<>();
        captureItemRef(getString(obj, "icon"), refItems);

        StringBuilder body = new StringBuilder();
        if (obj.has("pages") && obj.get("pages").isJsonArray()) {
            for (JsonElement pageElem : obj.getAsJsonArray("pages")) {
                if (!pageElem.isJsonObject()) {
                    continue;
                }
                JsonObject page = pageElem.getAsJsonObject();
                String pageTitle = stripGuideMarkup(resolveLang(getString(page, "title"), langMap));
                String pageTextRaw = resolveLang(getString(page, "text"), langMap);
                captureItemLinks(pageTextRaw, refItems);
                String pageText = stripGuideMarkup(pageTextRaw);

                appendSection(body, pageTitle, pageText);

                captureItemRef(getString(page, "recipe"), refItems);
                captureItemRef(getString(page, "recipe2"), refItems);
                captureItemRef(getString(page, "smelting"), refItems);
                captureItemRef(getString(page, "item"), refItems);
                captureItemRef(getString(page, "result"), refItems);
                if (page.has("items") && page.get("items").isJsonArray()) {
                    for (JsonElement it : page.getAsJsonArray("items")) {
                        if (it.isJsonPrimitive()) {
                            captureItemRef(it.getAsString(), refItems);
                        }
                    }
                }
            }
        }

        String text = capBody(body.toString());
        if (text.isBlank() && refItems.isEmpty()) {
            return null;
        }
        String canonicalId = SOURCE_PATCHOULI + ":" + ns + ":" + book + ":" + entrySubId;
        return new BookIndex.BookEntry(
                canonicalId, SOURCE_PATCHOULI, ns, book, bookTitle, category, title, text, List.copyOf(refItems), path
        );
    }

    @Nullable
    private static BookIndex.BookEntry parseGuideMeMarkdown(String path, byte[] bytes) {
        String marker = path.contains("/ae2guide/") ? "/ae2guide/" : "/guides/";
        String ns = extractNamespace(path);
        int markerIdx = path.indexOf(marker);
        if (ns == null || markerIdx < 0) {
            return null;
        }
        String afterMarker = path.substring(markerIdx + marker.length());
        String book = "guide";
        String entrySubPath = afterMarker;
        if (marker.equals("/guides/")) {
            int slash = afterMarker.indexOf('/');
            if (slash > 0) {
                book = afterMarker.substring(0, slash);
                entrySubPath = afterMarker.substring(slash + 1);
            }
        } else {
            book = "ae2guide";
        }
        // Handle nested language folder like guides/mod/en_us/page.md
        if (entrySubPath.startsWith("en_us/")) {
            entrySubPath = entrySubPath.substring("en_us/".length());
        }
        String entrySubId = stripExtension(entrySubPath, ".md");
        String raw = new String(bytes, StandardCharsets.UTF_8).replace("\r\n", "\n");

        LinkedHashSet<String> refItems = new LinkedHashSet<>();
        String title = null;
        String category = "";
        String content = raw;

        // Parse YAML frontmatter if present
        if (raw.startsWith("---\n")) {
            int endIdx = raw.indexOf("\n---", 4);
            if (endIdx > 0) {
                String frontmatter = raw.substring(4, endIdx);
                int bodyStart = raw.indexOf('\n', endIdx + 4);
                content = bodyStart >= 0 ? raw.substring(bodyStart + 1) : "";
                FrontmatterParsed fm = parseFrontmatter(frontmatter);
                title = fm.title;
                category = fm.category;
                for (String id : fm.itemIds) {
                    captureItemRef(id, refItems);
                }
            }
        }

        // Extract item/recipe IDs from JSX tags before stripping tags
        Matcher attrMatcher = JSX_ATTR_ID.matcher(content);
        while (attrMatcher.find()) {
            captureItemRef(attrMatcher.group(1), refItems);
        }

        // Strip JSX/XML tags
        String stripped = HTML_OR_JSX_TAG.matcher(content).replaceAll(" ");
        if (title == null || title.isBlank()) {
            Matcher heading = MARKDOWN_HEADING.matcher(stripped);
            if (heading.find()) {
                title = heading.group(1).trim();
            } else {
                title = prettifyId(entrySubId);
            }
        }

        // Remove markdown syntax markers while keeping prose readable
        stripped = stripped.replaceAll("(?m)^#+\\s+", "");
        stripped = MODONOMICON_LINK.matcher(stripped).replaceAll("$1");
        stripped = stripped.replace("**", "").replace("__", "").replace("`", "");
        stripped = WHITESPACE.matcher(stripped).replaceAll(" ");
        stripped = stripped.replace(" \n", "\n").replace("\n ", "\n");
        stripped = MULTI_NEWLINE.matcher(stripped).replaceAll("\n\n").trim();

        String text = capBody(stripped);
        if (text.isBlank() && refItems.isEmpty()) {
            return null;
        }
        String canonicalId = SOURCE_GUIDEME + ":" + ns + ":" + book + ":" + entrySubId;
        return new BookIndex.BookEntry(
                canonicalId,
                SOURCE_GUIDEME,
                ns,
                book,
                prettifyId(book),
                category,
                title.trim(),
                text,
                List.copyOf(refItems),
                path
        );
    }

    private static void parseModonomiconBookMeta(
            String path,
            byte[] bytes,
            Map<String, String> langMap,
            Map<String, String> titlesOut
    ) {
        String[] nsAndBook = extractNamespaceAndBook(path, "/modonomicon/books/");
        if (nsAndBook == null) {
            return;
        }
        try {
            JsonObject obj = parseObject(bytes);
            String name = stripGuideMarkup(resolveLang(getString(obj, "name"), langMap));
            if (!name.isBlank()) {
                titlesOut.put(nsAndBook[0] + ":" + nsAndBook[1], name);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void parseModonomiconCategoryMeta(
            String path,
            byte[] bytes,
            Map<String, String> langMap,
            Map<String, String> categoriesOut
    ) {
        String[] nsAndBook = extractNamespaceAndBook(path, "/modonomicon/books/");
        if (nsAndBook == null) {
            return;
        }
        String catId = extractSubpathId(path, "/categories/");
        if (catId == null) {
            return;
        }
        try {
            JsonObject obj = parseObject(bytes);
            String name = stripGuideMarkup(resolveLang(getString(obj, "name"), langMap));
            if (!name.isBlank()) {
                categoriesOut.put(nsAndBook[0] + ":" + nsAndBook[1] + ":" + catId, name);
                categoriesOut.putIfAbsent(nsAndBook[0] + ":" + catId, name);
            }
        } catch (Throwable ignored) {
        }
    }

    @Nullable
    private static BookIndex.BookEntry parseModonomiconEntry(
            String path,
            byte[] bytes,
            Map<String, String> langMap,
            Map<String, String> bookTitles,
            Map<String, String> categories
    ) {
        String[] nsAndBook = extractNamespaceAndBook(path, "/modonomicon/books/");
        if (nsAndBook == null) {
            return null;
        }
        String ns = nsAndBook[0];
        String book = nsAndBook[1];
        String entrySubId = extractSubpathId(path, "/entries/");
        if (entrySubId == null) {
            return null;
        }

        JsonObject obj = parseObject(bytes);
        String rawTitle = resolveLang(getString(obj, "name"), langMap);
        String title = stripGuideMarkup(rawTitle);
        if (title.isBlank()) {
            title = prettifyId(entrySubId);
        }

        String rawCategory = getString(obj, "category");
        String category = resolveCategoryName(ns, book, rawCategory, langMap, categories);
        String bookTitle = bookTitles.getOrDefault(ns + ":" + book, prettifyId(book));

        LinkedHashSet<String> refItems = new LinkedHashSet<>();
        if (obj.has("icon")) {
            JsonElement iconElem = obj.get("icon");
            if (iconElem.isJsonPrimitive()) {
                captureItemRef(iconElem.getAsString(), refItems);
            } else if (iconElem.isJsonObject()) {
                captureItemRef(getString(iconElem.getAsJsonObject(), "item"), refItems);
            }
        }

        StringBuilder body = new StringBuilder();
        if (obj.has("pages") && obj.get("pages").isJsonArray()) {
            for (JsonElement pageElem : obj.getAsJsonArray("pages")) {
                if (!pageElem.isJsonObject()) {
                    continue;
                }
                JsonObject page = pageElem.getAsJsonObject();
                String pageTitle = stripGuideMarkup(resolveLang(getString(page, "title"), langMap));
                String pageTextRaw = resolveLang(getString(page, "text"), langMap);
                captureItemLinks(pageTextRaw, refItems);
                String pageText = stripGuideMarkup(pageTextRaw);
                appendSection(body, pageTitle, pageText);

                captureItemRef(getString(page, "recipe_id_1"), refItems);
                captureItemRef(getString(page, "recipe_id_2"), refItems);
                captureItemRef(getString(page, "recipe"), refItems);
                captureItemRef(getString(page, "item"), refItems);
                captureItemRef(getString(page, "result"), refItems);
                if (page.has("items") && page.get("items").isJsonArray()) {
                    for (JsonElement it : page.getAsJsonArray("items")) {
                        if (it.isJsonPrimitive()) {
                            captureItemRef(it.getAsString(), refItems);
                        } else if (it.isJsonObject()) {
                            captureItemRef(getString(it.getAsJsonObject(), "item"), refItems);
                        }
                    }
                }
            }
        }

        String text = capBody(body.toString());
        if (text.isBlank() && refItems.isEmpty()) {
            return null;
        }
        String canonicalId = SOURCE_MODONOMICON + ":" + ns + ":" + book + ":" + entrySubId;
        return new BookIndex.BookEntry(
                canonicalId, SOURCE_MODONOMICON, ns, book, bookTitle, category, title, text, List.copyOf(refItems), path
        );
    }

    private static FrontmatterParsed parseFrontmatter(String fm) {
        String title = null;
        String category = "";
        List<String> itemIds = new ArrayList<>();
        boolean inItemIds = false;
        boolean inCategories = false;
        boolean inNavigation = false;

        for (String rawLine : fm.split("\n")) {
            String trimmed = rawLine.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }
            boolean indented = rawLine.startsWith(" ") || rawLine.startsWith("\t");
            if (!indented) {
                inItemIds = false;
                inCategories = false;
                inNavigation = false;
            }

            if (trimmed.startsWith("navigation:")) {
                inNavigation = true;
                continue;
            }
            if (trimmed.startsWith("item_ids:")) {
                inItemIds = true;
                String rest = trimmed.substring("item_ids:".length()).trim();
                if (rest.startsWith("[") && rest.endsWith("]")) {
                    for (String part : rest.substring(1, rest.length() - 1).split(",")) {
                        itemIds.add(unquote(part.trim()));
                    }
                    inItemIds = false;
                }
                continue;
            }
            if (trimmed.startsWith("categories:")) {
                inCategories = true;
                String rest = trimmed.substring("categories:".length()).trim();
                if (rest.startsWith("[") && rest.endsWith("]")) {
                    String inner = rest.substring(1, rest.length() - 1).trim();
                    if (!inner.isEmpty()) {
                        category = unquote(inner.split(",")[0].trim());
                    }
                    inCategories = false;
                }
                continue;
            }
            if (inItemIds && trimmed.startsWith("-")) {
                itemIds.add(unquote(trimmed.substring(1).trim()));
                continue;
            }
            if (inCategories && trimmed.startsWith("-") && category.isEmpty()) {
                category = unquote(trimmed.substring(1).trim());
                continue;
            }
            if ((inNavigation || !indented) && trimmed.startsWith("title:")) {
                String t = unquote(trimmed.substring("title:".length()).trim());
                if (!t.isEmpty()) {
                    title = t;
                }
            }
        }
        return new FrontmatterParsed(title, category, itemIds);
    }

    private static void appendSection(StringBuilder body, String title, String text) {
        if (!title.isBlank()) {
            if (!body.isEmpty()) {
                body.append("\n\n");
            }
            body.append(title);
            if (!text.isBlank()) {
                body.append(": ");
            }
        }
        if (!text.isBlank()) {
            if (title.isBlank() && !body.isEmpty()) {
                body.append("\n\n");
            }
            body.append(text);
        }
    }

    private static String resolveCategoryName(
            String ns,
            String book,
            @Nullable String rawCategory,
            Map<String, String> langMap,
            Map<String, String> categories
    ) {
        if (rawCategory == null || rawCategory.isBlank()) {
            return "";
        }
        String trimmed = rawCategory.trim();
        String fullKey = ns + ":" + book + ":" + trimmed;
        if (categories.containsKey(fullKey)) {
            return categories.get(fullKey);
        }
        if (trimmed.contains(":")) {
            String[] parts = trimmed.split(":", 2);
            String bookScoped = parts[0] + ":" + book + ":" + parts[1];
            if (categories.containsKey(bookScoped)) {
                return categories.get(bookScoped);
            }
            if (categories.containsKey(trimmed)) {
                return categories.get(trimmed);
            }
        } else if (categories.containsKey(ns + ":" + trimmed)) {
            return categories.get(ns + ":" + trimmed);
        }
        String resolved = resolveLang(trimmed, langMap);
        if (!resolved.equals(trimmed)) {
            return stripGuideMarkup(resolved);
        }
        int colon = trimmed.indexOf(':');
        return prettifyId(colon >= 0 ? trimmed.substring(colon + 1) : trimmed);
    }

    private static void captureItemLinks(@Nullable String text, Set<String> out) {
        if (text == null || text.isBlank()) {
            return;
        }
        Matcher m = ITEM_URI.matcher(text);
        while (m.find()) {
            captureItemRef(m.group(1), out);
        }
    }

    private static void captureItemRef(@Nullable String raw, Set<String> out) {
        if (raw == null || raw.isBlank()) {
            return;
        }
        String cleaned = raw.trim().toLowerCase(Locale.ROOT);
        int brace = cleaned.indexOf('{');
        if (brace > 0) {
            cleaned = cleaned.substring(0, brace);
        }
        int bracket = cleaned.indexOf('[');
        if (bracket > 0) {
            cleaned = cleaned.substring(0, bracket);
        }
        if (cleaned.startsWith("#")) {
            return;
        }
        if (ITEM_ID_PATTERN.matcher(cleaned).matches()) {
            out.add(cleaned);
        }
    }

    private static boolean isEnUsLangFile(String path) {
        return path.startsWith("assets/") && path.endsWith("/lang/en_us.json");
    }

    private static boolean isEnglishOrDataPath(String path) {
        if (path.startsWith("data/") && !path.contains("/en_us/")) {
            // Skip explicitly non-English localized folders under data/
            return !path.matches(".*/[a-z]{2}_[a-z]{2}/.*");
        }
        return path.contains("/en_us/");
    }

    private static boolean isEnglishOrDefaultGuidePath(String path) {
        if (path.contains("/en_us/")) {
            return true;
        }
        return !path.matches(".*/[a-z]{2}_[a-z]{2}/.*");
    }

    @Nullable
    private static String extractNamespace(String path) {
        String norm = normalizePath(path);
        String rest;
        if (norm.startsWith("assets/")) {
            rest = norm.substring("assets/".length());
        } else if (norm.startsWith("data/")) {
            rest = norm.substring("data/".length());
        } else {
            return null;
        }
        int slash = rest.indexOf('/');
        return slash > 0 ? rest.substring(0, slash).toLowerCase(Locale.ROOT) : null;
    }

    @Nullable
    private static String[] extractNamespaceAndBook(String path, String marker) {
        String ns = extractNamespace(path);
        int idx = path.indexOf(marker);
        if (ns == null || idx < 0) {
            return null;
        }
        String rest = path.substring(idx + marker.length());
        int slash = rest.indexOf('/');
        if (slash <= 0) {
            return null;
        }
        return new String[]{ns, rest.substring(0, slash).toLowerCase(Locale.ROOT)};
    }

    @Nullable
    private static String extractSubpathId(String path, String segment) {
        int idx = path.indexOf(segment);
        if (idx < 0) {
            return null;
        }
        return stripExtension(path.substring(idx + segment.length()), ".json").toLowerCase(Locale.ROOT);
    }

    private static String stripExtension(String path, String ext) {
        return path.endsWith(ext) ? path.substring(0, path.length() - ext.length()) : path;
    }

    private static String prettifyId(String id) {
        String clean = id;
        int slash = clean.lastIndexOf('/');
        if (slash >= 0 && slash + 1 < clean.length()) {
            clean = clean.substring(slash + 1);
        }
        clean = clean.replace('_', ' ').replace('-', ' ').trim();
        if (clean.isEmpty()) {
            return id;
        }
        String[] words = clean.split("\\s+");
        StringBuilder out = new StringBuilder();
        for (String w : words) {
            if (!w.isEmpty()) {
                if (!out.isEmpty()) {
                    out.append(' ');
                }
                out.append(Character.toUpperCase(w.charAt(0)));
                if (w.length() > 1) {
                    out.append(w.substring(1));
                }
            }
        }
        return out.toString();
    }

    private static String unquote(String s) {
        if (s.length() >= 2 && ((s.startsWith("\"") && s.endsWith("\"")) || (s.startsWith("'") && s.endsWith("'")))) {
            return s.substring(1, s.length() - 1).trim();
        }
        return s.trim();
    }

    private static String capBody(String text) {
        if (text.length() <= MAX_BODY_CHARS) {
            return text;
        }
        return text.substring(0, MAX_BODY_CHARS).trim() + "...";
    }

    private static String normalizePath(String path) {
        return path == null ? "" : path.replace('\\', '/').toLowerCase(Locale.ROOT);
    }

    private static JsonObject parseObject(byte[] bytes) {
        return JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
    }

    @Nullable
    private static String getString(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return null;
        }
        JsonElement el = obj.get(key);
        return el.isJsonPrimitive() && el.getAsJsonPrimitive().isString() ? el.getAsString() : null;
    }

    public record RawResource(String path, byte[] bytes) {
    }

    private record FrontmatterParsed(@Nullable String title, String category, List<String> itemIds) {
    }
}
