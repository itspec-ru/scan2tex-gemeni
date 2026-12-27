package org.scan2tex.cli;

import org.scan2tex.preprocess.LineStraightener;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Option;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

@Command(
    name = "straighten",
    description = "Выпрямление базовых линий текстовых строк и генерация debug-оверлеев"
)
public class StraightenCommand implements Callable<Integer> {

    private static final Pattern PAGE_FILE_PATTERN = Pattern.compile("page_(\\d{4})_clean\\.png");

    @Option(names = {"-w", "--work-dir"}, description = "Корневая рабочая директория книги")
    private Path workDir;

    @Option(names = {"-i", "--input"}, description = "Папка с очищенными page_XXXX_clean.png")
    private Path inputDir;

    @Option(names = {"-o", "--output"}, description = "Папка для выпрямленных страниц")
    private Path outputDir;

    @Option(names = {"-d", "--debug"}, description = "Папка для debug-оверлеев")
    private Path debugDir;

    @Mixin
    private PageRangeOption pageRange;

    @Override
    public Integer call() throws Exception {
        Path resolvedInput = inputDir;
        Path resolvedOutput = outputDir;
        Path resolvedDebug = debugDir;

        if (workDir != null) {
            if (resolvedInput == null) {
                resolvedInput = workDir.resolve("01_preprocessed");
            }
            if (resolvedOutput == null) {
                resolvedOutput = workDir.resolve("01_straightened");
            }
            if (resolvedDebug == null) {
                resolvedDebug = workDir.resolve("debug_lines");
            }
        } else {
            if (resolvedInput == null) {
                System.err.println("Ошибка: укажите --work-dir или --input.");
                return 1;
            }
            if (resolvedOutput == null) {
                resolvedOutput = Path.of("work", "straightened");
            }
            if (resolvedDebug == null) {
                resolvedDebug = Path.of("work", "debug_lines");
            }
        }

        if (!Files.isDirectory(resolvedInput)) {
            System.err.println("Ошибка: папка со страницами не найдена: " + resolvedInput);
            return 1;
        }

        // maxPage = максимальный 4-значный номер среди файлов (count() не годится — пропускаются номера страниц)
        int maxPage = 0;
        try (Stream<Path> files = Files.list(resolvedInput)) {
            for (Path p : (Iterable<Path>) files::iterator) {
                Matcher m = PAGE_FILE_PATTERN.matcher(p.getFileName().toString());
                if (m.matches()) {
                    maxPage = Math.max(maxPage, Integer.parseInt(m.group(1)));
                }
            }
        }

        if (maxPage == 0) {
            System.err.println("Ошибка: в папке " + resolvedInput + " не найдено файлов page_XXXX_clean.png");
            return 1;
        }

        List<Integer> pages = pageRange.resolvePages(maxPage);
        LineStraightener straightener = new LineStraightener();

        for (int pageNum : pages) {
            Path pageFile = resolvedInput.resolve(String.format("page_%04d_clean.png", pageNum));
            if (!Files.exists(pageFile)) {
                System.err.println("Файл не найден: " + pageFile);
                continue;
            }
            var res = straightener.straightenPage(pageNum, pageFile, resolvedOutput, resolvedDebug);
            System.out.printf("Стр. %04d -> строк: %2d | выпрямлено: %2d | макс. сдвиг: %.1f px%n",
                res.pageNum(), res.linesFound(), res.linesStraightened(), res.maxShiftPx());
        }
        return 0;
    }
}