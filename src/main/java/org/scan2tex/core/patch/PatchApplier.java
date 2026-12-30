package org.scan2tex.core.patch;

import org.apache.commons.text.similarity.LevenshteinDistance;
import org.scan2tex.config.LayoutProfile;
import org.scan2tex.config.PatchFile;
import org.scan2tex.core.pagexml.PageDocument;
import org.scan2tex.core.pagexml.RegionAttributes;
import org.scan2tex.util.GeometryUtils;

import java.awt.Rectangle;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

public final class PatchApplier {

    private static final LevenshteinDistance LEVENSHTEIN = LevenshteinDistance.getDefaultInstance();

    public record PatchStats(int rulesEvaluated, int rulesApplied, int linesModified) {}

    public PatchStats apply(
            int pageNum,
            PageDocument doc,
            LayoutProfile profile,
            PatchFile patchFile
    ) {
        if (patchFile == null || patchFile.rules() == null || patchFile.rules().isEmpty()) {
            return new PatchStats(0, 0, 0);
        }

        int dpi = (profile != null && profile.dpiReference() > 0) ? profile.dpiReference() : 300;
        int evaluated = 0;
        int applied = 0;
        int linesModified = 0;

        for (PatchFile.PatchRule rule : patchFile.rules()) {
            if (rule == null || !rule.enabled() || (rule.page() > 0 && rule.page() != pageNum)) {
                continue;
            }
            evaluated++;
            boolean ruleMatchedAny = false;

            for (PageDocument.Region region : doc.getRegions()) {
                if (!matchesRegionType(region, rule.regionType())) {
                    continue;
                }
                if (!matchesBoxMm(region.getCoords().toBoundingBox(), rule.boundingBoxMm(), dpi)) {
                    continue;
                }

                boolean hasStyleUpdates = rule.tracking() != null
                        || rule.alignment() != null
                        || rule.alignScope() != null;
                boolean regionMatched = false;

                if (rule.replacement() != null) {
                    if (!region.getTextLines().isEmpty()) {
                        for (PageDocument.TextLine line : region.getTextLines()) {
                            String current = line.getTextEquiv();
                            if (matchesCondition(current, rule.match())) {
                                line.setTextEquiv(applyReplacement(current, rule));
                                line.getWords().clear();
                                linesModified++;
                                regionMatched = true;
                                ruleMatchedAny = true;
                            }
                        }
                    } else if (matchesCondition(region.getTextEquiv(), rule.match())) {
                        region.setTextEquiv(applyReplacement(region.getTextEquiv(), rule));
                        regionMatched = true;
                        ruleMatchedAny = true;
                    }
                } else if (hasStyleUpdates) {
                    regionMatched = matchesRegionTextOrUnconditional(region, rule.match());
                    if (regionMatched) {
                        ruleMatchedAny = true;
                    }
                }

                if (regionMatched && hasStyleUpdates) {
                    applyStyleOverrides(region, rule);
                }
            }

            if (ruleMatchedAny) {
                applied++;
            }
        }

        return new PatchStats(evaluated, applied, linesModified);
    }

    private static boolean matchesRegionType(PageDocument.Region region, String expectedType) {
        if (expectedType == null || expectedType.isBlank() || "*".equals(expectedType.trim())) {
            return true;
        }
        String normalized = expectedType.trim().toUpperCase(Locale.ROOT);
        if (region.getRegionType().name().equals(normalized)) {
            return true;
        }
        if (region.getRegionType().xmlTag().equalsIgnoreCase(expectedType.trim())) {
            return true;
        }
        return region.getSubType() != null && region.getSubType().equalsIgnoreCase(expectedType.trim());
    }

