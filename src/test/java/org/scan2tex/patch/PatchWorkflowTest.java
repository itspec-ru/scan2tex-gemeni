package org.scan2tex.patch;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.scan2tex.config.ConfigLoader;
import org.scan2tex.config.PatchFile;
import org.scan2tex.core.pagexml.PageDocument;
import org.scan2tex.core.pagexml.PageRegionType;
import org.scan2tex.core.patch.PatchApplier;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PatchWorkflowTest {

    @Test
    void syncPagePatchAfterOcrOverwritesUnlessManualEditIsTrue(@TempDir Path tmp) throws IOException {
        Path patchesDir = tmp.resolve("patches");

        // Первичное распознавание: файл создаётся с manualEdit=false
        assertTrue(ConfigLoader.syncPagePatchAfterOcr(patchesDir, 3));
        Path page3 = ConfigLoader.pagePatchPath(patchesDir, 3);
        assertTrue(Files.isRegularFile(page3));
        PatchFile initial = ConfigLoader.loadPatchFile(page3);
        assertEquals(3, initial.page());
        assertFalse(initial.manualEdit());
        assertTrue(initial.rules().isEmpty());

        // Записываем правило при manualEdit=false -> повторное распознавание перезаписывает файл
        PatchFile.PatchRule autoRule = new PatchFile.PatchRule(
                "r1", 3, "TEXT", null,
                new PatchFile.MatchCondition(PatchFile.MatchMode.EXACT, "ошипка", 0),
                "ошибка", true, "auto"
        );
        ConfigLoader.savePatchFile(page3, new PatchFile("1.0", 3, false, List.of(autoRule)));
        assertTrue(ConfigLoader.syncPagePatchAfterOcr(patchesDir, 3));
        assertTrue(ConfigLoader.loadPatchFile(page3).rules().isEmpty());

        // Ставим manualEdit=true -> повторное распознавание НЕ перезаписывает файл
        ConfigLoader.savePatchFile(page3, new PatchFile("1.0", 3, true, List.of(autoRule)));
        assertFalse(ConfigLoader.syncPagePatchAfterOcr(patchesDir, 3));
        PatchFile preserved = ConfigLoader.loadPatchFile(page3);
        assertTrue(preserved.manualEdit());
        assertEquals(1, preserved.rules().size());
        assertEquals("ошибка", preserved.rules().get(0).replacement());
    }

    @Test
    void patchApplierSupportsPerPageRulesWithOmittedOrMatchingPage(@TempDir Path tmp) {
        PageDocument doc = new PageDocument();
        PageDocument.Region region = new PageDocument.Region();
        region.setId("r_01");
        region.setRegionType(PageRegionType.TEXT);
        region.setCoords(PageDocument.Coords.fromBoundingBox(100, 100, 400, 50));

        PageDocument.TextLine line = new PageDocument.TextLine();
        line.setId("l_01");
        line.setCoords(PageDocument.Coords.fromBoundingBox(100, 100, 400, 50));
        line.setTextEquiv("Стар0е слово");
        region.getTextLines().add(line);
        doc.getRegions().add(region);

        PatchFile.PatchRule ruleForOtherPage = new PatchFile.PatchRule(
                "other", 2, "TEXT", null,
                new PatchFile.MatchCondition(PatchFile.MatchMode.EXACT, "Стар0е слово", 0),
                "Не должно примениться", true, ""
        );
        PatchFile.PatchRule ruleForThisPageOmitted = new PatchFile.PatchRule(
                "curr", 0, "TEXT", null,
                new PatchFile.MatchCondition(PatchFile.MatchMode.EXACT, "Стар0е слово", 0),
                "Старое слово", true, ""
        );

        PatchFile patchFile = new PatchFile("1.0", 5, true, List.of(ruleForOtherPage, ruleForThisPageOmitted));
        PatchApplier.PatchStats stats = new PatchApplier().apply(5, doc, null, patchFile);

        assertEquals(1, stats.rulesEvaluated());
        assertEquals(1, stats.rulesApplied());
        assertEquals(1, stats.linesModified());
        assertEquals("Старое слово", line.getTextEquiv());
    }

    @Test
    void containsModeReplacesOnlyMatchedSubstringInLine() {
        PageDocument doc = new PageDocument();
        PageDocument.Region region = new PageDocument.Region();
        region.setId("r_03");
        region.setRegionType(PageRegionType.TEXT);
        region.setCoords(PageDocument.Coords.fromBoundingBox(100, 100, 400, 50));

        PageDocument.TextLine line = new PageDocument.TextLine();
        line.setId("r_03_l_02");
        line.setCoords(PageDocument.Coords.fromBoundingBox(100, 100, 400, 50));
        line.setTextEquiv("А. 3. ВУЛИСА, Б. Е. ГАЛАПОВА");
        region.getTextLines().add(line);
        doc.getRegions().add(region);

        PatchFile.PatchRule containsRule = new PatchFile.PatchRule(
                "fix-vulis", 6, "TEXT", null,
                new PatchFile.MatchCondition(PatchFile.MatchMode.CONTAINS, "А. 3. ВУЛИСА", 0),
                "А. З. ВУЛИСА", true, ""
        );
        PatchFile patchFile = new PatchFile("1.0", 6, true, List.of(containsRule));
        PatchApplier.PatchStats stats = new PatchApplier().apply(6, doc, null, patchFile);

        assertEquals(1, stats.rulesApplied());
        assertEquals(1, stats.linesModified());
        assertEquals("А. З. ВУЛИСА, Б. Е. ГАЛАПОВА", line.getTextEquiv());
    }
}
