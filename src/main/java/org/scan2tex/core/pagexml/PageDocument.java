package org.scan2tex.core.pagexml;

import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.List;

public class PageDocument {

    public static final String NAMESPACE = "http://primaresearch.org";

    private String creator = "scan2tex";
    private String imageFilename;
    private int imageWidth;
    private int imageHeight;
    private final List<Region> regions = new ArrayList<>();

    public String getCreator() { return creator; }
    public void setCreator(String creator) { this.creator = creator; }

    public String getImageFilename() { return imageFilename; }
    public void setImageFilename(String imageFilename) { this.imageFilename = imageFilename; }

    public int getImageWidth() { return imageWidth; }
    public void setImageWidth(int imageWidth) { this.imageWidth = imageWidth; }

    public int getImageHeight() { return imageHeight; }
    public void setImageHeight(int imageHeight) { this.imageHeight = imageHeight; }

    public List<Region> getRegions() { return regions; }

    public record Point(int x, int y) {}

    public static class Coords {
        private final List<Point> points = new ArrayList<>();

        public List<Point> getPoints() { return points; }

        public static Coords fromBoundingBox(int x, int y, int width, int height) {
            Coords c = new Coords();
            c.points.add(new Point(x, y));
            c.points.add(new Point(x + width, y));
            c.points.add(new Point(x + width, y + height));
            c.points.add(new Point(x, y + height));
            return c;
        }

        public Rectangle toBoundingBox() {
            if (points.isEmpty()) {
                return new Rectangle(0, 0, 0, 0);
            }
            int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE;
            int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE;
            for (Point p : points) {
                minX = Math.min(minX, p.x());
                minY = Math.min(minY, p.y());
                maxX = Math.max(maxX, p.x());
                maxY = Math.max(maxY, p.y());
            }
            return new Rectangle(minX, minY, Math.max(0, maxX - minX), Math.max(0, maxY - minY));
        }

        public String toPointsString() {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < points.size(); i++) {
                if (i > 0) sb.append(' ');
                Point p = points.get(i);
                sb.append(p.x()).append(',').append(p.y());
            }
            return sb.toString();
        }

        public static Coords parsePointsString(String raw) {
            Coords c = new Coords();
            if (raw == null || raw.isBlank()) return c;
            for (String pair : raw.trim().split("\\s+")) {
                String[] xy = pair.split(",");
                if (xy.length == 2) {
                    c.points.add(new Point(Integer.parseInt(xy[0]), Integer.parseInt(xy[1])));
                }
            }
            return c;
        }
    }

    public static class Region {
        private String id;
        private PageRegionType regionType = PageRegionType.TEXT;
        private String subType; // heading, paragraph, header, footer, page-number, footnote, caption
        private String customAttributes; // например: fontFamily=PT Astra Serif;fontSize=10.5
        private Coords coords = new Coords();
        private final List<TextLine> textLines = new ArrayList<>();
        private String textEquiv;

        public String getId() { return id; }
        public void setId(String id) { this.id = id; }

        public PageRegionType getRegionType() { return regionType; }
        public void setRegionType(PageRegionType regionType) { this.regionType = regionType; }

        public String getSubType() { return subType; }
        public void setSubType(String subType) { this.subType = subType; }

        public String getCustomAttributes() { return customAttributes; }
        public void setCustomAttributes(String customAttributes) { this.customAttributes = customAttributes; }

        public Coords getCoords() { return coords; }
        public void setCoords(Coords coords) { this.coords = coords; }

        public List<TextLine> getTextLines() { return textLines; }

        public String getTextEquiv() { return textEquiv; }
        public void setTextEquiv(String textEquiv) { this.textEquiv = textEquiv; }
    }

    public static class TextLine {
        private String id;
        private Coords coords = new Coords();
        private Coords baseline = new Coords();
        private final List<Word> words = new ArrayList<>();
        private String textEquiv;

        public String getId() { return id; }
        public void setId(String id) { this.id = id; }

        public Coords getCoords() { return coords; }
        public void setCoords(Coords coords) { this.coords = coords; }

        public Coords getBaseline() { return baseline; }
        public void setBaseline(Coords baseline) { this.baseline = baseline; }

        public List<Word> getWords() { return words; }

        public String getTextEquiv() { return textEquiv; }
        public void setTextEquiv(String textEquiv) { this.textEquiv = textEquiv; }
    }

    public static class Word {
        private String id;
        private Coords coords = new Coords();
        private final List<Glyph> glyphs = new ArrayList<>();
        private String textEquiv;
        private Double confidence;

        public String getId() { return id; }
        public void setId(String id) { this.id = id; }

        public Coords getCoords() { return coords; }
        public void setCoords(Coords coords) { this.coords = coords; }

        public List<Glyph> getGlyphs() { return glyphs; }

        public String getTextEquiv() { return textEquiv; }
        public void setTextEquiv(String textEquiv) { this.textEquiv = textEquiv; }

        public Double getConfidence() { return confidence; }
        public void setConfidence(Double confidence) { this.confidence = confidence; }
    }

    public static class Glyph {
        private String id;
        private Coords coords = new Coords();
        private String textEquiv;
        private Double confidence;

        public String getId() { return id; }
        public void setId(String id) { this.id = id; }

        public Coords getCoords() { return coords; }
        public void setCoords(Coords coords) { this.coords = coords; }

        public String getTextEquiv() { return textEquiv; }
        public void setTextEquiv(String textEquiv) { this.textEquiv = textEquiv; }

        public Double getConfidence() { return confidence; }
        public void setConfidence(Double confidence) { this.confidence = confidence; }
    }
}
