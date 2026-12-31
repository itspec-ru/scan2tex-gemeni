package org.scan2tex.core.ocr;

import org.scan2tex.config.LayoutProfile;
import org.scan2tex.core.pagexml.PageDocument;
import org.scan2tex.core.pagexml.PageRegionType;
import org.scan2tex.core.pagexml.RegionAttributes;

import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Автоматически определяет стиль выравнивания текста ({@link LayoutProfile.TextAlign})
 * и область выравнивания ({@link LayoutProfile.AlignScope}) по геометрии строк
 * и регионов на отсканированной странице.
 */
public final class LayoutAlignmentDetector {

    public record DetectedStyle(
            LayoutProfile.TextAlign alignment,
            LayoutProfile.AlignScope alignScope
    ) {}

    private LayoutAlignmentDetector() {}

    /**
     * Анализирует все текстовые регионы документа и записывает определённые
     * {@code alignment} и {@code alignScope} в {@code customAttributes},
     * не перезаписывая уже заданные атрибуты.
     */
    public static void detectAndApply(PageDocument doc) {
        if (doc == null || doc.getRegions().isEmpty()) {
            return;
        }
        double pageTextWidth = estimatePageTextWidth(doc);
        for (PageDocument.Region region : doc.getRegions()) {
            if (region.getRegionType() != PageRegionType.TEXT) {
                continue;
            }
            DetectedStyle detected = detect(region, doc, pageTextWidth);
            if (detected == null) {
                continue;
            }
            String existing = region.getCustomAttributes();
            Map<String, String> updates = new LinkedHashMap<>();
            if (detected.alignment() != null && RegionAttributes.getAlignment(existing) == null) {
                updates.put(RegionAttributes.KEY_ALIGNMENT, detected.alignment().toValue());
            }
            if (detected.alignScope() != null && RegionAttributes.getAlignScope(existing) == null) {
                updates.put(RegionAttributes.KEY_ALIGN_SCOPE, detected.alignScope().toValue());
            }
            if (!updates.isEmpty()) {
                region.setCustomAttributes(RegionAttributes.merge(existing, updates));
            }
        }
    }

    /**
     * Определяет стиль и область выравнивания для одного региона.
     * Возвращает {@code null}, если данных недостаточно для надёжного определения.
     */
    public static DetectedStyle detect(PageDocument.Region region, PageDocument doc) {
        if (region == null || doc == null || region.getRegionType() != PageRegionType.TEXT) {
            return null;
        }
        return detect(region, doc, estimatePageTextWidth(doc));
    }

