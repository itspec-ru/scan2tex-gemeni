package org.scan2tex.core.tex;

import org.scan2tex.config.BookConfig;
import org.scan2tex.config.LayoutProfile;
import org.scan2tex.core.ocr.LayoutAlignmentDetector;
import org.scan2tex.core.pagexml.PageDocument;
import org.scan2tex.core.pagexml.PageRegionType;
import org.scan2tex.core.pagexml.RegionAttributes;

import java.awt.Rectangle;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

public final class LuaLaTeXGenerator {

    public record BuildResult(
            int pagesGenerated,
            int assetsCopied,
            Path mainTexPath,
            List<String> warnings
    ) {}

    public record PageEntry(int pageNum, PageDocument doc) {}

    public BuildResult generate(
            BookConfig config,
            LayoutProfile profile,
            List<PageEntry> pages,
            Path assetsSourceDir,
            Path texProjectDir,
            LayoutMode layoutMode
    ) throws IOException {
        LayoutMode mode = layoutMode != null ? layoutMode : LayoutMode.LAYOUT;
        Path pagesDir = texProjectDir.resolve("pages");
        Path assetsDir = texProjectDir.resolve("assets");
        Files.createDirectories(pagesDir);
        Files.createDirectories(assetsDir);

        List<String> warnings = new ArrayList<>();
        int assetsCopied = 0;
        List<Integer> generated = new ArrayList<>();

        for (PageEntry entry : pages) {
            assetsCopied += copyPageAssets(entry.doc(), assetsSourceDir, assetsDir);
            String tex = (mode == LayoutMode.LAYOUT)
                    ? renderLayoutPage(entry, profile, assetsDir, warnings)
                    : renderBookPage(entry, profile, assetsDir, warnings);
            Path out = pagesDir.resolve(String.format(Locale.ROOT, "page_%04d.tex", entry.pageNum()));
            Files.writeString(out, tex, StandardCharsets.UTF_8);
            generated.add(entry.pageNum());
        }

        String main = renderMainTex(config, profile, generated, mode);
        Path mainPath = texProjectDir.resolve("main.tex");
        Files.writeString(mainPath, main, StandardCharsets.UTF_8);

        return new BuildResult(generated.size(), assetsCopied, mainPath, warnings);
    }

    // ------------------------------------------------------------------ assets

    private int copyPageAssets(PageDocument doc, Path assetsSourceDir, Path assetsDir) throws IOException {
        if (assetsSourceDir == null || !Files.isDirectory(assetsSourceDir)) return 0;
        int copied = 0;
        for (PageDocument.Region region : doc.getRegions()) {
            if (region.getRegionType() != PageRegionType.IMAGE) continue;
            String file = sanitizeAssetFileName(extractImageFile(region.getCustomAttributes()));
            if (file == null) continue;
            Path src = assetsSourceDir.resolve(file);
            if (Files.isRegularFile(src)) {
                Files.copy(src, assetsDir.resolve(file), StandardCopyOption.REPLACE_EXISTING);
                copied++;
            }
        }
        return copied;
    }

    // ------------------------------------------------------------------ LAYOUT

