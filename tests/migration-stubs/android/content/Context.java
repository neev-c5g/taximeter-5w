package android.content;
import android.content.pm.PackageManager;
import java.io.File;
public abstract class Context {
    public abstract File getFilesDir();
    public abstract PackageManager getPackageManager();
}
