package android.content.pm;
public abstract class PackageManager {
    public static final int GET_DISABLED_COMPONENTS = 512;
    public static final int GET_UNINSTALLED_PACKAGES = 8192;
    public static class NameNotFoundException extends Exception {}
    public abstract Object getPackageInfo(String name,int flags) throws NameNotFoundException;
}
