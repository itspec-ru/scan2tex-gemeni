package org.scan2tex.core.pagexml;

public enum PageRegionType {
    TEXT("TextRegion"),
    IMAGE("ImageRegion"),
    MATH("MathRegion"),
    TABLE("TableRegion"),
    SEPARATOR("SeparatorRegion"),
    UNKNOWN("UnknownRegion");

    private final String xmlTag;

    PageRegionType(String xmlTag) {
        this.xmlTag = xmlTag;
    }

    public String xmlTag() {
        return xmlTag;
    }

    public static PageRegionType fromXmlTag(String tag) {
        for (PageRegionType type : values()) {
            if (type.xmlTag.equals(tag)) {
                return type;
            }
        }
        return UNKNOWN;
    }
}
