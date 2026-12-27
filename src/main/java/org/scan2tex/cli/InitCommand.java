package org.scan2tex.cli;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import org.scan2tex.config.BookConfig;
import org.scan2tex.config.ConfigLoader;
import org.scan2tex.config.PatchFile;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

@Command(
        name = "init",
        description = "Создаёт рабочую директорию книги, шаблон book-config.json и patches.json."
)
public class InitCommand implements Callable<Integer> {

    @Option(names = {"-w", "--work-dir"}, required = true, description = "Путь к рабочей папке книги (например, work/tom1)")
    private Path workDir;

    @Option(names = {"-i", "--input"}, required = true, description = "Путь к входному PDF-файлу или папке со сканами")
    private Path inputPath;

    @Option(names = {"-p", "--profile"}, defaultValue = "fiction-60x90-16", description = "ID профиля вёрстки из папки profiles/")
    private String profileId;

    @Option(names = {"-l", "--lang"}, defaultValue = "rus", description = "Языки OCR (например, rus или rus+eng)")
    private String languages;

    @Override
    public Integer call() throws Exception {
        Files.createDirectories(workDir.resolve("01_images"));
        Files.createDirectories(workDir.resolve("01_preprocessed"));
        Files.createDirectories(workDir.resolve("01_straightened"));
        Files.createDirectories(workDir.resolve("02_pagexml_raw"));
        Files.createDirectories(workDir.resolve("03_pagexml_patched"));
        Files.createDirectories(workDir.resolve("04_tex_project/pages"));
        Files.createDirectories(workDir.resolve("04_tex_project/assets"));
        Files.createDirectories(workDir.resolve("debug_preproc"));
        Files.createDirectories(workDir.resolve("debug_lines"));

        String bookId = workDir.getFileName().toString();
        BookConfig config = new BookConfig(
                bookId,
                "Книга: " + bookId,
                profileId,
                inputPath.toAbsolutePath().toString(),
                "tesseract",
                languages,
                300,
                true,
                false,
                Map.of()
        );

        Path configPath = workDir.resolve("book-config.json");
        ConfigLoader.saveBookConfig(configPath, config);

        Path patchesPath = workDir.resolve("patches.json");
        if (!Files.exists(patchesPath)) {
            ConfigLoader.savePatchFile(patchesPath, new PatchFile("1.0", List.of()));
        }

        System.out.println("Рабочая директория инициализирована: " + workDir.toAbsolutePath());
        System.out.println("Конфигурация сохранена в: " + configPath.toAbsolutePath());
        System.out.println("Файл патчей создан: " + patchesPath.toAbsolutePath());
        return 0;
    }
}
