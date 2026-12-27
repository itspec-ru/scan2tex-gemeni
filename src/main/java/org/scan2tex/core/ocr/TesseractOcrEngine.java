package org.scan2tex.ocr;

import com.sun.jna.Pointer;
import net.sourceforge.tess4j.ITessAPI;
import net.sourceforge.tess4j.TessAPI;
import org.scan2tex.core.pagexml.PageDocument;
import org.scan2tex.core.pagexml.PageRegionType;
import org.scan2tex.core.pagexml.PageXmlMapper;
import org.scan2tex.preprocess.PageMetadata;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.awt.image.ComponentSampleModel;
import java.awt.image.DataBufferByte;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Runs Tesseract 5 (via Tess4J/TessAPI) on preprocessed/straightened pages,
 * extracts the full TextRegion -> TextLine -> Word -> Glyph hierarchy with baselines,
 * merges ImageRegion metadata from preprocessing, and writes PRImA PAGE XML.
 */
public class TesseractOcrEngine implements AutoCloseable {

    private static final List<Path> DEFAULT_TESSDATA_CANDIDATES = List.of(
            Path.of("/usr/share/tessdata"),
            Path.of("/usr/local/share/tessdata"),
            Path.of("/usr/share/tesseract-ocr/5/tessdata"),
            Path.of("/usr/share/tesseract-ocr/4.00/tessdata")
    );

    private static final int MIN_INK_PIXELS = 50;
    private static final int INK_GRAY_THRESHOLD = 200;

    private final TessAPI api;
    private ITessAPI.TessBaseAPI handle;
    private final Path tessdataDir;
    private final String language;
    private final int dpi;

    public record OcrResult(
            int pageNum,
            int imageRegions,
            int textRegions,
            int lines,
            int words,
            int glyphs,
            double avgConfidence
    ) {}

    public TesseractOcrEngine(Path tessdataDir, String language, int dpi, int psm) throws IOException {
        this.tessdataDir = resolveTessdataDir(tessdataDir);
        this.language = (language == null || language.isBlank()) ? "rus" : language.trim();
        this.dpi = dpi > 0 ? dpi : 300;

        this.api = TessAPI.INSTANCE;
        this.handle = api.TessBaseAPICreate();
        if (this.handle == null) {
            throw new IOException("Не удалось создать экземпляр TessBaseAPI");
        }
        int initRc = api.TessBaseAPIInit3(this.handle, this.tessdataDir.toString(), this.language);
        if (initRc != 0) {
            close();
            throw new IOException("Ошибка инициализации Tesseract (datapath="
                    + this.tessdataDir + ", lang=" + this.language + ")");
        }
        api.TessBaseAPISetVariable(this.handle, "user_defined_dpi", String.valueOf(this.dpi));
        api.TessBaseAPISetPageSegMode(this.handle, psm);
    }

    public static Path resolveTessdataDir(Path explicitDir) throws IOException {
        if (explicitDir != null) {
            if (!Files.isDirectory(explicitDir)) {
                throw new IOException("Директория tessdata не найдена: " + explicitDir);
            }
            return explicitDir;
        }
        String envPrefix = System.getenv("TESSDATA_PREFIX");
        if (envPrefix != null && !envPrefix.isBlank()) {
            Path envPath = Path.of(envPrefix);
            if (Files.isDirectory(envPath)) {
                return envPath;
            }
        }
        for (Path candidate : DEFAULT_TESSDATA_CANDIDATES) {
            if (Files.isDirectory(candidate)) {
                return candidate;
            }
        }
        throw new IOException("Не найдена директория tessdata (укажите --tessdata или TESSDATA_PREFIX)");
    }

    public Path getTessdataDir() {
        return tessdataDir;
    }

    public String getLanguage() {
        return language;
    }

    public int getDpi() {
        return dpi;
    }