    private static DetectedStyle detect(PageDocument.Region region, PageDocument doc, double pageTextWidth) {
        Rectangle regionBox = region.getCoords().toBoundingBox();
        if (regionBox.width <= 0 || regionBox.height <= 0) {
            return null;
        }

        List<Rectangle> lineBoxes = new ArrayList<>();
        for (PageDocument.TextLine line : region.getTextLines()) {
            Rectangle lb = line.getCoords().toBoundingBox();
            if (lb.width > 0 && lb.height > 0) {
                lineBoxes.add(lb);
            }
        }

        int pageW = Math.max(1, doc.getImageWidth());
        if (lineBoxes.size() <= 1) {
            return detectSingleLine(regionBox, pageW, pageTextWidth);
        }

        double medianH = medianHeight(lineBoxes);
        double tol = Math.max(8.0, medianH * 0.45);

        int n = lineBoxes.size();
        double[] lefts = new double[n];
        double[] rights = new double[n];
        double[] centers = new double[n];
        double[] widths = new double[n];

        double minLeft = Double.MAX_VALUE;
        double maxLeft = -Double.MAX_VALUE;
        double minRight = Double.MAX_VALUE;
        double maxRight = -Double.MAX_VALUE;
        double minCenter = Double.MAX_VALUE;
        double maxCenter = -Double.MAX_VALUE;
        double minWidth = Double.MAX_VALUE;
        double maxWidth = -Double.MAX_VALUE;

        for (int i = 0; i < n; i++) {
            Rectangle lb = lineBoxes.get(i);
            double left = lb.x;
            double right = lb.x + lb.width;
            double center = lb.x + lb.width / 2.0;

            lefts[i] = left;
            rights[i] = right;
            centers[i] = center;
            widths[i] = lb.width;

            minLeft = Math.min(minLeft, left);
            maxLeft = Math.max(maxLeft, left);
            minRight = Math.min(minRight, right);
            maxRight = Math.max(maxRight, right);
            minCenter = Math.min(minCenter, center);
            maxCenter = Math.max(maxCenter, center);
            minWidth = Math.min(minWidth, lb.width);
            maxWidth = Math.max(maxWidth, lb.width);
        }

        double leftSpread = maxLeft - minLeft;
        double rightSpread = maxRight - minRight;
        double centerSpread = maxCenter - minCenter;
        double widthSpread = maxWidth - minWidth;

        // Проверка красной строки для одиночного абзаца
        boolean hasFirstLineIndent = false;
        if (n >= 3) {
            double bodyMinLeft = Double.MAX_VALUE;
            double bodyMaxLeft = -Double.MAX_VALUE;
            for (int i = 1; i < n; i++) {
                double l = lineBoxes.get(i).x;
                bodyMinLeft = Math.min(bodyMinLeft, l);
                bodyMaxLeft = Math.max(bodyMaxLeft, l);
            }
            double firstIndent = lineBoxes.get(0).x - bodyMinLeft;
            if ((bodyMaxLeft - bodyMinLeft) <= tol
                    && firstIndent > tol
                    && firstIndent <= medianH * 4.5) {
                hasFirstLineIndent = true;
            }
        }

        // Устойчивая к многоабзацным блокам оценка левого края (с красными строками)
        double leftQ25 = percentileArr(lefts, 0.25);
        int nearLeftCount = 0;
        int indentedLeftCount = 0;
        for (double left : lefts) {
            double shift = left - leftQ25;
            if (Math.abs(shift) <= tol) {
                nearLeftCount++;
            } else if (shift > tol && shift <= medianH * 5.0) {
                indentedLeftCount++;
            }
        }
        boolean multiParaLeftAligned = (nearLeftCount + indentedLeftCount) >= Math.ceil(n * 0.80)
                && (maxLeft - leftQ25) <= medianH * 5.5;
        boolean leftAligned = (leftSpread <= tol) || hasFirstLineIndent || multiParaLeftAligned;

        // Разброс правых границ для строк 0..n-2 (без последней строки)
        double bodyMinRight = Double.MAX_VALUE;
        double bodyMaxRight = -Double.MAX_VALUE;
        for (int i = 0; i < n - 1; i++) {
            double r = lineBoxes.get(i).x + lineBoxes.get(i).width;
            bodyMinRight = Math.min(bodyMinRight, r);
            bodyMaxRight = Math.max(bodyMaxRight, r);
        }
        double bodyRightSpread = bodyMaxRight - bodyMinRight;

        // Устойчивая к коротким концовкам абзацев оценка правого края (JUSTIFY)
        double rightQ85 = percentileArr(rights, 0.85);
        int nearRightCount = 0;
        for (double right : rights) {
            if (right >= rightQ85 - tol) {
                nearRightCount++;
            }
        }
        boolean rightEdgeJustified = n >= 4
                && nearRightCount >= Math.ceil(n * 0.55)
                && (maxRight - rightQ85) <= tol * 2.5;

        boolean allRightAligned = rightSpread <= tol;
        boolean bodyRightAligned = (n >= 3 && bodyRightSpread <= tol)
                || (n == 2 && allRightAligned)
                || rightEdgeJustified;

        // Проверка выравнивания по правому краю (эпиграфы, подписи):
        // правый край плотный по большинству строк, левый край заметно рваный
        double rightQ50 = percentileArr(rights, 0.50);
        double rightQ75 = percentileArr(rights, 0.75);
        boolean rightClustered = (maxRight - rightQ50) <= tol * 1.5
                && (rightQ75 - minRight) > tol * 1.5;

        LayoutProfile.TextAlign alignment;
        if (leftAligned && (allRightAligned || bodyRightAligned)) {
            alignment = LayoutProfile.TextAlign.JUSTIFY;
        } else if ((allRightAligned && leftSpread > tol && !hasFirstLineIndent)
                || (rightClustered && !multiParaLeftAligned && !hasFirstLineIndent)) {
            alignment = LayoutProfile.TextAlign.RIGHT;
        } else if (centerSpread <= tol && widthSpread > tol) {
            alignment = LayoutProfile.TextAlign.CENTER;
        } else if (leftAligned) {
            alignment = LayoutProfile.TextAlign.LEFT;
        } else {
            return null;
        }

        LayoutProfile.AlignScope scope = resolveScope(alignment, regionBox, pageW, pageTextWidth);
        return new DetectedStyle(alignment, scope);
    }

