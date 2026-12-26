package dev.aurelia.knowledge;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GuidebookParserAndSearchTest {

    private static GuidebookParser.RawResource res(String path, String content) {
        return new GuidebookParser.RawResource(path, content.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void parsesPatchouliGuideMeAndModonomiconWithLangResolutionAndMarkupStripping() {
        List<GuidebookParser.RawResource> resources = List.of(
                res("assets/demo/lang/en_us.json", """
                        {
                          "book.demo.lexicon.name": "Arcane Lexicon",
                          "category.demo.rituals": "Rituals",
                          "entry.demo.summon": "Summoning Circle",
                          "page.demo.summon.text": "Draw $(bold)chalk$() around the $(item)minecraft:gold_block$() and open $(l:rituals/intro)Basics$(/l)."
                        }
                        """),
                // Patchouli
                res("data/botania/patchouli_books/lexica/book.json", """
                        { "name": "Lexica Botania" }
                        """),
                res("assets/botania/patchouli_books/lexica/en_us/categories/mana.json", """
                        { "name": "Mana Generation" }
                        """),
                res("assets/botania/patchouli_books/lexica/en_us/entries/mana/spreader.json", """
                        {
                          "name": "Mana Spreader",
                          "category": "botania:mana",
                          "icon": "botania:mana_spreader",
                          "pages": [
                            {
                              "type": "text",
                              "text": "The $(item)Mana Spreader$() fires bursts of mana.$(br2)Connect it to a pool!"
                            },
                            {
                              "type": "crafting",
                              "recipe": "botania:mana_spreader"
                            }
                          ]
                        }
                        """),
                // GuideME (AE2 layout)
                res("assets/ae2/ae2guide/me-network/controller.md", """
                        ---
                        navigation:
                          title: ME Controller
                        item_ids:
                          - ae2:controller
                        categories:
                          - ME Network
                        ---
                        # ME Controller
                        The <ItemLink id="ae2:controller" /> provides **32 channels** per face.
                        <RecipeFor id="ae2:controller" />
                        """),
                // Modonomicon
                res("data/demo/modonomicon/books/lexicon/book.json", """
                        { "name": "book.demo.lexicon.name" }
                        """),
                res("data/demo/modonomicon/books/lexicon/categories/rituals.json", """
                        { "name": "category.demo.rituals" }
                        """),
                res("data/demo/modonomicon/books/lexicon/entries/rituals/summon.json", """
                        {
                          "name": "entry.demo.summon",
                          "category": "demo:rituals",
                          "icon": { "item": "demo:ritual_bowl" },
                          "pages": [
                            {
                              "title": "Setup",
                              "text": "page.demo.summon.text",
                              "recipe_id_1": "demo:ritual_bowl"
                            }
                          ]
                        }
                        """)
        );

        List<BookIndex.BookEntry> parsed = GuidebookParser.parseAll(resources);
        assertEquals(3, parsed.size());

        BookIndex index = new BookIndex(parsed);

        // Patchouli check
        var patchouli = index.search(new BookIndex.BookSearchQuery("mana spreader", null, null, "patchouli", 10));
        assertEquals(1, patchouli.totalMatches());
        var pEntry = patchouli.entries().get(0);
        assertEquals("Lexica Botania", pEntry.entry().bookTitle());
        assertEquals("Mana Generation", pEntry.entry().category());
        assertFalse(pEntry.snippet().contains("$("));
        assertTrue(pEntry.entry().referencedItems().contains("botania:mana_spreader"));

        // GuideME check
        var guideme = index.search(new BookIndex.BookSearchQuery("32 channels", "ae2", null, "guideme", 10));
        assertEquals(1, guideme.totalMatches());
        var gEntry = guideme.entries().get(0);
        assertEquals("ME Controller", gEntry.entry().title());
        assertFalse(gEntry.snippet().contains("<RecipeFor"));
        assertTrue(gEntry.entry().referencedItems().contains("ae2:controller"));

        // Modonomicon check
        var modo = index.search(new BookIndex.BookSearchQuery("summoning chalk", "demo", "lexicon", "modonomicon", 10));
        assertEquals(1, modo.totalMatches());
        var mEntry = modo.entries().get(0);
        assertEquals("Arcane Lexicon", mEntry.entry().bookTitle());
        assertEquals("Rituals", mEntry.entry().category());
        assertEquals("Summoning Circle", mEntry.entry().title());
        assertTrue(mEntry.snippet().contains("Basics"));
        assertFalse(mEntry.snippet().contains("$("));
        assertTrue(mEntry.entry().referencedItems().contains("demo:ritual_bowl"));
    }

    @Test
    void capsSnippetsAroundMatchedToken() {
        String longBody = "intro ".repeat(80) + "targetword appears right here " + "tail ".repeat(80);
        BookIndex index = new BookIndex(List.of(new BookIndex.BookEntry(
                "patchouli:m:b:e", "patchouli", "m", "b", "Book", "Cat", "Title", longBody, List.of(), "path"
        )));
        var res = index.search(new BookIndex.BookSearchQuery("targetword", null, null, null, 5));
        assertEquals(1, res.totalMatches());
        String snippet = res.entries().get(0).snippet();
        assertTrue(snippet.contains("targetword"));
        assertTrue(snippet.length() <= BookIndex.SNIPPET_MAX_CHARS + 6);
    }
}