    public OcrResult recognizePage(int pageNum, Path imagePng, Path metaDir, Path outputXmlPath) throws IOException {
        if (handle == null) {
            throw new IllegalStateException("TesseractOcrEngine уже закрыт");
        }

        BufferedImage img = ImageIO.read(imagePng.toFile());
        if (img == null) {
            throw new IOException("Не удалось прочитать изображение: " + imagePng);
        }

        int width = img.getWidth();
        int height = img.getHeight();

        PageDocument doc = new PageDocument();
        doc.setImageFilename(imagePng.getFileName().toString());
        doc.setImageWidth(width);
        doc.setImageHeight(height);

        PageMetadata meta = loadMetadataIfExists(pageNum, metaDir);
        int imageRegionCount = attachImageRegions(doc, pageNum, meta, metaDir);

        boolean isMarkedBlank = meta != null && "BLANK".equalsIgnoreCase(meta.type());
        ByteBuffer grayBuf = toGrayscaleBuffer(img);
        boolean hasInk = !isMarkedBlank && countInkPixels(grayBuf) >= MIN_INK_PIXELS;

        int textRegionCount = 0;
        int lineCount = 0;
        int wordCount = 0;
        int glyphCount = 0;
        double confSum = 0.0;
        int confItems = 0;

        if (hasInk) {
            grayBuf.rewind();
            api.TessBaseAPISetImage(handle, grayBuf, width, height, 1, width);
            int rc = api.TessBaseAPIRecognize(handle, null);
            try {
                if (rc == 0) {
                    List<PageDocument.Region> textRegions = extractHierarchy();
                    for (PageDocument.Region region : textRegions) {
                        doc.getRegions().add(region);
                        textRegionCount++;
                        for (PageDocument.TextLine line : region.getTextLines()) {
                            lineCount++;
                            for (PageDocument.Word word : line.getWords()) {
                                wordCount++;
                                if (word.getConfidence() != null) {
                                    confSum += word.getConfidence();
                                    confItems++;
                                }
                                glyphCount += word.getGlyphs().size();
                            }
                        }
                    }
                }
            } finally {
                api.TessBaseAPIClear(handle);
            }
        }

        PageXmlMapper.write(doc, outputXmlPath);
        double avgConf = confItems > 0 ? (confSum / confItems) * 100.0 : 0.0;
        return new OcrResult(pageNum, imageRegionCount, textRegionCount, lineCount, wordCount, glyphCount, avgConf);
    }

    private PageMetadata loadMetadataIfExists(int pageNum, Path metaDir) throws IOException {
        if (metaDir == null || !Files.isDirectory(metaDir)) {
            return null;
        }
        Path metaPath = metaDir.resolve(String.format("page_%04d_meta.json", pageNum));
        if (!Files.exists(metaPath)) {
            return null;
        }
        return PageMetadata.read(metaPath);
    }

    private int attachImageRegions(PageDocument doc, int pageNum, PageMetadata meta, Path metaDir) throws IOException {
        int idx = 1;
        if (meta != null && meta.imageRegions() != null) {
            for (PageMetadata.ImageBox box : meta.imageRegions()) {
                PageDocument.Region region = new PageDocument.Region();
                region.setId(String.format("img_%02d", idx++));
                region.setRegionType(PageRegionType.IMAGE);
                region.setCoords(PageDocument.Coords.fromBoundingBox(box.x(), box.y(), box.width(), box.height()));
                if (box.file() != null && !box.file().isBlank()) {
                    region.setCustomAttributes("imageFile=" + box.file());
                }
                doc.getRegions().add(region);
            }
            return idx - 1;
        }

        if (metaDir == null || !Files.isDirectory(metaDir)) {
            return 0;
        }
        Pattern imgPattern = Pattern.compile(String.format("page_%04d_img_\\d{2}\\.png", pageNum));
        List<Path> crops;
        try (Stream<Path> files = Files.list(metaDir)) {
            crops = files
                    .filter(p -> imgPattern.matcher(p.getFileName().toString()).matches())
                    .sorted(Comparator.comparing(p -> p.getFileName().toString()))
                    .toList();
        }
        for (Path crop : crops) {
            BufferedImage cropImg = ImageIO.read(crop.toFile());
            int cw = cropImg != null ? cropImg.getWidth() : 0;
            int ch = cropImg != null ? cropImg.getHeight() : 0;
            PageDocument.Region region = new PageDocument.Region();
            region.setId(String.format("img_%02d", idx++));
            region.setRegionType(PageRegionType.IMAGE);
            region.setCoords(PageDocument.Coords.fromBoundingBox(0, 0, cw, ch));
            region.setCustomAttributes("imageFile=" + crop.getFileName());
            doc.getRegions().add(region);
        }
        return idx - 1;
    }

