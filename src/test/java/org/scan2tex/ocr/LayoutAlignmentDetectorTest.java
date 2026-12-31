package org.scan2tex.ocr;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.scan2tex.config.BookConfig;
import org.scan2tex.config.ConfigLoader;
import org.scan2tex.config.LayoutProfile;
import org.scan2tex.core.ocr.LayoutAlignmentDetector;
import org.scan2tex.core.pagexml.PageDocument;
import org.scan2tex.core.pagexml.PageRegionType;
import org.scan2tex.core.pagexml.RegionAttributes;
import org.scan2tex.core.tex.LayoutMode;
import org.scan2tex.core.tex.LuaLaTeXGenerator;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LayoutAlignmentDetectorTest {

    @Test
    void detectsJustifyRegionAndRendersWithoutPatches(@TempDir Path tmp) throws IOException {
        PageDocument doc = new PageDocument();
        doc.setImageWidth(1712);
        doc.setImageHeight(2539);

        // Широкий фоновый абзац задаёт ширину полосы набора (~1280px)
        PageDocument.Region wide = region("r_wide", 200, 200, 1280, 180, new int[][]{
                {250, 200, 1230, 45},
                {200, 260, 1280, 45},
                {200, 320, 720, 45}
        }, List.of("Первая строка абзаца с красной строкой.", "Вторая полная строка абзаца до правого края.", "Короткая последняя."));
        doc.getRegions().add(wide);

        // Узкий блок из 4 строк, вытянутых от левой до правой границы области
        PageDocument.Region titleBlock = region("r_title", 596, 727, 516, 220, new int[][]{
                {596, 727, 516, 45},
                {596, 782, 516, 45},
                {596, 837, 516, 45},
                {596, 892, 516, 45}
        }, List.of("ГОСУДАРСТВЕННОЕ", "ИЗДАТЕЛЬСТВО", "ХУДОЖЕСТВЕННОЙ", "ЛИТЕРАТУРЫ"));
        doc.getRegions().add(titleBlock);

        LayoutAlignmentDetector.detectAndApply(doc);

        assertEquals(LayoutProfile.TextAlign.JUSTIFY, RegionAttributes.getAlignment(wide.getCustomAttributes()));
        assertEquals(LayoutProfile.AlignScope.PAGE, RegionAttributes.getAlignScope(wide.getCustomAttributes()));

        assertEquals(LayoutProfile.TextAlign.JUSTIFY, RegionAttributes.getAlignment(titleBlock.getCustomAttributes()));
        assertEquals(LayoutProfile.AlignScope.REGION, RegionAttributes.getAlignScope(titleBlock.getCustomAttributes()));

        LayoutProfile profile = ConfigLoader.loadProfile(Path.of("profiles"), "fiction-60x90-16");
        BookConfig bookConfig = new BookConfig("Test", "Author", "ru", "fiction-60x90-16", null, null, 1, false, false, null);
        Path outDir = tmp.resolve("tex");
        new LuaLaTeXGenerator().generate(
                bookConfig, profile,
                List.of(new LuaLaTeXGenerator.PageEntry(3, doc)),
                null, outDir, LayoutMode.LAYOUT
        );

        String tex = Files.readString(outDir.resolve("pages/page_0003.tex"));
        assertTrue(tex.contains("align=justify"), tex);
        assertTrue(tex.contains("\\hbox to \\linewidth{Г\\hfil О\\hfil С"), tex);
        assertTrue(tex.contains("\\hbox to \\linewidth{Л\\hfil И\\hfil Т"), tex);
    }

    @Test
    void detectsCenterRightAndLeftAlignments() {
        PageDocument doc = new PageDocument();
        doc.setImageWidth(1700);
        doc.setImageHeight(2500);

        PageDocument.Region wide = region("r_wide", 200, 100, 1300, 100, new int[][]{
                {200, 100, 1300, 45},
                {200, 155, 1300, 45}
        }, List.of("Абзац 1", "Абзац 2"));
        doc.getRegions().add(wide);

        // Центрированный многострочный заголовок (симметрично по странице, разная ширина строк)
        PageDocument.Region centered = region("r_center", 450, 300, 800, 110, new int[][]{
                {450, 300, 800, 45},
                {600, 360, 500, 45}
        }, List.of("ДЛИННЫЙ ЗАГОЛОВОК", "ПОДЗАГОЛОВОК"));

        // Выравнивание по правому краю (правый край общий, левый разный)
        PageDocument.Region rightAligned = region("r_right", 800, 500, 700, 160, new int[][]{
                {900, 500, 600, 45},
                {1050, 555, 450, 45},
                {980, 610, 520, 45}
        }, List.of("Строка эпиграфа один", "Короче", "Автор эпиграфа"));

        // Выравнивание по левому краю (левый край общий, правый рваный)
        PageDocument.Region leftAligned = region("r_left", 200, 800, 700, 160, new int[][]{
                {200, 800, 500, 45},
                {200, 855, 340, 45},
                {200, 910, 620, 45}
        }, List.of("Первая строка стиха", "Вторая короче", "Третья длиннее предыдущей"));

        LayoutAlignmentDetector.DetectedStyle c = LayoutAlignmentDetector.detect(centered, doc);
        assertNotNull(c);
        assertEquals(LayoutProfile.TextAlign.CENTER, c.alignment());
        assertEquals(LayoutProfile.AlignScope.PAGE, c.alignScope());

        LayoutAlignmentDetector.DetectedStyle r = LayoutAlignmentDetector.detect(rightAligned, doc);
        assertNotNull(r);
        assertEquals(LayoutProfile.TextAlign.RIGHT, r.alignment());
        assertEquals(LayoutProfile.AlignScope.REGION, r.alignScope());

        LayoutAlignmentDetector.DetectedStyle l = LayoutAlignmentDetector.detect(leftAligned, doc);
        assertNotNull(l);
        assertEquals(LayoutProfile.TextAlign.LEFT, l.alignment());
        assertEquals(LayoutProfile.AlignScope.REGION, l.alignScope());
    }

    @Test
    void detectsMultiParagraphBodyAsJustifyAndRendersInLayoutMode(@TempDir Path tmp) throws IOException {
        PageDocument doc = new PageDocument();
        doc.setImageWidth(1712);
        doc.setImageHeight(2539);

        PageDocument.Region body = region("r_body", 220, 800, 1280, 660, new int[][]{
                {280, 800, 1220, 45},
                {220, 855, 1280, 45},
                {220, 910, 860, 45},
                {280, 965, 1220, 45},
                {220, 1020, 1280, 45},
                {220, 1075, 1280, 45},
                {220, 1130, 740, 45},
                {280, 1185, 1220, 45},
                {220, 1240, 1280, 45},
                {220, 1295, 1280, 45},
                {220, 1350, 1280, 45},
                {220, 1405, 920, 45}
        }, List.of(
                "Судьба литературного содружества не-",
                "обычна. Она трогает и волнует.",
                "короткий конец.",
                "Широкой известностью пользуются романы.",
                "В новых исторических условиях авторы",
                "возродили старый классический жанр",
                "сатиры.",
                "Мы называем прежде всего два романа,",
                "потому что они действительно вершины",
                "творчества Ильфа и Петрова. Но романы",
                "возвышаются над целым массивом,",
                "который составляют тексты."
        ));
        doc.getRegions().add(body);

        LayoutAlignmentDetector.DetectedStyle detected = LayoutAlignmentDetector.detect(body, doc);
        assertNotNull(detected);
        assertEquals(LayoutProfile.TextAlign.JUSTIFY, detected.alignment());
        assertEquals(LayoutProfile.AlignScope.PAGE, detected.alignScope());

        LayoutAlignmentDetector.detectAndApply(doc);
        LayoutProfile profile = ConfigLoader.loadProfile(Path.of("profiles"), "fiction-60x90-16");
        BookConfig bookConfig = new BookConfig("Test", "Author", "ru", "fiction-60x90-16", null, null, 1, false, false, null);
        Path outDir = tmp.resolve("tex");
        new LuaLaTeXGenerator().generate(
                bookConfig, profile,
                List.of(new LuaLaTeXGenerator.PageEntry(9, doc)),
                null, outDir, LayoutMode.LAYOUT
        );

        String tex = Files.readString(outDir.resolve("pages/page_0009.tex"));
        assertTrue(tex.contains("text width=109.00mm,align=justify"), tex);
    }

    @Test
    void detectAndApplyPreservesExistingAttributes() {
        PageDocument doc = new PageDocument();
        doc.setImageWidth(1700);
        doc.setImageHeight(2500);

        PageDocument.Region r = region("r_1", 200, 200, 600, 110, new int[][]{
                {200, 200, 600, 45},
                {200, 255, 400, 45}
        }, List.of("Строка 1", "Строка 2"));
        r.setCustomAttributes("imageFile=fig.png;alignment=right");
        doc.getRegions().add(r);

        LayoutAlignmentDetector.detectAndApply(doc);

        assertEquals("fig.png", RegionAttributes.parse(r.getCustomAttributes()).get(RegionAttributes.KEY_IMAGE_FILE));
        assertEquals(LayoutProfile.TextAlign.RIGHT, RegionAttributes.getAlignment(r.getCustomAttributes()));
    }

    private static PageDocument.Region region(
            String id, int x, int y, int w, int h, int[][] lineCoords, List<String> texts
    ) {
        PageDocument.Region r = new PageDocument.Region();
        r.setId(id);
        r.setRegionType(PageRegionType.TEXT);
        r.setSubType("paragraph");
        r.setCoords(PageDocument.Coords.fromBoundingBox(x, y, w, h));
        for (int i = 0; i < lineCoords.length; i++) {
            PageDocument.TextLine tl = new PageDocument.TextLine();
            tl.setId(id + "_l_" + (i + 1));
            tl.setCoords(PageDocument.Coords.fromBoundingBox(
                    lineCoords[i][0], lineCoords[i][1], lineCoords[i][2], lineCoords[i][3]));
            tl.setTextEquiv(texts.get(i));
            r.getTextLines().add(tl);
        }
        return r;
    }
}
