package io.github.jackwener.dsh.core.ecosystem

import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process
import io.github.jackwener.dsh.BuildConfig

/** Status contains no credentials and is restricted to peers signed with the same certificate. */
class MultiAppStatusProvider : ContentProvider() {
    override fun onCreate() = true
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val app = requireNotNull(context)
        if (app.packageManager.checkSignatures(Binder.getCallingUid(), Process.myUid()) != PackageManager.SIGNATURE_MATCH)
            throw SecurityException("Peer signature mismatch")
        require(method == "status")
        return Bundle().apply {
            putInt("schemaVersion", 1)
            putString("packageName", app.packageName)
            putString("versionName", BuildConfig.VERSION_NAME)
            putBoolean("enabled", app.getSharedPreferences(MultiAppAccess.PREFERENCES, 0).getBoolean("enabled", false))
        }
    }
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
