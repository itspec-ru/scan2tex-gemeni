package org.scan2tex.tex;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.scan2tex.config.BookConfig;
import org.scan2tex.config.ConfigLoader;
import org.scan2tex.config.LayoutProfile;
import org.scan2tex.config.PatchFile;
import org.scan2tex.core.pagexml.PageDocument;
import org.scan2tex.core.pagexml.PageRegionType;
import org.scan2tex.core.pagexml.PageXmlMapper;
import org.scan2tex.core.pagexml.RegionAttributes;
import org.scan2tex.core.patch.PatchApplier;
import org.scan2tex.core.tex.LayoutMode;
import org.scan2tex.core.tex.LuaLaTeXGenerator;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TypographyPatchTexTest {

    @Test
    void profileLoadsTrackingAndAlignmentSettings() throws IOException {
        LayoutProfile profile = ConfigLoader.loadProfile(Path.of("profiles"), "fiction-60x90-16");
        assertNotNull(profile.typography());
        assertEquals(0.0, profile.typography().tracking());

        LayoutProfile.TextStyle paragraph = profile.typography().styles().get("paragraph");
        assertNotNull(paragraph);
        assertEquals(0.0, paragraph.tracking());
    }

    @Test
    void patchOverridesTrackingAndAlignmentWithoutTextReplacementAndRoundTripsXml(@TempDir Path tmp) throws IOException {
        PageDocument doc = new PageDocument();
        doc.setImageWidth(1712);
        doc.setImageHeight(2539);
        PageDocument.Region region = new PageDocument.Region();
        region.setId("r_01");
        region.setRegionType(PageRegionType.TEXT);
        region.setSubType("paragraph");
        region.setCustomAttributes("imageFile=keep.png");
        region.setCoords(PageDocument.Coords.fromBoundingBox(100, 100, 800, 120));

        PageDocument.TextLine line = new PageDocument.TextLine();
        line.setId("l_01");
        line.setCoords(PageDocument.Coords.fromBoundingBox(100, 100, 800, 120));
        line.setTextEquiv("Обычный абзац текста.");
        region.getTextLines().add(line);
        doc.getRegions().add(region);

        PatchFile.PatchRule styleOnlyRule = new PatchFile.PatchRule(
                "style-1", 1, "TEXT", null,
                new PatchFile.MatchCondition(PatchFile.MatchMode.CONTAINS, "Обычный абзац", 0),
                null, true, "tighten tracking",
                -20.0, LayoutProfile.TextAlign.JUSTIFY, LayoutProfile.AlignScope.REGION
        );
        PatchFile patchFile = new PatchFile("1.0", 1, true, List.of(styleOnlyRule));
        PatchApplier.PatchStats stats = new PatchApplier().apply(1, doc, null, patchFile);

        assertEquals(1, stats.rulesApplied());
        assertEquals(0, stats.linesModified());
        assertEquals("Обычный абзац текста.", line.getTextEquiv());

        Path xmlPath = tmp.resolve("page_0001.xml");
        PageXmlMapper.write(doc, xmlPath);
        PageDocument reloaded = PageXmlMapper.read(xmlPath);
        String attrs = reloaded.getRegions().get(0).getCustomAttributes();

        assertEquals("keep.png", RegionAttributes.parse(attrs).get(RegionAttributes.KEY_IMAGE_FILE));
        assertEquals(-20.0, RegionAttributes.getTracking(attrs));
        assertEquals(LayoutProfile.TextAlign.JUSTIFY, RegionAttributes.getAlignment(attrs));
        assertEquals(LayoutProfile.AlignScope.REGION, RegionAttributes.getAlignScope(attrs));
    }

    @Test
    void luaLaTeXGeneratorAppliesTrackingAndAlignScopeInLayoutAndBookModes(@TempDir Path tmp) throws IOException {
        LayoutProfile profile = ConfigLoader.loadProfile(Path.of("profiles"), "fiction-60x90-16");
        BookConfig bookConfig = new BookConfig("Test", "Author", "ru", "fiction-60x90-16", null, null, 1, false, false, null);

        PageDocument doc = new PageDocument();
        doc.setImageWidth(1450);
        doc.setImageHeight(2150);

        PageDocument.Region region = new PageDocument.Region();
        region.setId("r_01");
        region.setRegionType(PageRegionType.TEXT);
        region.setSubType("paragraph");
        region.setCoords(PageDocument.Coords.fromBoundingBox(300, 300, 600, 100));

        PageDocument.TextLine line1 = new PageDocument.TextLine();
        line1.setId("l_01");
        line1.setCoords(PageDocument.Coords.fromBoundingBox(300, 300, 600, 50));
        line1.setTextEquiv("Первая строка");
        PageDocument.TextLine line2 = new PageDocument.TextLine();
        line2.setId("l_02");
        line2.setCoords(PageDocument.Coords.fromBoundingBox(300, 350, 600, 50));
        line2.setTextEquiv("вторая строка.");
        region.getTextLines().addAll(List.of(line1, line2));
        doc.getRegions().add(region);

        PatchFile layoutPatch = new PatchFile("1.0", 1, true, List.of(
                new PatchFile.PatchRule(
                        "p-layout", 1, "TEXT", null, null, null, true, "",
                        30.0, LayoutProfile.TextAlign.JUSTIFY, LayoutProfile.AlignScope.PAGE
                )
        ));
        new PatchApplier().apply(1, doc, profile, layoutPatch);

        LuaLaTeXGenerator generator = new LuaLaTeXGenerator();
        Path layoutDir = tmp.resolve("layout");
        generator.generate(
                bookConfig, profile,
                List.of(new LuaLaTeXGenerator.PageEntry(1, doc)),
                null, layoutDir, LayoutMode.LAYOUT
        );
        String layoutTex = Files.readString(layoutDir.resolve("pages/page_0001.tex"));
        assertTrue(layoutTex.contains("text width=109.00mm,align=justify"), layoutTex);
        assertTrue(layoutTex.contains("xshift=16.00mm"), layoutTex);
        assertTrue(layoutTex.contains("\\addfontfeature{LetterSpace=3.00}"), layoutTex);
        assertTrue(layoutTex.contains("Первая строка вторая строка."), layoutTex);
        assertFalse(layoutTex.contains("\\linebreak"), layoutTex);
        if (profile.typography() != null && profile.typography().firstLineIndentMm() > 0) {
            assertTrue(layoutTex.contains("\\setlength{\\parindent}{"), layoutTex);
            assertTrue(layoutTex.contains("\\par}"), layoutTex);
        }

        // Однословные строки при JUSTIFY растягиваются на ширину области через \hbox to \linewidth
        PageDocument.Region titleBlock = new PageDocument.Region();
        titleBlock.setId("r_02");
        titleBlock.setRegionType(PageRegionType.TEXT);
        titleBlock.setSubType("paragraph");
        titleBlock.setCoords(PageDocument.Coords.fromBoundingBox(500, 600, 438, 200));
        PageDocument.TextLine w1 = new PageDocument.TextLine();
        w1.setId("w_01");
        w1.setCoords(PageDocument.Coords.fromBoundingBox(500, 600, 438, 50));
        w1.setTextEquiv("СЛОВО");
        PageDocument.TextLine w2 = new PageDocument.TextLine();
        w2.setId("w_02");
        w2.setCoords(PageDocument.Coords.fromBoundingBox(500, 650, 438, 50));
        w2.setTextEquiv("ТЕСТ");
        titleBlock.getTextLines().addAll(List.of(w1, w2));
        titleBlock.setCustomAttributes("alignment=justify;alignScope=region");
        PageDocument wordDoc = new PageDocument();
        wordDoc.setImageWidth(1450);
        wordDoc.setImageHeight(2150);
        wordDoc.getRegions().add(titleBlock);
        Path wordDir = tmp.resolve("layout_word");
        generator.generate(
                bookConfig, profile,
                List.of(new LuaLaTeXGenerator.PageEntry(3, wordDoc)),
                null, wordDir, LayoutMode.LAYOUT
        );
        String wordTex = Files.readString(wordDir.resolve("pages/page_0003.tex"));
        assertTrue(wordTex.contains("\\hbox to \\linewidth{С\\hfil Л\\hfil О\\hfil В\\hfil О}"), wordTex);
        assertTrue(wordTex.contains("\\hbox to \\linewidth{Т\\hfil Е\\hfil С\\hfil Т}"), wordTex);

        // Проверяем BOOK режим с выравниванием по ширине области (REGION) и по правому краю
        PatchFile bookPatch = new PatchFile("1.0", 1, true, List.of(
                new PatchFile.PatchRule(
                        "p-book", 1, "TEXT", null, null, null, true, "",
                        -15.0, LayoutProfile.TextAlign.RIGHT, LayoutProfile.AlignScope.REGION
                )
        ));
        new PatchApplier().apply(1, doc, profile, bookPatch);

        Path bookDir = tmp.resolve("book");
        generator.generate(
                bookConfig, profile,
                List.of(new LuaLaTeXGenerator.PageEntry(1, doc)),
                null, bookDir, LayoutMode.BOOK
        );
        String bookTex = Files.readString(bookDir.resolve("pages/page_0001.tex"));
        assertTrue(bookTex.contains("\\begin{minipage}[t]{60.00mm}"), bookTex);
        assertTrue(bookTex.contains("\\raggedleft"), bookTex);
        assertTrue(bookTex.contains("\\addfontfeature{LetterSpace=-1.50}"), bookTex);
    }
}
