package org.scan2tex.util;

import java.awt.Rectangle;
import org.scan2tex.config.LayoutProfile;

public final class GeometryUtils {

    private static final double MM_PER_INCH = 25.4;
    private static final double PT_PER_INCH = 72.0;

    private GeometryUtils() {}

    public static double pxToMm(double px, int dpi) {
        return (px * MM_PER_INCH) / dpi;
    }

    public static int mmToPx(double mm, int dpi) {
        return (int) Math.round((mm * dpi) / MM_PER_INCH);
    }

    public static double ptToMm(double pt) {
        return (pt * MM_PER_INCH) / PT_PER_INCH;
    }

    public static double mmToPt(double mm) {
        return (mm * PT_PER_INCH) / MM_PER_INCH;
    }

    /**
     * Определяет, является ли страница правой (recto / нечётной в книжном блоке).
     * pageNumber начинается с 1.
     */
    public static boolean isRectoPage(int pageNumber, LayoutProfile.PageGeometry geom) {
        boolean isOdd = (pageNumber % 2) != 0;
        return geom.firstPageRecto() ? isOdd : !isOdd;
    }

    /**
     * Возвращает эталонный прямоугольник полосы набора (Type Area) в миллиметрах
     * для конкретной страницы с учётом зеркальных полей (inner / outer).
     */
    public static RectangleMm getTypeAreaMm(int pageNumber, LayoutProfile.PageGeometry geom) {
        LayoutProfile.MarginsMm m = geom.marginsMm();
        double leftMargin;
        double rightMargin;

        if (!geom.mirrorMargins()) {
            leftMargin = m.inner();
            rightMargin = m.outer();
        } else if (isRectoPage(pageNumber, geom)) {
            // Правая страница (recto): корешок слева (inner), обрез справа (outer)
            leftMargin = m.inner();
            rightMargin = m.outer();
        } else {
            // Левая страница (verso): обрез слева (outer), корешок справа (inner)
            leftMargin = m.outer();
            rightMargin = m.inner();
        }

        double width = Math.max(0.0, geom.trimWidthMm() - leftMargin - rightMargin);
        double height = Math.max(0.0, geom.trimHeightMm() - m.top() - m.bottom());
        return new RectangleMm(leftMargin, m.top(), width, height);
    }

    public static RectangleMm pxBoxToMmBox(Rectangle pxBox, int dpi) {
        return new RectangleMm(
                pxToMm(pxBox.x, dpi),
                pxToMm(pxBox.y, dpi),
                pxToMm(pxBox.width, dpi),
                pxToMm(pxBox.height, dpi)
        );
    }

    public static Rectangle mmBoxToPxBox(RectangleMm mmBox, int dpi) {
        return new Rectangle(
                mmToPx(mmBox.x(), dpi),
                mmToPx(mmBox.y(), dpi),
                mmToPx(mmBox.width(), dpi),
                mmToPx(mmBox.height(), dpi)
        );
    }

    public record RectangleMm(double x, double y, double width, double height) {
        public double right() { return x + width; }
        public double bottom() { return y + height; }
        public double centerX() { return x + width / 2.0; }
        public double centerY() { return y + height / 2.0; }
    }
}
