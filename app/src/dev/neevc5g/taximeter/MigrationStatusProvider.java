package dev.neevc5g.taximeter;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;

/** Read-only status; manifest requires the same signature/system permission as the widget. */
public final class MigrationStatusProvider extends ContentProvider {
    @Override public boolean onCreate() { return true; }
    @Override public Bundle call(String method, String arg, Bundle extras) {
        getContext().enforceCallingOrSelfPermission(
                "dev.neevc5g.taximeter.permission.BIND_SPLIT_METER", "widget only");
        if (!"status".equals(method)) return null;
        Bundle result = new Bundle();
        result.putBoolean("ready", MigrationGate.ready(getContext()));
        result.putBoolean("conflict", MigrationGate.conflict(getContext()));
        return result;
    }
    @Override public Cursor query(Uri u,String[] p,String s,String[] a,String o){return null;}
    @Override public String getType(Uri u){return null;}
    @Override public Uri insert(Uri u,ContentValues v){throw new UnsupportedOperationException();}
    @Override public int delete(Uri u,String s,String[] a){throw new UnsupportedOperationException();}
    @Override public int update(Uri u,ContentValues v,String s,String[] a){throw new UnsupportedOperationException();}
}
