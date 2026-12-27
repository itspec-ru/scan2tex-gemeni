package org.scan2tex.cli;

import org.scan2tex.config.BookConfig;
import org.scan2tex.config.ConfigLoader;
import org.scan2tex.config.LayoutProfile;
import org.scan2tex.core.pagexml.PageDocument;
import org.scan2tex.core.pagexml.PageXmlMapper;
import org.scan2tex.core.tex.LayoutMode;
import org.scan2tex.core.tex.LuaLaTeXGenerator;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Option;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

@Command(
        name = "build-tex",
        description = "Генерирует проект LuaLaTeX в 04_tex_project и опционально компилирует main.pdf"
)
public class BuildTexCommand implements Callable<Integer> {

    private static final Pattern XML_PATTERN = Pattern.compile("page_(\\d{4})\\.xml");

    @Option(names = {"-w", "--work-dir"}, required = true, description = "Корневая рабочая директория книги")
    private Path workDir;

    @Option(names = {"--profiles-dir"}, defaultValue = "profiles", description = "Директория с профилями вёрстки")
    private Path profilesDir;

    @Option(
            names = {"--layout-mode", "--mode"},
            defaultValue = "LAYOUT",
            description = "Режим вёрстки: LAYOUT (близко к скану, по умолчанию) или BOOK (современная книга)"
    )
    private String layoutModeRaw;

    @Option(names = {"--compile"}, defaultValue = "false", description = "Запустить lualatex после генерации")
    private boolean compile;

    @Option(names = {"--max-passes"}, defaultValue = "3", description = "Максимум проходов lualatex при Rerun")
    private int maxPasses;

    @Mixin
    private PageRangeOption pageRange;

    @Override
    public Integer call() throws Exception {
        LayoutMode layoutMode = LayoutMode.fromCli(layoutModeRaw);

        Path patchedDir = workDir.resolve("03_pagexml_patched");
        Path rawDir = workDir.resolve("02_pagexml_raw");
        Path xmlDir = Files.isDirectory(patchedDir) ? patchedDir : rawDir;
        if (!Files.isDirectory(xmlDir)) {
            System.err.println("Ошибка: не найдена директория PAGE XML (" + patchedDir + " / " + rawDir + ")");
            return 1;
        }

        BookConfig cfg = ConfigLoader.loadBookConfig(workDir.resolve("book-config.json"));
        LayoutProfile base = ConfigLoader.loadProfile(profilesDir, cfg.profileId());
        LayoutProfile profile = ConfigLoader.resolveEffectiveProfile(base, cfg);

        int maxPage = 0;
        try (Stream<Path> files = Files.list(xmlDir)) {
            for (Path p : (Iterable<Path>) files::iterator) {
                Matcher m = XML_PATTERN.matcher(p.getFileName().toString());
                if (m.matches()) {
                    maxPage = Math.max(maxPage, Integer.parseInt(m.group(1)));
                }
            }
        }
        if (maxPage == 0) {
            System.err.println("Ошибка: в " + xmlDir + " не найдено page_XXXX.xml");
            return 1;
        }

        List<Integer> pages = pageRange.resolvePages(maxPage);
        List<LuaLaTeXGenerator.PageEntry> entries = new ArrayList<>();
        for (int pageNum : pages) {
            Path xml = xmlDir.resolve(String.format("page_%04d.xml", pageNum));
            if (Files.exists(xml)) {
                entries.add(new LuaLaTeXGenerator.PageEntry(pageNum, PageXmlMapper.read(xml)));
            }
        }

        Path assetsSource = Files.isDirectory(workDir.resolve("01_straightened"))
                ? workDir.resolve("01_straightened")
                : workDir.resolve("01_preprocessed");
        Path texProjectDir = workDir.resolve("04_tex_project");

        LuaLaTeXGenerator generator = new LuaLaTeXGenerator();
        LuaLaTeXGenerator.BuildResult res = generator.generate(
                cfg, profile, entries, assetsSource, texProjectDir, layoutMode
        );
        System.out.printf("Режим: %s | страниц TeX: %d | ассетов: %d | %s%n",
                layoutMode, res.pagesGenerated(), res.assetsCopied(), res.mainTexPath());
        for (String w : res.warnings()) {
            System.err.println("  WARN: " + w);
        }

        if (compile) {
            int code = runLuaLaTeX(texProjectDir, maxPasses);
            if (code != 0) {
                System.err.println("lualatex завершился с кодом " + code);
                return code;
            }
        }
        return 0;
    }

    private int runLuaLaTeX(Path dir, int maxPasses) throws Exception {
        int code = 0;
        for (int pass = 1; pass <= maxPasses; pass++) {
            Process proc = new ProcessBuilder(
                    "lualatex", "-interaction=nonstopmode", "-halt-on-error", "main.tex"
            )
                    .directory(dir.toFile())
                    .inheritIO()
                    .start();
            code = proc.waitFor();
            if (code != 0) return code;

            Path log = dir.resolve("main.log");
            if (!Files.exists(log)) break;
            String content = Files.readString(log, StandardCharsets.ISO_8859_1);
            boolean needRerun = content.contains("Rerun") || content.contains("rerun");
            if (!needRerun) break;
        }
        return code;
    }
}
