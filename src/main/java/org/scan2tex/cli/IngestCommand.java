package org.scan2tex.cli;

import java.nio.file.Path;
import java.util.concurrent.Callable;
import org.scan2tex.config.BookConfig;
import org.scan2tex.config.ConfigLoader;
import org.scan2tex.config.LayoutProfile;
import org.scan2tex.core.ingest.PageIngestor;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

@Command(
        name = "ingest",
        description = "Извлекает страницы из PDF или папки со сканами, выравнивает перекос и нормализует DPI."
)
public class IngestCommand implements Callable<Integer> {

    @Option(names = {"-w", "--work-dir"}, required = true, description = "Путь к рабочей папке книги")
    private Path workDir;

    @Option(names = {"--profiles-dir"}, defaultValue = "profiles", description = "Директория с профилями вёрстки")
    private Path profilesDir;

    @Option(names = {"--binarize"}, defaultValue = "false", description = "Применять адаптивную бинаризацию при сохранении")
    private boolean binarize;

    @Option(names = {"--pages"}, description = "Диапазон страниц для обработки (например: 1-10 или 5)")
    private String pagesRange;

    @Override
    public Integer call() throws Exception {
        BookConfig bookConfig = ConfigLoader.loadBookConfig(workDir.resolve("book-config.json"));
        LayoutProfile baseProfile = ConfigLoader.loadProfile(profilesDir, bookConfig.profileId());
        LayoutProfile effectiveProfile = ConfigLoader.resolveEffectiveProfile(baseProfile, bookConfig);

        Integer startPage = null;
        Integer endPage = null;
        if (pagesRange != null && !pagesRange.isBlank()) {
            String[] parts = pagesRange.trim().split("-");
            startPage = Integer.parseInt(parts[0].trim());
            endPage = (parts.length > 1) ? Integer.parseInt(parts[1].trim()) : startPage;
        }

        System.out.println("Запуск этапа ingest для книги: " + bookConfig.title());
        System.out.println("Профиль вёрстки: " + effectiveProfile.profileId() + " (" + effectiveProfile.description() + ")");

        PageIngestor ingestor = new PageIngestor();
        int count = ingestor.ingest(bookConfig, effectiveProfile, workDir.resolve("01_images"), binarize, startPage, endPage);

        System.out.println("Готово. Подготовлено страниц: " + count);
        return 0;
    }
}
