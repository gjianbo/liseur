package com.chmouel.liseur.data.zidian

import android.content.Context
import java.io.File

/**
 * Where the Chinese–Chinese dictionary lives on disk and which version is in
 * place.
 *
 * The database sits under `noBackupFilesDir` like the StarDict packs: it is
 * 100 MB of downloaded data, rebuildable at any time, and must never inflate a
 * backup or a device transfer.
 */
internal object ZidianStore {
    const val MANIFEST_URL = "https://github.com/gjianbo/zidian-data/releases/latest/download/manifest.json"
    const val DATABASE_NAME = "zidian-zh.db"
    private const val PREFERENCES = "zidian"
    private const val KEY_VERSION = "version"

    fun directory(context: Context): File = File(context.applicationContext.noBackupFilesDir, "zidian")

    fun databaseFile(context: Context): File = File(directory(context), DATABASE_NAME)

    fun isInstalled(context: Context): Boolean = databaseFile(context).isFile

    fun installedVersion(context: Context): String? =
        preferences(context).getString(KEY_VERSION, null)?.takeIf(String::isNotBlank)

    fun installedBytes(context: Context): Long = databaseFile(context).length()

    fun saveVersion(context: Context, version: String): Boolean =
        preferences(context).edit().putString(KEY_VERSION, version).commit()

    fun forget(context: Context) {
        preferences(context).edit().remove(KEY_VERSION).commit()
    }

    private fun preferences(context: Context) =
        context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
}