    private static DetectedStyle detectSingleLine(Rectangle regionBox, int pageW, double pageTextWidth) {
        double leftMargin = regionBox.x;
        double rightMargin = pageW - (regionBox.x + regionBox.width);
        boolean symmetric = Math.abs(leftMargin - rightMargin) < pageW * 0.08;
        boolean narrow = regionBox.width < pageW * 0.70;
        if (symmetric && narrow) {
            return new DetectedStyle(LayoutProfile.TextAlign.CENTER, LayoutProfile.AlignScope.PAGE);
        }
        if (regionBox.width < pageTextWidth * 0.65 && regionBox.x > pageW * 0.45 && rightMargin < pageW * 0.20) {
            return new DetectedStyle(LayoutProfile.TextAlign.RIGHT, LayoutProfile.AlignScope.PAGE);
        }
        return null;
    }

    private static LayoutProfile.AlignScope resolveScope(
            LayoutProfile.TextAlign alignment,
            Rectangle regionBox,
            int pageW,
            double pageTextWidth
    ) {
        if (alignment == LayoutProfile.TextAlign.CENTER) {
            double leftMargin = regionBox.x;
            double rightMargin = pageW - (regionBox.x + regionBox.width);
            if (Math.abs(leftMargin - rightMargin) < pageW * 0.08) {
                return LayoutProfile.AlignScope.PAGE;
            }
            return LayoutProfile.AlignScope.REGION;
        }
        if (regionBox.width >= pageTextWidth * 0.85) {
            return LayoutProfile.AlignScope.PAGE;
        }
        return LayoutProfile.AlignScope.REGION;
    }

    private static double estimatePageTextWidth(PageDocument doc) {
        int pageW = Math.max(1, doc.getImageWidth());
        double maxWide = 0.0;
        for (PageDocument.Region r : doc.getRegions()) {
            if (r.getRegionType() != PageRegionType.TEXT) continue;
            Rectangle box = r.getCoords().toBoundingBox();
            if (box.width >= pageW * 0.45 && box.width > maxWide) {
                maxWide = box.width;
            }
        }
        return maxWide > 0 ? maxWide : pageW * 0.72;
    }

    private static double medianHeight(List<Rectangle> boxes) {
        double[] heights = new double[boxes.size()];
        for (int i = 0; i < boxes.size(); i++) {
            heights[i] = boxes.get(i).height;
        }
        Arrays.sort(heights);
        return heights[heights.length / 2];
    }

    private static double percentileArr(double[] values, double p) {
        double[] copy = Arrays.copyOf(values, values.length);
        Arrays.sort(copy);
        if (copy.length == 1) {
            return copy[0];
        }
        double idx = p * (copy.length - 1);
        int lo = (int) Math.floor(idx);
        int hi = Math.min(copy.length - 1, lo + 1);
        double frac = idx - lo;
        return copy[lo] * (1.0 - frac) + copy[hi] * frac;
    }
}
