package org.scan2tex.core.pagexml;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

public final class PageXmlMapper {

    private PageXmlMapper() {}

    public static void write(PageDocument pageDoc, Path outputPath) throws IOException {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            DocumentBuilder builder = factory.newDocumentBuilder();
            Document doc = builder.newDocument();

            Element root = doc.createElementNS(PageDocument.NAMESPACE, "PcGts");
            doc.appendChild(root);

            Element metadata = doc.createElementNS(PageDocument.NAMESPACE, "Metadata");
            root.appendChild(metadata);

            appendTextElement(doc, metadata, "Creator", pageDoc.getCreator());
            String now = OffsetDateTime.now().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
            appendTextElement(doc, metadata, "Created", now);
            appendTextElement(doc, metadata, "LastChange", now);

            Element pageEl = doc.createElementNS(PageDocument.NAMESPACE, "Page");
            pageEl.setAttribute("imageFilename", pageDoc.getImageFilename() != null ? pageDoc.getImageFilename() : "");
            pageEl.setAttribute("imageWidth", String.valueOf(pageDoc.getImageWidth()));
            pageEl.setAttribute("imageHeight", String.valueOf(pageDoc.getImageHeight()));
            root.appendChild(pageEl);

            for (PageDocument.Region region : pageDoc.getRegions()) {
                Element regEl = doc.createElementNS(PageDocument.NAMESPACE, region.getRegionType().xmlTag());
                regEl.setAttribute("id", region.getId());
                if (region.getSubType() != null && !region.getSubType().isBlank()) {
                    regEl.setAttribute("type", region.getSubType());
                }
                if (region.getCustomAttributes() != null && !region.getCustomAttributes().isBlank()) {
                    regEl.setAttribute("custom", region.getCustomAttributes());
                }
                pageEl.appendChild(regEl);

                appendCoords(doc, regEl, region.getCoords());

                for (PageDocument.TextLine line : region.getTextLines()) {
                    Element lineEl = doc.createElementNS(PageDocument.NAMESPACE, "TextLine");
                    lineEl.setAttribute("id", line.getId());
                    regEl.appendChild(lineEl);

                    appendCoords(doc, lineEl, line.getCoords());
                    if (line.getBaseline() != null && !line.getBaseline().getPoints().isEmpty()) {
                        Element baseEl = doc.createElementNS(PageDocument.NAMESPACE, "Baseline");
                        baseEl.setAttribute("points", line.getBaseline().toPointsString());
                        lineEl.appendChild(baseEl);
                    }

                    for (PageDocument.Word word : line.getWords()) {
                        Element wordEl = doc.createElementNS(PageDocument.NAMESPACE, "Word");
                        wordEl.setAttribute("id", word.getId());
                        lineEl.appendChild(wordEl);

                        appendCoords(doc, wordEl, word.getCoords());
                        for (PageDocument.Glyph glyph : word.getGlyphs()) {
                            Element glyphEl = doc.createElementNS(PageDocument.NAMESPACE, "Glyph");
                            glyphEl.setAttribute("id", glyph.getId());
                            wordEl.appendChild(glyphEl);

                            appendCoords(doc, glyphEl, glyph.getCoords());
                            appendTextEquiv(doc, glyphEl, glyph.getTextEquiv(), glyph.getConfidence());
                        }
                        appendTextEquiv(doc, wordEl, word.getTextEquiv(), word.getConfidence());
                    }

                    appendTextEquiv(doc, lineEl, line.getTextEquiv(), null);
                }

                appendTextEquiv(doc, regEl, region.getTextEquiv(), null);
            }

            Transformer transformer = TransformerFactory.newInstance().newTransformer();
            transformer.setOutputProperty(OutputKeys.INDENT, "yes");
            transformer.setOutputProperty("{http://apache.org}indent-amount", "2");
            transformer.setOutputProperty(OutputKeys.ENCODING, "UTF-8");

            Path normalized = outputPath.toAbsolutePath().normalize();
            if (normalized.getParent() != null) {
                Files.createDirectories(normalized.getParent());
            }
            try (OutputStream out = Files.newOutputStream(normalized)) {
                transformer.transform(new DOMSource(doc), new StreamResult(out));
            }
        } catch (Exception e) {
            throw new IOException("Ошибка записи PAGE XML в " + outputPath, e);
        }
    }

    public static PageDocument read(Path xmlPath) throws IOException {
        try (InputStream in = Files.newInputStream(xmlPath)) {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            Document doc = factory.newDocumentBuilder().parse(in);

            PageDocument pageDoc = new PageDocument();
            NodeList creatorNodes = doc.getElementsByTagNameNS("*", "Creator");
            if (creatorNodes.getLength() > 0) {
                pageDoc.setCreator(creatorNodes.item(0).getTextContent());
            }

            NodeList pageNodes = doc.getElementsByTagNameNS("*", "Page");
            if (pageNodes.getLength() == 0) {
                throw new IOException("В файле отсутствует элемент <Page>: " + xmlPath);
            }
            Element pageEl = (Element) pageNodes.item(0);
            pageDoc.setImageFilename(pageEl.getAttribute("imageFilename"));
            pageDoc.setImageWidth(parseIntSafe(pageEl.getAttribute("imageWidth")));
            pageDoc.setImageHeight(parseIntSafe(pageEl.getAttribute("imageHeight")));

            NodeList children = pageEl.getChildNodes();
            for (int i = 0; i < children.getLength(); i++) {
                Node node = children.item(i);
                if (node instanceof Element regEl) {
                    PageRegionType type = PageRegionType.fromXmlTag(regEl.getLocalName());
                    if (type == PageRegionType.UNKNOWN) continue;

                    PageDocument.Region region = new PageDocument.Region();
                    region.setId(regEl.getAttribute("id"));
                    region.setRegionType(type);
                    if (regEl.hasAttribute("type")) region.setSubType(regEl.getAttribute("type"));
                    if (regEl.hasAttribute("custom")) region.setCustomAttributes(regEl.getAttribute("custom"));
                    region.setCoords(readCoords(regEl));
                    region.setTextEquiv(readDirectTextEquiv(regEl));

                    NodeList regChildren = regEl.getChildNodes();
                    for (int j = 0; j < regChildren.getLength(); j++) {
                        if (regChildren.item(j) instanceof Element lineEl && "TextLine".equals(lineEl.getLocalName())) {
                            region.getTextLines().add(parseTextLine(lineEl));
                        }
                    }
                    pageDoc.getRegions().add(region);
                }
            }
            return pageDoc;
        } catch (Exception e) {
            throw new IOException("Ошибка чтения PAGE XML из " + xmlPath, e);
        }
    }

    private static PageDocument.TextLine parseTextLine(Element lineEl) {
        PageDocument.TextLine line = new PageDocument.TextLine();
        line.setId(lineEl.getAttribute("id"));
        line.setCoords(readCoords(lineEl));
        line.setTextEquiv(readDirectTextEquiv(lineEl));

        NodeList children = lineEl.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            if (children.item(i) instanceof Element child) {
                if ("Baseline".equals(child.getLocalName())) {
                    line.setBaseline(PageDocument.Coords.parsePointsString(child.getAttribute("points")));
                } else if ("Word".equals(child.getLocalName())) {
                    PageDocument.Word word = new PageDocument.Word();
                    word.setId(child.getAttribute("id"));
                    word.setCoords(readCoords(child));
                    word.setTextEquiv(readDirectTextEquiv(child));
                    word.setConfidence(readDirectConfidence(child));

                    NodeList wordChildren = child.getChildNodes();
                    for (int k = 0; k < wordChildren.getLength(); k++) {
                        if (wordChildren.item(k) instanceof Element glyphEl && "Glyph".equals(glyphEl.getLocalName())) {
                            PageDocument.Glyph glyph = new PageDocument.Glyph();
                            glyph.setId(glyphEl.getAttribute("id"));
                            glyph.setCoords(readCoords(glyphEl));
                            glyph.setTextEquiv(readDirectTextEquiv(glyphEl));
                            glyph.setConfidence(readDirectConfidence(glyphEl));
                            word.getGlyphs().add(glyph);
                        }
                    }
                    line.getWords().add(word);
                }
            }
        }
        return line;
    }

    private static PageDocument.Coords readCoords(Element parent) {
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            if (children.item(i) instanceof Element el && "Coords".equals(el.getLocalName())) {
                return PageDocument.Coords.parsePointsString(el.getAttribute("points"));
            }
        }
        return new PageDocument.Coords();
    }

    private static String readDirectTextEquiv(Element parent) {
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            if (children.item(i) instanceof Element el && "TextEquiv".equals(el.getLocalName())) {
                NodeList unicodes = el.getElementsByTagNameNS("*", "Unicode");
                if (unicodes.getLength() > 0) {
                    return unicodes.item(0).getTextContent();
                }
            }
        }
        return null;
    }

    private static Double readDirectConfidence(Element parent) {
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            if (children.item(i) instanceof Element el && "TextEquiv".equals(el.getLocalName())) {
                String conf = el.getAttribute("conf");
                if (conf != null && !conf.isBlank()) {
                    try {
                        return Double.parseDouble(conf.trim());
                    } catch (NumberFormatException ignored) {
                        return null;
                    }
                }
            }
        }
        return null;
    }

    private static void appendCoords(Document doc, Element parent, PageDocument.Coords coords) {
        if (coords == null || coords.getPoints().isEmpty()) return;
        Element coordsEl = doc.createElementNS(PageDocument.NAMESPACE, "Coords");
        coordsEl.setAttribute("points", coords.toPointsString());
        parent.appendChild(coordsEl);
    }

    private static void appendTextEquiv(Document doc, Element parent, String text, Double confidence) {
        if (text == null) return;
        Element teEl = doc.createElementNS(PageDocument.NAMESPACE, "TextEquiv");
        if (confidence != null) {
            teEl.setAttribute("conf", String.format(java.util.Locale.US, "%.4f", confidence));
        }
        Element unicodeEl = doc.createElementNS(PageDocument.NAMESPACE, "Unicode");
        unicodeEl.setTextContent(text);
        teEl.appendChild(unicodeEl);
        parent.appendChild(teEl);
    }

    private static void appendTextElement(Document doc, Element parent, String tag, String text) {
        Element el = doc.createElementNS(PageDocument.NAMESPACE, tag);
        el.setTextContent(text);
        parent.appendChild(el);
    }

    private static int parseIntSafe(String val) {
        if (val == null || val.isBlank()) return 0;
        return Integer.parseInt(val.trim());
    }
}
