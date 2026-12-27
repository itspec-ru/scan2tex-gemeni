package org.scan2tex.ocr;

import net.sourceforge.tess4j.ITessAPI;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.scan2tex.core.pagexml.PageDocument;
import org.scan2tex.core.pagexml.PageRegionType;
import org.scan2tex.core.pagexml.PageXmlMapper;
import org.scan2tex.core.ocr.TesseractOcrEngine;
import org.scan2tex.preprocess.PageMetadata;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OcrPipelineTest {

    @Test
    void pageXmlRoundTripPreservesImageRegionsBaselineWordsAndGlyphs(@TempDir Path tmp) throws IOException {
        PageDocument doc = new PageDocument();
        doc.setImageFilename("page_0004_clean.png");
        doc.setImageWidth(1535);
        doc.setImageHeight(2362);

        PageDocument.Region imgRegion = new PageDocument.Region();
        imgRegion.setId("img_01");
        imgRegion.setRegionType(PageRegionType.IMAGE);
        imgRegion.setCustomAttributes("imageFile=page_0004_img_01.png");
        imgRegion.setCoords(PageDocument.Coords.fromBoundingBox(100, 200, 400, 180));
        doc.getRegions().add(imgRegion);

        PageDocument.Region textRegion = new PageDocument.Region();
        textRegion.setId("r_01");
        textRegion.setRegionType(PageRegionType.TEXT);
        textRegion.setCoords(PageDocument.Coords.fromBoundingBox(120, 500, 600, 50));
        textRegion.setTextEquiv("Слово");

        PageDocument.TextLine line = new PageDocument.TextLine();
        line.setId("r_01_l_01");
        line.setCoords(PageDocument.Coords.fromBoundingBox(120, 500, 600, 50));
        line.getBaseline().getPoints().add(new PageDocument.Point(120, 542));
        line.getBaseline().getPoints().add(new PageDocument.Point(720, 542));
        line.setTextEquiv("Слово");

        PageDocument.Word word = new PageDocument.Word();
        word.setId("r_01_l_01_w_01");
        word.setCoords(PageDocument.Coords.fromBoundingBox(120, 500, 160, 50));
        word.setTextEquiv("Слово");
        word.setConfidence(0.95);

        PageDocument.Glyph glyph = new PageDocument.Glyph();
        glyph.setId("r_01_l_01_w_01_g_01");
        glyph.setCoords(PageDocument.Coords.fromBoundingBox(120, 500, 32, 48));
        glyph.setTextEquiv("С");
        glyph.setConfidence(0.98);
        word.getGlyphs().add(glyph);

        line.getWords().add(word);
        textRegion.getTextLines().add(line);
        doc.getRegions().add(textRegion);

        Path xmlPath = tmp.resolve("page_0004.xml");
        PageXmlMapper.write(doc, xmlPath);

        PageDocument parsed = PageXmlMapper.read(xmlPath);
        assertEquals("page_0004_clean.png", parsed.getImageFilename());
        assertEquals(1535, parsed.getImageWidth());
        assertEquals(2362, parsed.getImageHeight());
        assertEquals(2, parsed.getRegions().size());

        PageDocument.Region pImg = parsed.getRegions().get(0);
        assertEquals(PageRegionType.IMAGE, pImg.getRegionType());
        assertEquals("imageFile=page_0004_img_01.png", pImg.getCustomAttributes());
        assertEquals(100, pImg.getCoords().toBoundingBox().x);

        PageDocument.Region pText = parsed.getRegions().get(1);
        assertEquals(PageRegionType.TEXT, pText.getRegionType());
        assertEquals(1, pText.getTextLines().size());

        PageDocument.TextLine pLine = pText.getTextLines().get(0);
        assertEquals(2, pLine.getBaseline().getPoints().size());
        assertEquals(542, pLine.getBaseline().getPoints().get(0).y());
        assertEquals(1, pLine.getWords().size());

        PageDocument.Word pWord = pLine.getWords().get(0);
        assertEquals("Слово", pWord.getTextEquiv());
        assertEquals(0.95, pWord.getConfidence(), 1e-4);
        assertEquals(1, pWord.getGlyphs().size());

        PageDocument.Glyph pGlyph = pWord.getGlyphs().get(0);
        assertEquals("С", pGlyph.getTextEquiv());
        assertEquals(0.98, pGlyph.getConfidence(), 1e-4);
        assertEquals(32, pGlyph.getCoords().toBoundingBox().width);
    }

    @Test
    void tesseractOcrRecognizesSyntheticRussianTextAndMergesImageMetadata(@TempDir Path tmp) throws Exception {
        Path tessdata;
        try {
            tessdata = TesseractOcrEngine.resolveTessdataDir(null);
        } catch (IOException e) {
            Assumptions.abort("tessdata not available: " + e.getMessage());
            return;
        }
        Assumptions.assumeTrue(Files.exists(tessdata.resolve("rus.traineddata")), "rus.traineddata not installed");

        BufferedImage img = new BufferedImage(1000, 320, BufferedImage.TYPE_BYTE_GRAY);
        Graphics2D g = img.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, img.getWidth(), img.getHeight());
        g.setColor(Color.BLACK);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 56));
        g.drawString("ПРИВЕТ МИР", 80, 180);
        g.dispose();

        Path pagePng = tmp.resolve("page_0001_clean.png");
        ImageIO.write(img, "png", pagePng.toFile());

        PageMetadata meta = new PageMetadata(
                1,
                "BINARY_TEXT",
                0.0,
                img.getWidth(),
                img.getHeight(),
                List.of(new PageMetadata.ImageBox("page_0001_img_01.png", 10, 10, 50, 50)),
                List.of()
        );
        PageMetadata.write(meta, tmp.resolve("page_0001_meta.json"));

        Path xmlOut = tmp.resolve("page_0001.xml");
        try (TesseractOcrEngine engine = new TesseractOcrEngine(
                tessdata, "rus", 300, ITessAPI.TessPageSegMode.PSM_AUTO)) {
            TesseractOcrEngine.OcrResult res = engine.recognizePage(1, pagePng, tmp, xmlOut);
            assertEquals(1, res.imageRegions());
            assertTrue(res.textRegions() >= 1);
            assertTrue(res.lines() >= 1);
            assertTrue(res.words() >= 2);
            assertTrue(res.glyphs() >= 6);
            assertTrue(res.avgConfidence() > 50.0, "Unexpected low confidence: " + res.avgConfidence());
        }

        PageDocument parsed = PageXmlMapper.read(xmlOut);
        assertEquals(PageRegionType.IMAGE, parsed.getRegions().get(0).getRegionType());
        assertEquals("imageFile=page_0001_img_01.png", parsed.getRegions().get(0).getCustomAttributes());

        PageDocument.TextLine line = parsed.getRegions().get(1).getTextLines().get(0);
        assertNotNull(line.getTextEquiv());
        assertTrue(line.getTextEquiv().toUpperCase().contains("ПРИВЕТ"), "Got: " + line.getTextEquiv());
        assertEquals(2, line.getBaseline().getPoints().size());
        assertFalse(line.getWords().get(0).getGlyphs().isEmpty());
    }
}