    private String renderLayoutPage(PageEntry entry, LayoutProfile profile, Path assetsDir, List<String> warnings) {
        PageDocument doc = entry.doc();
        LayoutProfile.PageGeometry geom = profile != null ? profile.pageGeometry() : null;
        double trimW = geom != null ? geom.trimWidthMm() : 145.0;
        double trimH = geom != null ? geom.trimHeightMm() : 215.0;
        double firstLineIndentMm = (profile != null && profile.typography() != null
                && profile.typography().firstLineIndentMm() > 0)
                ? profile.typography().firstLineIndentMm() : 5.0;

        int imgW = Math.max(1, doc.getImageWidth());
        int imgH = Math.max(1, doc.getImageHeight());
        double scaleX = trimW / imgW;
        double scaleY = trimH / imgH;

        StringBuilder sb = new StringBuilder();
        sb.append("% page_").append(String.format("%04d", entry.pageNum())).append(".tex (LAYOUT)\n");
        sb.append("\\thispagestyle{empty}%\n");
        sb.append("\\AddToShipoutPictureBG*{%\n");
        sb.append("  \\begin{tikzpicture}[remember picture,overlay]\n");

        for (PageDocument.Region region : sortedRegions(doc)) {
            Rectangle box = region.getCoords().toBoundingBox();
            if (box.width <= 0 || box.height <= 0) continue;

            double xMm = box.x * scaleX;
            double yMm = box.y * scaleY;
            double wMm = box.width * scaleX;
            double hMm = box.height * scaleY;

            if (region.getRegionType() == PageRegionType.IMAGE) {
                String imgFile = sanitizeAssetFileName(extractImageFile(region.getCustomAttributes()));
                if (imgFile == null || !Files.isRegularFile(assetsDir.resolve(imgFile))) {
                    warnings.add("стр. " + entry.pageNum() + ": не найден ассет " + imgFile);
                    continue;
                }
                sb.append(String.format(Locale.ROOT,
                        "    \\node[anchor=north west,inner sep=0pt] at ([xshift=%.2fmm,yshift=-%.2fmm]current page.north west) {%n"
                                + "      \\includegraphics[width=%.2fmm,height=%.2fmm,keepaspectratio]{assets/%s}%%%n"
                                + "    };%n",
                        xMm, yMm, wMm, hMm, imgFile));
            } else if (region.getRegionType() == PageRegionType.TEXT) {
                List<String> lines = extractLines(region);
                if (lines.isEmpty()) continue;

                String subType = normSubType(region.getSubType());
                double lineHeightMm = hMm / Math.max(1, lines.size());
                double lineHeightPt = lineHeightMm * 72.0 / 25.4;
                double fontSizePt = clamp(lineHeightPt / 1.2, 6.0, 24.0);
                if ("heading".equals(subType)) {
                    fontSizePt = clamp(fontSizePt * 1.15, 6.0, 28.0);
                }
                String style = switch (subType) {
                    case "heading" -> "\\bfseries ";
                    case "header" -> "\\itshape ";
                    default -> "";
                };

                Double tracking = resolveTracking(region, profile, subType);
                LayoutProfile.TextAlign fallbackAlign =
                        (lines.size() >= 4 && wMm >= pageTextWidthMm(geom) * 0.78)
                                ? LayoutProfile.TextAlign.JUSTIFY
                                : LayoutProfile.TextAlign.LEFT;
                LayoutProfile.TextAlign alignment = resolveAlignment(
                        region, doc, profile, subType, fallbackAlign);
                LayoutProfile.AlignScope fallbackScope =
                        (alignment == LayoutProfile.TextAlign.JUSTIFY && lines.size() >= 4)
                                ? LayoutProfile.AlignScope.PAGE
                                : LayoutProfile.AlignScope.REGION;
                LayoutProfile.AlignScope alignScope = resolveAlignScope(
                        region, doc, profile, subType, fallbackScope);

                double effectiveX = xMm;
                double effectiveW = wMm + 0.5;
                if (alignScope == LayoutProfile.AlignScope.PAGE) {
                    effectiveX = pageLeftMarginMm(geom, entry.pageNum());
                    effectiveW = pageTextWidthMm(geom);
                }

                String tikzAlign = switch (alignment) {
                    case LEFT -> "left";
                    case CENTER -> "center";
                    case RIGHT -> "right";
                    case JUSTIFY -> "justify";
                };

                String trackingCmd = formatTrackingCmd(tracking);
                boolean explicitIndentUsed = alignment == LayoutProfile.TextAlign.JUSTIFY
                        && !"heading".equals(subType)
                        && !"header".equals(subType)
                        && !isStretchedWordBlock(lines)
                        && firstLineIndentMm > 0;
                double effectiveIndentMm = explicitIndentUsed ? firstLineIndentMm : 0.0;
                String body = buildLayoutBody(region, lines, alignment, effectiveIndentMm);
                // При использовании явного \hspace*{...} в buildLayoutBody держим \parindent=0pt, чтобы не удваивать отступ
                double indentSettingMm = 0.0;

                sb.append(String.format(Locale.ROOT,
                        "    \\node[anchor=north west,inner sep=0pt,text width=%.2fmm,align=%s] at ([xshift=%.2fmm,yshift=-%.2fmm]current page.north west) {%n"
                                + "      {\\setlength{\\parindent}{%.2fmm}\\fontsize{%.1fpt}{%.1fpt}\\selectfont %s%s%s}%%%n"
                                + "    };%n",
                        effectiveW, tikzAlign, effectiveX, yMm, indentSettingMm, fontSizePt, lineHeightPt, trackingCmd, style, body));
            }
        }

        sb.append("  \\end{tikzpicture}%\n");
        sb.append("}%\n");
        sb.append("\\null\\clearpage\n");
        return sb.toString();
    }

