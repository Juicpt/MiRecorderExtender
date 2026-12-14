package im.ixz.mirecorderextender.status

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process

class StatusProvider : ContentProvider() {
    override fun onCreate() = true

    override fun call(authority: String, method: String, arg: String?, extras: Bundle?): Bundle? {
        if (authority != StatusWire.AUTHORITY || method != StatusWire.METHOD || arg != null || extras == null) return null
        runCatching {
            val uid = Binder.getCallingUid()
            if (uid != Process.SYSTEM_UID) return null
            val role = StatusWire.roleFor(uid, callingPackage) ?: return null
            val report = StatusWire.parse(extras) ?: return null
            StatusClient.receive(role, report)
        }
        return null
    }

    override fun getType(uri: Uri): String? = null
    override fun query(
        uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?,
    ): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
}