    private static boolean matchesBoxMm(Rectangle pxBox, PatchFile.BoundingBoxMm targetMm, int dpi) {
        if (targetMm == null) return true;
        GeometryUtils.RectangleMm actual = GeometryUtils.pxBoxToMmBox(pxBox, dpi);
        double tol = Math.max(0.0, targetMm.toleranceMm());
        boolean exact = Math.abs(actual.x() - targetMm.x()) <= tol
                && Math.abs(actual.y() - targetMm.y()) <= tol
                && Math.abs(actual.width() - targetMm.width()) <= tol
                && Math.abs(actual.height() - targetMm.height()) <= tol;
        if (exact) return true;

        // fallback: IoU >= 0.5
        double ix1 = Math.max(actual.x(), targetMm.x());
        double iy1 = Math.max(actual.y(), targetMm.y());
        double ix2 = Math.min(actual.x() + actual.width(), targetMm.x() + targetMm.width());
        double iy2 = Math.min(actual.y() + actual.height(), targetMm.y() + targetMm.height());
        if (ix2 <= ix1 || iy2 <= iy1) return false;
        double inter = (ix2 - ix1) * (iy2 - iy1);
        double union = actual.width() * actual.height()
                + targetMm.width() * targetMm.height() - inter;
        return union > 0 && inter / union >= 0.5;
    }

    private static String applyReplacement(String current, PatchFile.PatchRule rule) {
        PatchFile.MatchCondition match = rule.match();
        if (match == null || current == null) {
            return rule.replacement();
        }
        PatchFile.MatchMode mode = match.mode() == null ? PatchFile.MatchMode.EXACT : match.mode();
        String expected = match.expectedOcrText();
        if (mode == PatchFile.MatchMode.CONTAINS && expected != null && !expected.isEmpty()) {
            if (current.contains(expected)) {
                return current.replace(expected, rule.replacement());
            }
            String normExpected = normalize(expected);
            if (!normExpected.isEmpty() && current.contains(normExpected)) {
                return current.replace(normExpected, rule.replacement());
            }
        } else if (mode == PatchFile.MatchMode.REGEX && expected != null && !expected.isEmpty()) {
            return Pattern.compile(expected, Pattern.DOTALL).matcher(current).replaceAll(rule.replacement());
        }
        return rule.replacement();
    }

    private static String normalize(String s) {
        return s == null ? "" : s.replace('\u00A0', ' ').replaceAll("\\s+", " ").trim();
    }

    private static boolean matchesCondition(String actualText, PatchFile.MatchCondition match) {
        if (match == null) return true;
        String actual = normalize(actualText);
        String expected = normalize(match.expectedOcrText());
        PatchFile.MatchMode mode = match.mode() == null ? PatchFile.MatchMode.EXACT : match.mode();

        boolean matched = switch (mode) {
            case EXACT -> actual.equals(expected);
            case CONTAINS -> !expected.isEmpty() && actual.contains(expected);
            case REGEX -> !expected.isEmpty()
                    && Pattern.compile(expected, Pattern.DOTALL).matcher(actual).find();
        };
        if (matched) return true;
        if (match.maxLevenshteinDistance() > 0 && !expected.isEmpty()) {
            return LEVENSHTEIN.apply(actual, expected) <= match.maxLevenshteinDistance();
        }
        return false;
    }

    private static boolean matchesRegionTextOrUnconditional(PageDocument.Region region, PatchFile.MatchCondition match) {
        if (match == null || match.expectedOcrText() == null || match.expectedOcrText().isBlank()) {
            return true;
        }
        if (!region.getTextLines().isEmpty()) {
            for (PageDocument.TextLine line : region.getTextLines()) {
                if (matchesCondition(line.getTextEquiv(), match)) {
                    return true;
                }
            }
            return false;
        }
        return matchesCondition(region.getTextEquiv(), match);
    }

    private static void applyStyleOverrides(PageDocument.Region region, PatchFile.PatchRule rule) {
        Map<String, String> updates = new LinkedHashMap<>();
        if (rule.tracking() != null) {
            updates.put(RegionAttributes.KEY_TRACKING, Double.toString(rule.tracking()));
        }
        if (rule.alignment() != null) {
            updates.put(RegionAttributes.KEY_ALIGNMENT, rule.alignment().toValue());
        }
        if (rule.alignScope() != null) {
            updates.put(RegionAttributes.KEY_ALIGN_SCOPE, rule.alignScope().toValue());
        }
        if (!updates.isEmpty()) {
            region.setCustomAttributes(RegionAttributes.merge(region.getCustomAttributes(), updates));
        }
    }
}
