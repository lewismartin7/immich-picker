package app.immichpicker;

interface IPhotoPickerAllowlist {
    void destroy() = 16777114;
    boolean isAllowlisted() = 1;
    @nullable String allowlist() = 3;
    void removeFromAllowlist(@nullable String createdOverride) = 4;
}