    private static String buildLayoutBody(
            PageDocument.Region region,
            List<String> lines,
            LayoutProfile.TextAlign alignment,
            double firstLineIndentMm
    ) {
        if (alignment == LayoutProfile.TextAlign.JUSTIFY) {
            if (isStretchedWordBlock(lines)) {
                StringBuilder body = new StringBuilder();
                for (int i = 0; i < lines.size(); i++) {
                    if (i > 0) body.append("\\\\");
                    body.append(stretchWordToLineWidth(lines.get(i)));
                }
                return body.toString();
            }

            List<List<String>> paragraphs = splitIntoParagraphs(region, lines);
            StringBuilder body = new StringBuilder();
            for (int p = 0; p < paragraphs.size(); p++) {
                List<String> paraLines = paragraphs.get(p);
                if (p > 0) {
                    body.append("\\par\n      ");
                }
                for (int i = 0; i < paraLines.size(); i++) {
                    String line = paraLines.get(i).trim();
                    boolean isFirstLine = (i == 0);
                    boolean isLastLine = (i == paraLines.size() - 1);
                    if (i > 0) {
                        body.append("\\\\\n      ");
                    }

                    String escaped = escapeLatex(line);
                    if (!isLastLine && endsWithHyphen(line)) {
                        // Фиксируем перенос скана, не давая TeX переразбивать слово
                        escaped = escaped + "\\nobreak";
                    }

                    String prefix = (isFirstLine && firstLineIndentMm > 0)
                            ? String.format(Locale.ROOT, "\\hspace*{%.2fmm}", firstLineIndentMm)
                            : "";

                    if (!isLastLine) {
                        if (isFirstLine && firstLineIndentMm > 0) {
                            body.append(String.format(Locale.ROOT,
                                    "\\makebox[\\linewidth][s]{%s\\makebox[\\dimexpr\\linewidth-%.2fmm\\relax][s]{%s}}",
                                    prefix, firstLineIndentMm, escaped));
                        } else {
                            body.append("\\makebox[\\linewidth][s]{").append(escaped).append("}");
                        }
                    } else {
                        body.append(prefix).append(escaped);
                    }
                }
            }
            body.append("\\par");
            return body.toString();
        }

        StringBuilder body = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) body.append("\\\\");
            body.append(escapeLatex(lines.get(i)));
        }
        return body.toString();
    }

    private static boolean isStretchedWordBlock(List<String> lines) {
        if (lines.size() < 2) return false;
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.indexOf(' ') >= 0 || trimmed.codePointCount(0, trimmed.length()) <= 1) {
                return false;
            }
        }
        return true;
    }

    private static List<List<String>> splitIntoParagraphs(PageDocument.Region region, List<String> lines) {
        List<PageDocument.TextLine> textLines = region.getTextLines();
        if (textLines.size() != lines.size() || lines.size() < 2) {
            return List.of(lines);
        }

        List<Rectangle> boxes = new ArrayList<>(textLines.size());
        for (PageDocument.TextLine tl : textLines) {
            boxes.add(tl.getCoords().toBoundingBox());
        }

        double[] lefts = new double[boxes.size()];
        double[] widths = new double[boxes.size()];
        double[] heights = new double[boxes.size()];
        for (int i = 0; i < boxes.size(); i++) {
            Rectangle b = boxes.get(i);
            lefts[i] = b.x;
            widths[i] = b.width;
            heights[i] = Math.max(1, b.height);
        }

        double baseLeft = percentileArr(lefts, 0.25);
        double medianW = percentileArr(widths, 0.75);
        double medianH = percentileArr(heights, 0.50);
        double indentThreshold = Math.max(10.0, medianH * 0.65);

        List<List<String>> paragraphs = new ArrayList<>();
        List<String> current = new ArrayList<>();
        current.add(lines.get(0));

        for (int i = 1; i < lines.size(); i++) {
            double leftDelta = lefts[i] - baseLeft;
            boolean indentedStart = leftDelta >= indentThreshold;
            boolean prevWasShortEnd = widths[i - 1] < medianW * 0.78 && !endsWithHyphen(lines.get(i - 1));
            boolean bigVerticalGap = (boxes.get(i).y - (boxes.get(i - 1).y + boxes.get(i - 1).height)) > medianH * 0.75;

            if (indentedStart || (prevWasShortEnd && bigVerticalGap)) {
                paragraphs.add(current);
                current = new ArrayList<>();
            }
            current.add(lines.get(i));
        }
        if (!current.isEmpty()) {
            paragraphs.add(current);
        }
        return paragraphs;
    }

    private static boolean endsWithHyphen(String s) {
        if (s == null || s.isEmpty()) return false;
        char c = s.charAt(s.length() - 1);
        return c == '-' || c == '\u2010';
    }

    // ------------------------------------------------------------------ BOOK

    private String renderBookPage(PageEntry entry, LayoutProfile profile, Path assetsDir, List<String> warnings) {
        PageDocument doc = entry.doc();
        StringBuilder sb = new StringBuilder();
        sb.append("% page_").append(String.format("%04d", entry.pageNum())).append(".tex (BOOK)\n");

        List<PageDocument.Region> regions = sortedRegions(doc);

        if (regions.isEmpty()) {
            sb.append("\\null\\clearpage\n");
            return sb.toString();
        }

        if (entry.pageNum() == 1 && regions.size() == 1
                && regions.get(0).getRegionType() == PageRegionType.IMAGE) {
            String imgFile = sanitizeAssetFileName(extractImageFile(regions.get(0).getCustomAttributes()));
            if (imgFile != null && Files.isRegularFile(assetsDir.resolve(imgFile))) {
                sb.append("\\thispagestyle{empty}%\n");
                sb.append("\\noindent\\includegraphics[width=\\textwidth,height=\\textheight,keepaspectratio]")
                  .append("{assets/").append(imgFile).append("}%\n");
                sb.append("\\clearpage\n");
                return sb.toString();
            }
        }

        boolean prevWasHeading = true;
        for (PageDocument.Region region : regions) {
            if (region.getRegionType() == PageRegionType.IMAGE) {
                String imgFile = sanitizeAssetFileName(extractImageFile(region.getCustomAttributes()));
                if (imgFile == null || !Files.isRegularFile(assetsDir.resolve(imgFile))) {
                    warnings.add("стр. " + entry.pageNum() + ": не найден ассет " + imgFile);
                    continue;
                }
                Rectangle box = region.getCoords().toBoundingBox();
                int imgW = Math.max(1, doc.getImageWidth());
                double ratio = Math.min(0.95, Math.max(0.20, (double) box.width / imgW));
                sb.append("\\begin{figure}[H]\\centering\n");
                sb.append(String.format(Locale.ROOT,
                        "\\includegraphics[width=%.2f\\linewidth]{assets/%s}%n", ratio, imgFile));
                sb.append("\\end{figure}\n\n");
                prevWasHeading = false;
                continue;
            }

            if (region.getRegionType() != PageRegionType.TEXT) continue;

            List<String> lines = extractLines(region);
            if (lines.isEmpty()) continue;

            String subType = normSubType(region.getSubType());
            String joined = joinLinesForBook(lines);
            Double tracking = resolveTracking(region, profile, subType);
            String trackingCmd = formatTrackingCmd(tracking);

            LayoutProfile.TextAlign patchAlign = RegionAttributes.getAlignment(region.getCustomAttributes());
            LayoutProfile.TextAlign defaultBookAlign = ("heading".equals(subType) || "header".equals(subType))
                    ? LayoutProfile.TextAlign.CENTER
                    : LayoutProfile.TextAlign.JUSTIFY;
            LayoutProfile.TextAlign alignment;
            if (patchAlign != null) {
                alignment = patchAlign;
            } else if (!"footnote".equals(subType) && looksCentered(region, doc, lines)) {
                alignment = LayoutProfile.TextAlign.CENTER;
            } else {
                alignment = resolveAlignment(region, doc, profile, subType, defaultBookAlign);
            }

            LayoutProfile.AlignScope alignScope = resolveAlignScope(
                    region, doc, profile, subType, LayoutProfile.AlignScope.PAGE);

            String alignCmd = switch (alignment) {
                case LEFT -> "\\raggedright ";
                case CENTER -> "\\centering ";
                case RIGHT -> "\\raggedleft ";
                case JUSTIFY -> "";
            };

            StringBuilder inner = new StringBuilder();
            if ("heading".equals(subType)) {
                inner.append("{").append(alignCmd).append(trackingCmd).append("\\bfseries\\large ")
                     .append(escapeLatex(joined)).append("\\par}");
                prevWasHeading = true;
            } else if ("header".equals(subType)) {
                inner.append("{").append(alignCmd).append(trackingCmd).append("\\itshape\\small ")
                     .append(escapeLatex(joined)).append("\\par}");
                prevWasHeading = false;
            } else if ("footnote".equals(subType)) {
                inner.append("{").append(alignCmd).append(trackingCmd).append("\\footnotesize ")
                     .append(escapeLatex(joined)).append("\\par}");
                prevWasHeading = false;
            } else if (alignment != LayoutProfile.TextAlign.JUSTIFY || !trackingCmd.isEmpty()) {
                inner.append("{").append(alignCmd).append(trackingCmd);
                if (prevWasHeading && alignment == LayoutProfile.TextAlign.JUSTIFY) {
                    inner.append("\\noindent ");
                }
                inner.append(escapeLatex(joined)).append("\\par}");
                prevWasHeading = (alignment == LayoutProfile.TextAlign.CENTER);
            } else {
                if (prevWasHeading) inner.append("\\noindent ");
                inner.append(escapeLatex(joined)).append("\\par");
                prevWasHeading = false;
            }

            if (alignScope == LayoutProfile.AlignScope.REGION) {
                LayoutProfile.PageGeometry geom = profile != null ? profile.pageGeometry() : null;
                double trimW = geom != null ? geom.trimWidthMm() : 145.0;
                double pageTextW = pageTextWidthMm(geom);
                Rectangle box = region.getCoords().toBoundingBox();
                int imgW = Math.max(1, doc.getImageWidth());
                double regionW = clamp((double) box.width * trimW / imgW, 10.0, pageTextW);
                sb.append(String.format(Locale.ROOT,
                        "\\noindent\\begin{minipage}[t]{%.2fmm}%s\\end{minipage}\\par\\medskip%n%n",
                        regionW, inner));
            } else {
                sb.append(inner);
                if ("heading".equals(subType) || alignment == LayoutProfile.TextAlign.CENTER) {
                    sb.append("\\medskip\n\n");
                } else if ("header".equals(subType) || "footnote".equals(subType)) {
                    sb.append("\\smallskip\n\n");
                } else {
                    sb.append("\n\n");
                }
            }
        }

        sb.append("\\clearpage\n");
        return sb.toString();
    }

    // ------------------------------------------------------------------ main.tex

    private String renderMainTex(BookConfig config, LayoutProfile profile, List<Integer> pages, LayoutMode mode) {
        LayoutProfile.PageGeometry geom = profile != null ? profile.pageGeometry() : null;
        double trimW = geom != null ? geom.trimWidthMm() : 145.0;
        double trimH = geom != null ? geom.trimHeightMm() : 215.0;
        LayoutProfile.MarginsMm m = geom != null ? geom.marginsMm() : null;
        double top = m != null ? m.top() : 18.0;
        double bottom = m != null ? m.bottom() : 22.0;
        double inner = m != null ? m.inner() : 16.0;
        double outer = m != null ? m.outer() : 20.0;
        boolean twoside = geom == null || geom.mirrorMargins();

        LayoutProfile.TextStyle para = (profile != null && profile.typography() != null
                && profile.typography().styles() != null)
                ? profile.typography().styles().get("paragraph") : null;
        String fontFamily = (para != null && para.fontFamily() != null && !para.fontFamily().isBlank())
                ? para.fontFamily() : "PT Astra Serif";
        double fontSize = (para != null && para.fontSizePt() > 0) ? para.fontSizePt() : 10.5;
        double leading = (para != null && para.lineHeightPt() > 0) ? para.lineHeightPt() : 12.5;
        double parIndent = (profile != null && profile.typography() != null
                && profile.typography().firstLineIndentMm() > 0)
                ? profile.typography().firstLineIndentMm() : 5.0;

        int docClassSize = (int) Math.round(fontSize);
        if (docClassSize != 10 && docClassSize != 11 && docClassSize != 12) docClassSize = 11;

        String lang = (profile != null && profile.typography() != null
                && profile.typography().defaultLanguage() != null)
                ? profile.typography().defaultLanguage() : "ru";
        String polyglossiaLang = switch (lang.toLowerCase(Locale.ROOT)) {
            case "ru", "rus", "russian" -> "russian";
            case "en", "eng", "english" -> "english";
            case "de", "deu", "german" -> "german";
            case "fr", "fra", "french" -> "french";
            default -> "russian";
        };

        String title = (config != null && config.title() != null) ? config.title() : "scan2tex book";

        StringBuilder sb = new StringBuilder();
        sb.append("% !TeX program = lualatex\n");
        sb.append(String.format(Locale.ROOT, "\\documentclass[%dpt,%s]{book}%n",
                docClassSize, twoside ? "twoside" : "oneside"));
        sb.append("\\usepackage{fontspec}\n");
        sb.append("\\usepackage{polyglossia}\n");
        sb.append("\\setdefaultlanguage{").append(polyglossiaLang).append("}\n");
        sb.append("\\usepackage{graphicx}\n");
        sb.append("\\usepackage{microtype}\n");
        if (mode == LayoutMode.LAYOUT) {
            sb.append("\\usepackage{tikz}\n");
            sb.append("\\usepackage{eso-pic}\n");
        } else {
            sb.append("\\usepackage{float}\n");
        }
        sb.append(String.format(Locale.ROOT,
                "\\usepackage[paperwidth=%.1fmm,paperheight=%.1fmm,top=%.1fmm,bottom=%.1fmm,inner=%.1fmm,outer=%.1fmm]{geometry}%n",
                trimW, trimH, top, bottom, inner, outer));
        appendFontSetup(sb, fontFamily);
        sb.append(String.format(Locale.ROOT,
                "\\AtBeginDocument{\\fontsize{%.1fpt}{%.1fpt}\\selectfont}%n", fontSize, leading));
        sb.append(String.format(Locale.ROOT, "\\setlength{\\parindent}{%.1fmm}%n", parIndent));
        sb.append("\\setlength{\\emergencystretch}{3em}\n");
        sb.append("\\tracinglostchars=0\n");
        sb.append("\\title{").append(escapeLatex(title)).append("}\n");
        sb.append("\\begin{document}\n");
        for (int p : pages) {
            sb.append(String.format(Locale.ROOT, "\\input{pages/page_%04d.tex}%n", p));
        }
        sb.append("\\end{document}\n");
        return sb.toString();
    }

    private static void appendFontSetup(StringBuilder sb, String fontFamily) {
        String safe = escapeFontName(fontFamily);
        if ("PT Astra Serif".equals(safe)) {
            sb.append("\\IfFileExists{/usr/share/fonts/paratype-astra/PTAstraSerif-Regular.ttf}{%\n");
            sb.append("  \\setmainfont{PTAstraSerif}[%\n");
            sb.append("    Path = /usr/share/fonts/paratype-astra/,%\n");
            sb.append("    Extension = .ttf,%\n");
            sb.append("    UprightFont = *-Regular,%\n");
            sb.append("    ItalicFont = *-Italic,%\n");
            sb.append("    BoldFont = *-Bold,%\n");
            sb.append("    BoldItalicFont = *-BoldItalic%\n");
            sb.append("  ]%\n");
            sb.append("}{%\n");
            sb.append("  \\IfFontExistsTF{PT Astra Serif}{\\setmainfont{PT Astra Serif}}{%\n");
            sb.append("    \\IfFontExistsTF{Liberation Serif}{\\setmainfont{Liberation Serif}}{\\setmainfont{DejaVu Serif}}%\n");
            sb.append("  }%\n");
            sb.append("}\n");
        } else {
            sb.append("\\IfFontExistsTF{").append(safe).append("}{\\setmainfont{").append(safe).append("}}{%\n");
            sb.append("  \\IfFontExistsTF{Liberation Serif}{\\setmainfont{Liberation Serif}}{\\setmainfont{DejaVu Serif}}%\n");
            sb.append("}\n");
        }
    }

    // ------------------------------------------------------------------ helpers

    private static List<PageDocument.Region> sortedRegions(PageDocument doc) {
        List<PageDocument.Region> regions = new ArrayList<>(doc.getRegions());
        regions.sort(Comparator
                .comparingInt((PageDocument.Region r) -> r.getCoords().toBoundingBox().y)
                .thenComparingInt(r -> r.getCoords().toBoundingBox().x));
        return regions;
    }

    private static boolean looksCentered(PageDocument.Region region, PageDocument doc, List<String> lines) {
        Rectangle box = region.getCoords().toBoundingBox();
        int pageW = Math.max(1, doc.getImageWidth());
        if (box.width <= 0 || lines.size() > 4) return false;
        double left = box.x;
        double right = pageW - (box.x + box.width);
        boolean symmetric = Math.abs(left - right) < pageW * 0.08;
        boolean narrow = box.width < pageW * 0.70;
        int maxLen = lines.stream().mapToInt(String::length).max().orElse(0);
        return symmetric && narrow && maxLen < 60;
    }

    private static String joinLinesForBook(List<String> lines) {
        StringBuilder sb = new StringBuilder();
        for (String raw : lines) {
            String t = raw.trim();
            if (t.isEmpty()) continue;
            if (sb.length() == 0) { sb.append(t); continue; }
            char last = sb.charAt(sb.length() - 1);
            if ((last == '-' || last == '\u2010')
                    && sb.length() > 1 && Character.isLetter(sb.charAt(sb.length() - 2))) {
                sb.setLength(sb.length() - 1);
                sb.append(t);
            } else {
                sb.append(' ').append(t);
            }
        }
        return sb.toString();
    }

    private static List<String> extractLines(PageDocument.Region region) {
        List<String> out = new ArrayList<>();
        for (PageDocument.TextLine line : region.getTextLines()) {
            String text = line.getTextEquiv();
            if (text == null || text.isBlank()) {
                StringBuilder wSb = new StringBuilder();
                for (PageDocument.Word w : line.getWords()) {
                    if (w.getTextEquiv() != null && !w.getTextEquiv().isBlank()) {
                        if (!wSb.isEmpty()) wSb.append(' ');
                        wSb.append(w.getTextEquiv().trim());
                    }
                }
                text = wSb.toString();
            }
            if (!text.isBlank()) out.add(text.trim());
        }
        if (out.isEmpty() && region.getTextEquiv() != null && !region.getTextEquiv().isBlank()) {
            out.add(region.getTextEquiv().trim());
        }
        return out;
    }

    private static String stretchWordToLineWidth(String word) {
        StringBuilder sb = new StringBuilder("\\hbox to \\linewidth{");
        for (int i = 0; i < word.length(); ) {
            int cp = word.codePointAt(i);
            if (i > 0) {
                sb.append("\\hfil ");
            }
            sb.append(escapeLatex(new String(Character.toChars(cp))));
            i += Character.charCount(cp);
        }
        sb.append('}');
        return sb.toString();
    }

    private static String extractImageFile(String customAttributes) {
        return RegionAttributes.parse(customAttributes).get(RegionAttributes.KEY_IMAGE_FILE);
    }

    private static Double resolveTracking(PageDocument.Region region, LayoutProfile profile, String subType) {
        Double fromPatch = RegionAttributes.getTracking(region.getCustomAttributes());
        if (fromPatch != null) return fromPatch;
        LayoutProfile.TextStyle style = resolveTextStyle(profile, subType);
        if (style != null && style.tracking() != null) return style.tracking();
        if (profile != null && profile.typography() != null && profile.typography().tracking() != null) {
            return profile.typography().tracking();
        }
        return 0.0;
    }

    private static LayoutProfile.TextAlign resolveAlignment(
            PageDocument.Region region,
            PageDocument doc,
            LayoutProfile profile,
            String subType,
            LayoutProfile.TextAlign fallback
    ) {
        LayoutProfile.TextAlign fromPatch = RegionAttributes.getAlignment(region.getCustomAttributes());
        if (fromPatch != null) return fromPatch;
        LayoutProfile.TextStyle style = resolveTextStyle(profile, subType);
        if (style != null && style.alignment() != null) return style.alignment();
        if (profile != null && profile.typography() != null && profile.typography().alignment() != null) {
            return profile.typography().alignment();
        }
        LayoutAlignmentDetector.DetectedStyle detected = LayoutAlignmentDetector.detect(region, doc);
        if (detected != null && detected.alignment() != null) return detected.alignment();
        return fallback;
    }

    private static LayoutProfile.AlignScope resolveAlignScope(
            PageDocument.Region region,
            PageDocument doc,
            LayoutProfile profile,
            String subType,
            LayoutProfile.AlignScope fallback
    ) {
        LayoutProfile.AlignScope fromPatch = RegionAttributes.getAlignScope(region.getCustomAttributes());
        if (fromPatch != null) return fromPatch;
        LayoutProfile.TextStyle style = resolveTextStyle(profile, subType);
        if (style != null && style.alignScope() != null) return style.alignScope();
        if (profile != null && profile.typography() != null && profile.typography().alignScope() != null) {
            return profile.typography().alignScope();
        }
        LayoutAlignmentDetector.DetectedStyle detected = LayoutAlignmentDetector.detect(region, doc);
        if (detected != null && detected.alignScope() != null) return detected.alignScope();
        return fallback;
    }

    private static LayoutProfile.TextStyle resolveTextStyle(LayoutProfile profile, String subType) {
        if (profile == null || profile.typography() == null || profile.typography().styles() == null) {
            return null;
        }
        String key = (subType == null || subType.isBlank()) ? "paragraph" : subType;
        LayoutProfile.TextStyle style = profile.typography().styles().get(key);
        return style != null ? style : profile.typography().styles().get("paragraph");
    }

    private static String formatTrackingCmd(Double tracking) {
        if (tracking == null || Math.abs(tracking) <= 0.01) {
            return "";
        }
        return String.format(Locale.ROOT, "\\addfontfeature{LetterSpace=%.2f} ", tracking / 10.0);
    }

    private static double pageLeftMarginMm(LayoutProfile.PageGeometry geom, int pageNum) {
        if (geom == null || geom.marginsMm() == null) return 16.0;
        if (geom.mirrorMargins() && pageNum % 2 == 0) {
            return geom.marginsMm().outer();
        }
        return geom.marginsMm().inner();
    }

    private static double pageTextWidthMm(LayoutProfile.PageGeometry geom) {
        double trimW = geom != null ? geom.trimWidthMm() : 145.0;
        double inner = (geom != null && geom.marginsMm() != null) ? geom.marginsMm().inner() : 16.0;
        double outer = (geom != null && geom.marginsMm() != null) ? geom.marginsMm().outer() : 20.0;
        return Math.max(10.0, trimW - inner - outer);
    }

    private static double percentileArr(double[] values, double p) {
        double[] copy = Arrays.copyOf(values, values.length);
        Arrays.sort(copy);
        if (copy.length == 1) return copy[0];
        double idx = p * (copy.length - 1);
        int lo = (int) Math.floor(idx);
        int hi = Math.min(copy.length - 1, lo + 1);
        double frac = idx - lo;
        return copy[lo] * (1.0 - frac) + copy[hi] * frac;
    }

    private static String sanitizeAssetFileName(String raw) {
        if (raw == null || raw.isBlank()) return null;
        Path p = Path.of(raw.replace('\\', '/'));
        String name = p.getFileName().toString().replace("\\_", "_");
        return name.isBlank() ? null : name;
    }

    private static String normSubType(String subType) {
        return subType == null ? "" : subType.trim().toLowerCase(Locale.ROOT);
    }

    private static String escapeFontName(String name) {
        return name == null ? "" : name.replace("{", "").replace("}", "").replace("\\", "");
    }

    private static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static String escapeLatex(String text) {
        if (text == null) return "";
        StringBuilder sb = new StringBuilder(text.length() + 16);
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '\\' -> sb.append("\\textbackslash{}");
                case '{' -> sb.append("\\{");
                case '}' -> sb.append("\\}");
                case '$' -> sb.append("\\$");
                case '&' -> sb.append("\\&");
                case '%' -> sb.append("\\%");
                case '#' -> sb.append("\\#");
                case '_' -> sb.append("\\_");
                case '~' -> sb.append("\\textasciitilde{}");
                case '^' -> sb.append("\\textasciicircum{}");
                case '\u00AD' -> { /* soft hyphen — drop */ }
                case '\u00A0' -> sb.append('~');
                default -> sb.append(c);
            }
        }
        return sb.toString();
    }
}
