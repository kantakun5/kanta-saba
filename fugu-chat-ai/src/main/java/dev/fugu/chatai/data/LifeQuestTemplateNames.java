package dev.fugu.chatai.data;

import java.util.Map;

/**
 * Catalog display names for Life daily template IDs. IDs without a catalog entry are shown
 * as-is (design section 2.3); the catalog itself is verified against FuguLife sources by L3.
 */
public final class LifeQuestTemplateNames {

    private final Map<String, String> catalog;

    public LifeQuestTemplateNames(Map<String, String> catalog) {
        this.catalog = catalog == null ? Map.of() : Map.copyOf(catalog);
    }

    public static LifeQuestTemplateNames productionCatalog() {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    /** Catalog name when known, otherwise the template ID unchanged. */
    public String displayName(String templateId) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    public boolean contains(String templateId) {
        return templateId != null && catalog.containsKey(templateId);
    }

    public Map<String, String> catalog() {
        return catalog;
    }
}
