package dev.neevc5g.taximeter;
import android.content.Context;
import android.content.pm.PackageManager;
import java.io.File;
import java.nio.file.Files;

public final class MigrationGateTest {
    static final class PM extends PackageManager {
        boolean present,broken;
        @Override public Object getPackageInfo(String name,int flags) throws NameNotFoundException {
            if (!MigrationGate.LEGACY_PACKAGE.equals(name) || flags != (GET_DISABLED_COMPONENTS | GET_UNINSTALLED_PACKAGES)) throw new AssertionError("wrong package/flags");
            if (broken) throw new SecurityException("unavailable");
            if (!present) throw new NameNotFoundException();
            return new Object();
        }
    }
    static final class Ctx extends Context {
        final File files;final PM pm=new PM();
        Ctx(File files){this.files=files;}
        @Override public File getFilesDir(){return files;}
        @Override public PackageManager getPackageManager(){return pm;}
    }
    static void check(boolean v,String message){if(!v)throw new AssertionError(message);}
    public static void main(String[] args) throws Exception {
        File d=Files.createTempDirectory("taxi-migration-gate-").toFile();Ctx c=new Ctx(d);
        check(!MigrationGate.ready(c),"fresh installation waits for root marker");
        c.pm.present=true;check(!MigrationGate.ready(c),"legacy requires migration");
        Files.write(new File(d,MigrationGate.MARKER).toPath(),"partial\n".getBytes("UTF-8"));
        check(!MigrationGate.ready(c),"incomplete marker rejected");
        Files.write(new File(d,MigrationGate.MARKER).toPath(),"ok\n".getBytes("UTF-8"));
        check(MigrationGate.ready(c),"verified migration unlocks new app");
        Files.write(new File(d,MigrationGate.CONFLICT).toPath(),"conflict\n".getBytes("UTF-8"));
        check(!MigrationGate.ready(c),"data conflict blocks migration readiness");
        Files.delete(new File(d,MigrationGate.CONFLICT).toPath());
        Files.delete(new File(d,MigrationGate.MARKER).toPath());c.pm.present=false;c.pm.broken=true;
        check(!MigrationGate.ready(c),"unavailable package manager fails closed");
        check(!MigrationGate.ready(null),"missing context fails closed");
        check(MigrationGate.allowAction(false,true,true),"active trip may be stopped during conflict");
        check(!MigrationGate.allowAction(false,false,false),"new trip blocked during conflict");
        check(!MigrationGate.allowAction(false,true,false),"other changes blocked during conflict");
        System.out.println("MigrationGateTest passed");
    }
}
