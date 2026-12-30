/*
 * StickShift - Telegram stickers to WhatsApp packs
 * Copyright (C) 2026 Sumit Rawat
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, version 3 of the License.
 */
package com.sumitrawat.stickshift

import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

object UpdateChecker {
    private const val API_URL =
        "https://api.github.com/repos/SumitRaWhat/StickShift/releases/latest"
    private const val CHANNEL_ID = "stickshift_updates"
    private const val NOTIFICATION_ID = 1101
    private const val CHECK_INTERVAL_MS = 6 * 60 * 60 * 1000L
    private val io = Executors.newSingleThreadExecutor()

    data class Release(
        val version: String,
        val name: String,
        val notes: String,
        val pageUrl: String,
        val downloadUrl: String
    )

    fun check(activity: Activity, manual: Boolean = false) {
        val prefs = activity.getSharedPreferences("stickshift", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (!manual && now - prefs.getLong("update_last_check", 0L) < CHECK_INTERVAL_MS) return
        prefs.edit().putLong("update_last_check", now).apply()
        io.execute {
            val release = runCatching { fetchLatest() }.getOrNull()
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                if (release == null) {
                    if (manual) toast(activity, "Could not check for updates")
                    return@runOnUiThread
                }
                val current = currentVersion(activity)
                if (!isNewer(release.version, current)) {
                    if (manual) toast(activity, "StickShift is up to date (v$current)")
                    return@runOnUiThread
                }
                if (prefs.getString("update_notified_version", "") != release.version) {
                    showNotification(activity, release)
                    prefs.edit().putString("update_notified_version", release.version).apply()
                }
                if (manual || prefs.getString("update_dismissed_version", "") != release.version) {
                    showDialog(activity, release, current)
                }
            }
        }
    }

    private fun fetchLatest(): Release {
        val connection = (URL(API_URL).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10000
            readTimeout = 10000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "StickShift")
        }
        try {
            if (connection.responseCode !in 200..299) error("GitHub ${connection.responseCode}")
            val json = JSONObject(connection.inputStream.bufferedReader().readText())
            val tag = json.optString("tag_name").trim()
            val version = tag.removePrefix("v").removePrefix("V")
            require(version.isNotBlank())
            val pageUrl = json.optString("html_url").ifBlank {
                "https://github.com/SumitRaWhat/StickShift/releases/tag/$tag"
            }
            var downloadUrl = pageUrl
            val assets = json.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    if (asset.optString("name").endsWith(".apk", ignoreCase = true)) {
                        downloadUrl = asset.optString("browser_download_url").ifBlank { pageUrl }
                        break
                    }
                }
            }
            return Release(
                version = version,
                name = json.optString("name").ifBlank { "StickShift v$version" },
                notes = json.optString("body").trim(),
                pageUrl = pageUrl,
                downloadUrl = downloadUrl
            )
        } finally {
            connection.disconnect()
        }
    }

    private fun currentVersion(context: Context): String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "0"
    }.getOrDefault("0")

    internal fun isNewer(latest: String, current: String): Boolean {
        fun parts(value: String) = value.trim().removePrefix("v").removePrefix("V")
            .split('.', '-', '_').map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        val a = parts(latest)
        val b = parts(current)
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    private fun showDialog(activity: Activity, release: Release, current: String) {
        val notes = release.notes.lineSequence()
            .map { it.trim().removePrefix("-").trim() }
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .take(4).joinToString("\n") { "• $it" }
        val message = buildString {
            append("StickShift v${release.version} is available.\n")
            append("You are using v$current.")
            if (notes.isNotBlank()) append("\n\n$notes")
        }
        AlertDialog.Builder(activity)
            .setTitle("Update available")
            .setMessage(message)
            .setPositiveButton("Update") { _, _ -> openDownload(activity, release) }
            .setNegativeButton("Later") { _, _ ->
                activity.getSharedPreferences("stickshift", Context.MODE_PRIVATE)
                    .edit().putString("update_dismissed_version", release.version).apply()
            }
            .show()
    }

    private fun showNotification(context: Context, release: Release) {
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "App updates", NotificationManager.IMPORTANCE_DEFAULT)
                    .apply { description = "New StickShift releases" }
            )
        }
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(release.downloadUrl))
        val pending = PendingIntent.getActivity(
            context, NOTIFICATION_ID, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = android.app.Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("StickShift v${release.version} is available")
            .setContentText("Tap to download the new update")
            .setStyle(android.app.Notification.BigTextStyle()
                .bigText("A new StickShift update is available. Tap to open the release download in your browser."))
            .setContentIntent(pending)
            .setAutoCancel(true)
            .build()
        runCatching { manager.notify(NOTIFICATION_ID, notification) }
    }

    private fun openDownload(context: Context, release: Release) {
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(release.downloadUrl)))
        }.onFailure {
            runCatching {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(release.pageUrl)))
            }
        }
    }

    private fun toast(context: Context, message: String) =
        android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_SHORT).show()
}