    private List<PageDocument.Region> extractHierarchy() {
        List<PageDocument.Region> rawRegions = new ArrayList<>();
        ITessAPI.TessResultIterator ri = api.TessBaseAPIGetIterator(handle);
        if (ri == null) {
            return rawRegions;
        }

        IntBuffer x1 = IntBuffer.allocate(1);
        IntBuffer y1 = IntBuffer.allocate(1);
        IntBuffer x2 = IntBuffer.allocate(1);
        IntBuffer y2 = IntBuffer.allocate(1);

        try {
            ITessAPI.TessPageIterator pi = api.TessResultIteratorGetPageIterator(ri);
            if (pi == null) {
                return rawRegions;
            }
            api.TessPageIteratorBegin(pi);

            PageDocument.Region currentRegion = null;
            PageDocument.TextLine currentLine = null;
            PageDocument.Word currentWord = null;

            do {
                if (api.TessPageIteratorIsAtBeginningOf(pi, ITessAPI.TessPageIteratorLevel.RIL_BLOCK) != 0) {
                    currentRegion = new PageDocument.Region();
                    currentRegion.setRegionType(PageRegionType.TEXT);
                    currentRegion.setCoords(readCoords(pi, ITessAPI.TessPageIteratorLevel.RIL_BLOCK, x1, y1, x2, y2));
                    currentRegion.setTextEquiv(cleanText(readText(ri, ITessAPI.TessPageIteratorLevel.RIL_BLOCK)));
                    rawRegions.add(currentRegion);
                    currentLine = null;
                    currentWord = null;
                }

                if (api.TessPageIteratorIsAtBeginningOf(pi, ITessAPI.TessPageIteratorLevel.RIL_TEXTLINE) != 0) {
                    if (currentRegion == null) {
                        currentRegion = new PageDocument.Region();
                        currentRegion.setRegionType(PageRegionType.TEXT);
                        currentRegion.setCoords(readCoords(pi, ITessAPI.TessPageIteratorLevel.RIL_BLOCK, x1, y1, x2, y2));
                        rawRegions.add(currentRegion);
                    }
                    currentLine = new PageDocument.TextLine();
                    currentLine.setCoords(readCoords(pi, ITessAPI.TessPageIteratorLevel.RIL_TEXTLINE, x1, y1, x2, y2));
                    currentLine.setBaseline(readBaseline(pi, x1, y1, x2, y2));
                    currentLine.setTextEquiv(cleanText(readText(ri, ITessAPI.TessPageIteratorLevel.RIL_TEXTLINE)));
                    currentRegion.getTextLines().add(currentLine);
                    currentWord = null;
                }

                if (api.TessPageIteratorIsAtBeginningOf(pi, ITessAPI.TessPageIteratorLevel.RIL_WORD) != 0) {
                    if (currentLine != null) {
                        currentWord = new PageDocument.Word();
                        currentWord.setCoords(readCoords(pi, ITessAPI.TessPageIteratorLevel.RIL_WORD, x1, y1, x2, y2));
                        currentWord.setTextEquiv(cleanText(readText(ri, ITessAPI.TessPageIteratorLevel.RIL_WORD)));
                        currentWord.setConfidence(normalizeConfidence(
                                api.TessResultIteratorConfidence(ri, ITessAPI.TessPageIteratorLevel.RIL_WORD)));
                        currentLine.getWords().add(currentWord);
                    }
                }

                if (currentWord != null) {
                    String symText = readText(ri, ITessAPI.TessPageIteratorLevel.RIL_SYMBOL);
                    if (symText != null && !symText.isEmpty()) {
                        PageDocument.Glyph glyph = new PageDocument.Glyph();
                        glyph.setCoords(readCoords(pi, ITessAPI.TessPageIteratorLevel.RIL_SYMBOL, x1, y1, x2, y2));
                        glyph.setTextEquiv(symText);
                        glyph.setConfidence(normalizeConfidence(
                                api.TessResultIteratorConfidence(ri, ITessAPI.TessPageIteratorLevel.RIL_SYMBOL)));
                        currentWord.getGlyphs().add(glyph);
                    }
                }
            } while (api.TessPageIteratorNext(pi, ITessAPI.TessPageIteratorLevel.RIL_SYMBOL) != 0);
        } finally {
            api.TessResultIteratorDelete(ri);
        }

        List<PageDocument.Region> result = new ArrayList<>();
        int rIdx = 1;
        for (PageDocument.Region region : rawRegions) {
            region.getTextLines().removeIf(line -> {
                line.getWords().removeIf(w ->
                        (w.getTextEquiv() == null || w.getTextEquiv().isBlank()) && w.getGlyphs().isEmpty());
                return line.getWords().isEmpty() && (line.getTextEquiv() == null || line.getTextEquiv().isBlank());
            });
            if (region.getTextLines().isEmpty()) {
                continue;
            }
            String rId = String.format("r_%02d", rIdx++);
            region.setId(rId);
            int lIdx = 1;
            for (PageDocument.TextLine line : region.getTextLines()) {
                String lId = String.format("%s_l_%02d", rId, lIdx++);
                line.setId(lId);
                int wIdx = 1;
                for (PageDocument.Word word : line.getWords()) {
                    String wId = String.format("%s_w_%02d", lId, wIdx++);
                    word.setId(wId);
                    int gIdx = 1;
                    for (PageDocument.Glyph glyph : word.getGlyphs()) {
                        glyph.setId(String.format("%s_g_%02d", wId, gIdx++));
                    }
                }
            }
            result.add(region);
        }
        return result;
    }

