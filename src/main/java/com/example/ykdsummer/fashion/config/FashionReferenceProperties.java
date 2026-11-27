package com.example.ykdsummer.fashion.config;

import java.nio.file.Path;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** Public outfit-reference import and query settings. */
@Component
@ConfigurationProperties(prefix = "app.fashion.reference")
public class FashionReferenceProperties {
    private boolean enabled;
    private boolean importEnabled;
    private String annotationFile = "";
    private String imageDirectory = "";
    private String cleanDatasetRoot = "";
    private int importLimit = 3;
    private boolean publishImported;
    private String includedCategories = "TOP,BOTTOM,OUTERWEAR";
    private String cutoutJobFile = "";
    private String cutoutManifestFile = "";
    private String cutoutImageDirectory = "";
    private boolean correctionEnabled;
    private boolean correctionApplyEnabled;
    private String correctionManifestFile = "";
    private String correctionDatasetRoot = "";
    private boolean identityBackfillEnabled;
    private boolean identityBackfillApplyEnabled;

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public boolean isImportEnabled() { return importEnabled; }
    public void setImportEnabled(boolean importEnabled) { this.importEnabled = importEnabled; }
    public String getAnnotationFile() { return annotationFile; }
    public void setAnnotationFile(String value) { annotationFile = safe(value); }
    public String getImageDirectory() { return imageDirectory; }
    public void setImageDirectory(String value) { imageDirectory = safe(value); }
    public String getCleanDatasetRoot() { return cleanDatasetRoot; }
    public void setCleanDatasetRoot(String value) { cleanDatasetRoot = safe(value); }
    public int getImportLimit() { return importLimit; }
    public void setImportLimit(int value) { importLimit = Math.max(1, Math.min(value, 1000)); }
    public boolean isPublishImported() { return publishImported; }
    public void setPublishImported(boolean value) { publishImported = value; }
    public String getIncludedCategories() { return includedCategories; }
    public void setIncludedCategories(String value) { includedCategories = safe(value); }
    public String getCutoutJobFile() { return cutoutJobFile; }
    public void setCutoutJobFile(String value) { cutoutJobFile = safe(value); }
    public String getCutoutManifestFile() { return cutoutManifestFile; }
    public void setCutoutManifestFile(String value) { cutoutManifestFile = safe(value); }
    public String getCutoutImageDirectory() { return cutoutImageDirectory; }
    public void setCutoutImageDirectory(String value) { cutoutImageDirectory = safe(value); }
    public boolean isCorrectionEnabled() { return correctionEnabled; }
    public void setCorrectionEnabled(boolean value) { correctionEnabled = value; }
    public boolean isCorrectionApplyEnabled() { return correctionApplyEnabled; }
    public void setCorrectionApplyEnabled(boolean value) { correctionApplyEnabled = value; }
    public String getCorrectionManifestFile() { return correctionManifestFile; }
    public void setCorrectionManifestFile(String value) { correctionManifestFile = safe(value); }
    public String getCorrectionDatasetRoot() { return correctionDatasetRoot; }
    public void setCorrectionDatasetRoot(String value) { correctionDatasetRoot = safe(value); }
    public boolean isIdentityBackfillEnabled() { return identityBackfillEnabled; }
    public void setIdentityBackfillEnabled(boolean value) { identityBackfillEnabled = value; }
    public boolean isIdentityBackfillApplyEnabled() { return identityBackfillApplyEnabled; }
    public void setIdentityBackfillApplyEnabled(boolean value) { identityBackfillApplyEnabled = value; }

    public FashionReferenceImportOptions importOptions() {
        return new FashionReferenceImportOptions(
                FashionReferenceImportOptions.parseCategories(includedCategories),
                path(cutoutJobFile), path(cutoutManifestFile), path(cutoutImageDirectory));
    }

    private static String safe(String value) { return value == null ? "" : value.replace('\0', ' ').strip(); }
    private static Path path(String value) { return value == null || value.isBlank() ? null : Path.of(value); }
}
