/*
 * SPDX-FileCopyrightText: 2024-2026 Medulla / Natsu, http://www.medulla-tech.io
 * SPDX-License-Identifier: GPL-3.0-or-later
*/

package com.hmdm.launcher.json;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

@JsonIgnoreProperties(ignoreUnknown = true)
public class PhotosConfig {
    private boolean transferPhotos;
    private String imagePaths;
    private String excludePaths;
    private boolean includeStandardPaths;
    private String nonImageExtensions;
    private boolean imageLocation;
    private String disableLocationWarning;
    // Server stores a string condition; any non-blank value means "delete after upload"
    private String deleteImagesOnDevices;
    private int removeOldFiles;

    public boolean isTransferPhotos() { return transferPhotos; }
    public void setTransferPhotos(boolean transferPhotos) { this.transferPhotos = transferPhotos; }

    public String getImagePaths() { return imagePaths; }
    public void setImagePaths(String imagePaths) { this.imagePaths = imagePaths; }

    public String getExcludePaths() { return excludePaths; }
    public void setExcludePaths(String excludePaths) { this.excludePaths = excludePaths; }

    public boolean isIncludeStandardPaths() { return includeStandardPaths; }
    public void setIncludeStandardPaths(boolean includeStandardPaths) { this.includeStandardPaths = includeStandardPaths; }

    public String getNonImageExtensions() { return nonImageExtensions; }
    public void setNonImageExtensions(String nonImageExtensions) { this.nonImageExtensions = nonImageExtensions; }

    public boolean isImageLocation() { return imageLocation; }
    public void setImageLocation(boolean imageLocation) { this.imageLocation = imageLocation; }

    public String getDisableLocationWarning() { return disableLocationWarning; }
    public void setDisableLocationWarning(String disableLocationWarning) { this.disableLocationWarning = disableLocationWarning; }

    public String getDeleteImagesOnDevices() { return deleteImagesOnDevices; }
    public void setDeleteImagesOnDevices(String deleteImagesOnDevices) { this.deleteImagesOnDevices = deleteImagesOnDevices; }

    public int getRemoveOldFiles() { return removeOldFiles; }
    public void setRemoveOldFiles(int removeOldFiles) { this.removeOldFiles = removeOldFiles; }

    /** Returns true if files should be deleted from device after successful upload. */
    public boolean shouldDeleteAfterUpload() {
        return deleteImagesOnDevices != null && !deleteImagesOnDevices.trim().isEmpty();
    }
}
