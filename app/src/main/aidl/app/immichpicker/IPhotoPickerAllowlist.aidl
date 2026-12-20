package app.immichpicker;

interface IPhotoPickerAllowlist {
    void destroy() = 16777114;
    boolean isAllowlisted() = 1;
    boolean setAllowlisted(boolean enabled) = 2;
}
