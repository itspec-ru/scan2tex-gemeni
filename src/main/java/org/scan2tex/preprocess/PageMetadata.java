package org.scan2tex.preprocess;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

@JsonIgnoreProperties(ignoreUnknown = true)
public record PageMetadata(
        int pageNum,
        String type,
        double skewAngleDeg,
        int imageWidth,
        int imageHeight,
        List<ImageBox> imageRegions,
        List<TextBox> textRegions
) {
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .enable(SerializationFeature.INDENT_OUTPUT);

    public record ImageBox(String file, int x, int y, int width, int height) {}

    public record TextBox(int x, int y, int width, int height) {}

    public static void write(PageMetadata meta, Path path) throws IOException {
        if (path.getParent() != null) {
            Files.createDirectories(path.getParent());
        }
        MAPPER.writeValue(path.toFile(), meta);
    }

    public static PageMetadata read(Path path) throws IOException {
        return MAPPER.readValue(path.toFile(), PageMetadata.class);
    }
}