    private PageDocument.Coords readCoords(ITessAPI.TessPageIterator pi, int level,
                                           IntBuffer x1, IntBuffer y1, IntBuffer x2, IntBuffer y2) {
        x1.clear();
        y1.clear();
        x2.clear();
        y2.clear();
        if (api.TessPageIteratorBoundingBox(pi, level, x1, y1, x2, y2) == 0) {
            return new PageDocument.Coords();
        }
        int left = x1.get(0);
        int top = y1.get(0);
        int width = Math.max(0, x2.get(0) - left);
        int height = Math.max(0, y2.get(0) - top);
        return PageDocument.Coords.fromBoundingBox(left, top, width, height);
    }

    private PageDocument.Coords readBaseline(ITessAPI.TessPageIterator pi,
                                             IntBuffer x1, IntBuffer y1, IntBuffer x2, IntBuffer y2) {
        x1.clear();
        y1.clear();
        x2.clear();
        y2.clear();
        PageDocument.Coords baseline = new PageDocument.Coords();
        if (api.TessPageIteratorBaseline(pi, ITessAPI.TessPageIteratorLevel.RIL_TEXTLINE, x1, y1, x2, y2) != 0) {
            baseline.getPoints().add(new PageDocument.Point(x1.get(0), y1.get(0)));
            baseline.getPoints().add(new PageDocument.Point(x2.get(0), y2.get(0)));
        }
        return baseline;
    }

    private String readText(ITessAPI.TessResultIterator ri, int level) {
        Pointer ptr = api.TessResultIteratorGetUTF8Text(ri, level);
        if (ptr == null) {
            return null;
        }
        try {
            return ptr.getString(0, "UTF-8");
        } finally {
            api.TessDeleteText(ptr);
        }
    }

    private static String cleanText(String raw) {
        if (raw == null) {
            return null;
        }
        String normalized = raw.replace("\r\n", "\n").stripTrailing();
        return normalized.isEmpty() ? null : normalized;
    }

    private static double normalizeConfidence(float rawConf) {
        double c = rawConf / 100.0;
        if (c < 0.0) return 0.0;
        if (c > 1.0) return 1.0;
        return c;
    }

    private static ByteBuffer toGrayscaleBuffer(BufferedImage img) {
        int w = img.getWidth();
        int h = img.getHeight();
        ByteBuffer buf = ByteBuffer.allocateDirect(w * h);

        if (img.getType() == BufferedImage.TYPE_BYTE_GRAY
                && img.getRaster().getDataBuffer() instanceof DataBufferByte db) {
            byte[] data = db.getData();
            int scanlineStride = img.getRaster().getSampleModel() instanceof ComponentSampleModel csm
                    ? csm.getScanlineStride()
                    : w;
            if (scanlineStride == w && data.length >= w * h) {
                buf.put(data, 0, w * h);
                buf.flip();
                return buf;
            }
            int[] row = new int[w];
            for (int y = 0; y < h; y++) {
                img.getRaster().getPixels(0, y, w, 1, row);
                for (int x = 0; x < w; x++) {
                    buf.put((byte) (row[x] & 0xFF));
                }
            }
            buf.flip();
            return buf;
        }

        int[] rgbRow = new int[w];
        for (int y = 0; y < h; y++) {
            img.getRGB(0, y, w, 1, rgbRow, 0, w);
            for (int x = 0; x < w; x++) {
                int argb = rgbRow[x];
                int r = (argb >> 16) & 0xFF;
                int g = (argb >> 8) & 0xFF;
                int b = argb & 0xFF;
                int lum = (int) Math.round(0.299 * r + 0.587 * g + 0.114 * b);
                buf.put((byte) lum);
            }
        }
        buf.flip();
        return buf;
    }

    private static int countInkPixels(ByteBuffer grayBuf) {
        int count = 0;
        int len = grayBuf.limit();
        for (int i = 0; i < len; i++) {
            int val = grayBuf.get(i) & 0xFF;
            if (val < INK_GRAY_THRESHOLD) {
                count++;
                if (count >= MIN_INK_PIXELS) {
                    return count;
                }
            }
        }
        return count;
    }

    @Override
    public void close() {
        if (handle != null) {
            api.TessBaseAPIDelete(handle);
            handle = null;
        }
    }
}
