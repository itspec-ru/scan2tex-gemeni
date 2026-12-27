package org.scan2tex.cli;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.stream.Stream;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.scan2tex.config.BookConfig;
import org.scan2tex.config.ConfigLoader;
import org.scan2tex.config.LayoutProfile;
import org.scan2tex.core.ingest.PageIngestor;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Option;

@Command(
        name = "ingest",
        description = "Извлекает страницы из PDF или папки со сканами, выравнивает перекос и нормализует DPI."
)
public class IngestCommand implements Callable<Integer> {

    private static final Set<String> SUPPORTED_EXT = Set.of(".png", ".jpg", ".jpeg", ".tif", ".tiff", ".bmp");

    @Option(names = {"-w", "--work-dir"}, required = true, description = "Путь к рабочей папке книги")
    private Path workDir;

    @Option(names = {"--profiles-dir"}, defaultValue = "profiles", description = "Директория с профилями вёрстки")
    private Path profilesDir;

    @Option(names = {"--binarize"}, defaultValue = "false", description = "Применять адаптивную бинаризацию при сохранении")
    private boolean binarize;

    @Mixin
    private PageRangeOption pageRange;

    @Override
    public Integer call() throws Exception {
        BookConfig bookConfig = ConfigLoader.loadBookConfig(workDir.resolve("book-config.json"));
        LayoutProfile baseProfile = ConfigLoader.loadProfile(profilesDir, bookConfig.profileId());
        LayoutProfile effectiveProfile = ConfigLoader.resolveEffectiveProfile(baseProfile, bookConfig);

        Path input = Path.of(bookConfig.inputPath());
        int maxPage = detectTotalPages(input);
        List<Integer> pages = pageRange.resolvePages(maxPage);

        System.out.println("Запуск этапа ingest для книги: " + bookConfig.title());
        System.out.println("Профиль вёрстки: " + effectiveProfile.profileId() + " (" + effectiveProfile.description() + ")");

        PageIngestor ingestor = new PageIngestor();
        Path outputImagesDir = workDir.resolve("01_images");
        int count = 0;
        for (int pageNum : pages) {
            count += ingestor.ingest(bookConfig, effectiveProfile, outputImagesDir, binarize, pageNum, pageNum);
        }

        System.out.println("Готово. Подготовлено страниц: " + count);
        return 0;
    }

    private int detectTotalPages(Path input) throws Exception {
        if (!Files.exists(input)) {
            throw new IllegalArgumentException("Входной путь не существует: " + input.toAbsolutePath());
        }
        if (Files.isDirectory(input)) {
            try (Stream<Path> stream = Files.list(input)) {
                return (int) stream
                        .filter(Files::isRegularFile)
                        .filter(this::isSupportedImage)
                        .count();
            }
        }
        if (input.toString().toLowerCase(Locale.ROOT).endsWith(".pdf")) {
            try (PDDocument doc = Loader.loadPDF(input.toFile())) {
                return doc.getNumberOfPages();
            }
        }
        throw new IllegalArgumentException("Неподдерживаемый формат входных данных: " + input);
    }

    private boolean isSupportedImage(Path path) {
        String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        for (String ext : SUPPORTED_EXT) {
            if (name.endsWith(ext)) {
                return true;
            }
        }
        return false;
    }
}
