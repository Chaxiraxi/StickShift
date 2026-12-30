/*
 * StickShift - Telegram stickers to WhatsApp packs
 * Copyright (C) 2026 Sumit Rawat
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, version 3 of the License.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 */

package com.sumitrawat.stickshift

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.view.DragEvent
import android.view.HapticFeedbackConstants
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.util.concurrent.Executors

class MainActivity : Activity() {

    companion object {
        private const val ADD_PACK_REQUEST = 200
    }

    private val prefs by lazy { getSharedPreferences("stickshift", MODE_PRIVATE) }
    private val io = Executors.newFixedThreadPool(4)

    private lateinit var tokenInput: EditText
    private lateinit var packNameInput: EditText
    private lateinit var statusText: TextView
    private lateinit var countText: TextView
    private lateinit var grid: GridView
    private lateinit var adapter: StickerAdapter
    private lateinit var deleteBar: LinearLayout
    private lateinit var deleteButton: Button
    private lateinit var hintText: TextView

    // Every sticker collected from the bot, oldest first.
    private val library = mutableListOf<CollectedSticker>()

    // Selected sticker ids, in the order they will go into the pack.
    private val selected = mutableListOf<String>()
    private val thumbs = mutableMapOf<String, Bitmap>()
    private var busy = false

    // True while WhatsApp is updating a pack that already exists there.
    private var pendingWhatsAppUpdate = false
    private var pendingWhatsAppPackId: String? = null

    // Position of the tile being dragged, -1 when not dragging.
    private var dragPosition = -1

    // Batch delete mode: taps mark stickers for deletion instead of
    // selecting them for a pack.
    private var deleteMode = false
    private val deleteSelected = mutableSetOf<String>()

    // Colours for the active theme, set in onCreate before the UI is built.
    private class Palette(
        val background: Int,
        val card: Int,
        val button: Int,
        val text: Int,
        val secondary: Int,
        val hint: Int,
        val accent: Int,
        val tileSelected: Int,
        val tileDrag: Int,
        val stroke: Int
    )

    private lateinit var palette: Palette

    private fun themeMode(): String = prefs.getString("theme_mode", "system") ?: "system"

    private fun applyTheme() {
        val systemDark = (resources.configuration.uiMode and
            Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        palette = when (themeMode()) {
            "light" -> lightPalette()
            // AMOLED is flat pure black everywhere; cards and tiles
            // stay visible through their borders alone.
            "amoled" -> Palette(
                background = Color.BLACK, card = Color.BLACK,
                button = Color.BLACK, text = Color.WHITE,
                secondary = 0xFFC7C7C7.toInt(), hint = 0xFF8A8A8A.toInt(),
                accent = 0xFF8FE3B0.toInt(), tileSelected = 0xFF0F3D22.toInt(),
                tileDrag = 0xFF141414.toInt(), stroke = 0xFF2E2E2E.toInt()
            )
            "dark" -> darkPalette()
            else -> if (systemDark) darkPalette() else lightPalette()
        }
        setTheme(
            when {
                themeMode() == "amoled" -> R.style.Theme_StickShift_Amoled
                palette.background == 0xFFF5F7FA.toInt() -> R.style.Theme_StickShift_Light
                else -> R.style.Theme_StickShift
            }
        )
    }

    private fun lightPalette() = Palette(
        background = 0xFFF5F7FA.toInt(), card = 0xFFFFFFFF.toInt(),
        button = 0xFFE2E8F0.toInt(), text = 0xFF111827.toInt(),
        secondary = 0xFF475569.toInt(), hint = 0xFF94A3B8.toInt(),
        accent = 0xFF15803D.toInt(), tileSelected = 0xFFBBF7D0.toInt(),
        tileDrag = 0xFFCBD5E1.toInt(), stroke = 0xFFD6DEE8.toInt()
    )

    // Dark (and System in dark mode) is true black, not dark grey:
    // pure black background, near-black cards and buttons with a
    // subtle border so they still stand out on black.
    private fun darkPalette() = Palette(
        background = Color.BLACK, card = 0xFF0A0A0A.toInt(),
        button = 0xFF111111.toInt(), text = Color.WHITE,
        secondary = 0xFFC7C7C7.toInt(), hint = 0xFF8A8A8A.toInt(),
        accent = 0xFF8FE3B0.toInt(), tileSelected = 0xFF0F3D22.toInt(),
        tileDrag = 0xFF1A1A1A.toInt(), stroke = 0xFF262626.toInt()
    )

    private fun showThemePicker() {
        val options = arrayOf("System", "Light", "Dark", "AMOLED Black")
        val values = arrayOf("system", "light", "dark", "amoled")
        AlertDialog.Builder(this)
            .setTitle("Theme")
            .setSingleChoiceItems(options, values.indexOf(themeMode())) { dialog, which ->
                dialog.dismiss()
                if (values[which] != themeMode()) {
                    prefs.edit().putString("theme_mode", values[which]).apply()
                    // State (selection, inputs) is kept in
                    // onSaveInstanceState, so recreate loses nothing.
                    recreate()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installCrashLog()
        applyTheme()
        library.addAll(LibraryStore.load(this))
        buildUi()
        tokenInput.setText(
            savedInstanceState?.getString("token_input")
                ?: prefs.getString("bot_token", "")
        )
        savedInstanceState?.getString("pack_name")?.let { packNameInput.setText(it) }
        savedInstanceState?.getStringArrayList("selected")?.let { restored ->
            selected.addAll(restored.filter { id -> library.any { it.uniqueId == id } })
        }
        deleteMode = savedInstanceState?.getBoolean("delete_mode") ?: false
        savedInstanceState?.getStringArrayList("delete_selected")?.let { restored ->
            deleteSelected.addAll(restored.filter { id -> library.any { it.uniqueId == id } })
        }
        refreshDeleteMode()
        refreshSelection()
        loadThumbnails()
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 300)
        }
        UpdateChecker.check(this)
        val restoredStatus = savedInstanceState?.getString("status")
        when {
            !restoredStatus.isNullOrEmpty() -> setStatus(restoredStatus)
            prefs.getString("bot_token", "").isNullOrBlank() ->
                setStatus("Add your bot token, send stickers to your bot on Telegram, then fetch them here.")
            // A recreate (theme change) should not fetch again.
            savedInstanceState == null -> fetchNewStickers(auto = true)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::tokenInput.isInitialized) {
            outState.putString("token_input", tokenInput.text.toString())
            outState.putString("pack_name", packNameInput.text.toString())
            outState.putString("status", statusText.text.toString())
            outState.putStringArrayList("selected", ArrayList(selected))
            outState.putBoolean("delete_mode", deleteMode)
            outState.putStringArrayList("delete_selected", ArrayList(deleteSelected))
        }
    }

    // ---------- UI ----------

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun rounded(color: Int, radius: Int = 12): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
            if (palette.stroke != Color.TRANSPARENT) {
                setStroke(dp(1), palette.stroke)
            }
        }

    private fun label(text: String, size: Float = 14f, color: Int = palette.secondary): TextView =
        TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(color)
        }

    private fun input(hint: String, password: Boolean = false): EditText =
        EditText(this).apply {
            this.hint = hint
            setHintTextColor(palette.hint)
            setTextColor(palette.text)
            textSize = 15f
            background = rounded(palette.card)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            isSingleLine = true
            if (password) {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            }
        }

    private fun button(text: String, primary: Boolean = false): Button =
        Button(this).apply {
            this.text = text
            isAllCaps = false
            textSize = 15f
            setTextColor(if (primary) 0xFF06281A.toInt() else palette.text)
            background = rounded(if (primary) 0xFF25D366.toInt() else palette.button)
            stateListAnimator = null
        }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(14))
            setBackgroundColor(palette.background)
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_launcher_foreground)
            setBackgroundColor(Color.BLACK)
            contentDescription = "StickShift logo"
        }, LinearLayout.LayoutParams(dp(44), dp(44)).apply { rightMargin = dp(10) })
        header.addView(TextView(this).apply {
            text = "StickShift"
            textSize = 26f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(palette.text)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(button("My packs").apply {
            setOnClickListener { showSavedPacks() }
        })
        root.addView(header)
        root.addView(label("Send stickers to your bot, build a WhatsApp pack here", 14f).apply {
            setPadding(0, dp(2), 0, dp(12))
        })

        val themeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(14))
        }
        themeRow.addView(label("Theme"), LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
        ))
        themeRow.addView(button(
            when (themeMode()) {
                "light" -> "Light"
                "dark" -> "Dark"
                "amoled" -> "AMOLED Black"
                else -> "System"
            }
        ).apply { setOnClickListener { showThemePicker() } })
        root.addView(themeRow)

        root.addView(label("Bot token (stored only on this phone)"))
        val tokenRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(6), 0, dp(12))
        }
        tokenInput = input("123456:ABC-DEF...", password = true)
        tokenRow.addView(
            tokenInput,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        tokenRow.addView(button("Save").apply {
            setOnClickListener {
                prefs.edit().putString("bot_token", tokenInput.text.toString().trim()).apply()
                toast("Token saved")
            }
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { leftMargin = dp(8) })
        root.addView(tokenRow)

        root.addView(button("Fetch new stickers", primary = true).apply {
            setOnClickListener { fetchNewStickers(auto = false) }
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        statusText = label("", 14f, palette.accent).apply { setPadding(0, dp(10), 0, 0) }
        root.addView(statusText)

        val selectRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, dp(8))
        }
        countText = label("No stickers yet", 14f, palette.text)
        selectRow.addView(
            countText,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        selectRow.addView(button("Select all").apply {
            setOnClickListener {
                if (deleteMode) {
                    deleteSelected.clear()
                    library.forEach { deleteSelected.add(it.uniqueId) }
                } else {
                    selected.clear()
                    library.filter { it.isSelectable }.forEach { selected.add(it.uniqueId) }
                }
                refreshSelection()
            }
        })
        selectRow.addView(button("Clear").apply {
            setOnClickListener {
                if (deleteMode) deleteSelected.clear() else selected.clear()
                refreshSelection()
            }
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { leftMargin = dp(8) })
        selectRow.addView(button("Delete").apply {
            setOnClickListener {
                if (library.isEmpty()) {
                    toast("No stickers to delete")
                } else {
                    deleteMode = true
                    deleteSelected.clear()
                    refreshDeleteMode()
                    refreshSelection()
                }
            }
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { leftMargin = dp(8) })
        root.addView(selectRow)

        // Shown only in batch delete mode.
        deleteBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(8))
            visibility = View.GONE
        }
        deleteBar.addView(label("Delete mode", 14f, palette.text),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        deleteBar.addView(button("Select all").apply {
            setOnClickListener {
                deleteSelected.clear()
                library.forEach { deleteSelected.add(it.uniqueId) }
                refreshSelection()
            }
        })
        deleteButton = button("Delete (0)", primary = true).apply {
            setOnClickListener { confirmBatchDelete() }
        }
        deleteBar.addView(deleteButton, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { leftMargin = dp(8) })
        deleteBar.addView(button("Cancel").apply {
            setOnClickListener {
                deleteMode = false
                deleteSelected.clear()
                refreshDeleteMode()
                refreshSelection()
            }
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { leftMargin = dp(8) })
        root.addView(deleteBar)

        adapter = StickerAdapter()
        grid = GridView(this).apply {
            numColumns = 4
            // No grey tap highlight or scroll cache over the black.
            selector = ColorDrawable(Color.TRANSPARENT)
            cacheColorHint = palette.background
            horizontalSpacing = dp(8)
            verticalSpacing = dp(8)
            this.adapter = this@MainActivity.adapter
            setOnItemClickListener { _, _, position, _ ->
                val sticker = library.getOrNull(position) ?: return@setOnItemClickListener
                if (deleteMode) {
                    if (deleteSelected.contains(sticker.uniqueId)) {
                        deleteSelected.remove(sticker.uniqueId)
                    } else {
                        deleteSelected.add(sticker.uniqueId)
                    }
                    refreshSelection()
                    return@setOnItemClickListener
                }
                if (!sticker.isSelectable) {
                    toast("Animated (TGS) stickers are not supported yet")
                    return@setOnItemClickListener
                }
                if (selected.contains(sticker.uniqueId)) selected.remove(sticker.uniqueId)
                else selected.add(sticker.uniqueId)
                refreshSelection()
            }
            // Hold a tile to pick it up, then drag it to its new place,
            // like rearranging stickers in Telegram.
            setOnItemLongClickListener { _, view, position, _ ->
                // No dragging while picking stickers to delete.
                if (deleteMode) return@setOnItemLongClickListener false
                if (library.getOrNull(position) == null) return@setOnItemLongClickListener false
                dragPosition = position
                view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                requestDisallowInterceptTouchEvent(true)
                val shadow = View.DragShadowBuilder(view)
                view.startDragAndDrop(
                    ClipData.newPlainText("sticker", position.toString()),
                    shadow, position, 0
                )
                this@MainActivity.adapter.notifyDataSetChanged()
                true
            }
            setOnDragListener { _, event ->
                when (event.action) {
                    DragEvent.ACTION_DRAG_LOCATION -> {
                        val target = pointToPosition(event.x.toInt(), event.y.toInt())
                        if (target != GridView.INVALID_POSITION &&
                            dragPosition in library.indices && target != dragPosition
                        ) {
                            val moved = library.removeAt(dragPosition)
                            library.add(target, moved)
                            dragPosition = target
                            syncSelectionOrder()
                            this@MainActivity.adapter.notifyDataSetChanged()
                        }
                        // Nudge the grid when dragging near an edge.
                        val edge = dp(48)
                        when {
                            event.y < edge -> smoothScrollBy(-dp(24), 120)
                            event.y > height - edge -> smoothScrollBy(dp(24), 120)
                        }
                        true
                    }
                    DragEvent.ACTION_DRAG_ENDED -> {
                        if (dragPosition >= 0) {
                            dragPosition = -1
                            // The new order is the library order, so it
                            // survives a restart and sets the pack order.
                            LibraryStore.save(this@MainActivity, library)
                            refreshSelection()
                        }
                        true
                    }
                    else -> true
                }
            }
        }
        root.addView(grid, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        hintText = label("Tap to select, hold and drag to arrange, X to remove", 12f).apply {
            setPadding(0, dp(6), 0, 0)
        }
        root.addView(hintText)

        root.addView(label("WhatsApp pack name").apply { setPadding(0, dp(12), 0, 0) })
        packNameInput = input("My Stickers").apply { setText("My Stickers") }
        root.addView(packNameInput, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(6) })

        val packActions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        packActions.addView(button("Create new pack", primary = true).apply {
            setOnClickListener { createPacks() }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        packActions.addView(button("Update pack").apply {
            setOnClickListener { showUpdatePackPicker() }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            .apply { leftMargin = dp(8) })
        root.addView(packActions, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(10) })

        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, 0)
        }
        footer.addView(label("StickShift v1.1 by Sumit Rawat", 12f),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        footer.addView(TextView(this).apply {
            text = "Check updates"
            textSize = 12f
            setTextColor(palette.accent)
            setPadding(dp(8), dp(4), dp(8), dp(4))
            setOnClickListener { UpdateChecker.check(this@MainActivity, manual = true) }
        })
        footer.addView(TextView(this).apply {
            text = "Last error"
            textSize = 12f
            setTextColor(palette.hint)
            setPadding(dp(8), dp(4), dp(8), dp(4))
            setOnClickListener { showLastError() }
        })
        root.addView(footer)

        // Credits: GitHub, Telegram channel and copyright.
        val credits = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, 0)
        }
        fun creditLink(text: String, url: String): TextView =
            TextView(this).apply {
                this.text = text
                textSize = 12f
                setTextColor(palette.accent)
                setPadding(dp(6), dp(4), dp(6), dp(4))
                setOnClickListener {
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                    } catch (e: Exception) {
                        toast("Could not open the link")
                    }
                }
            }
        credits.addView(label("GitHub:", 12f))
        credits.addView(creditLink("SumitRaWhat", "https://github.com/SumitRaWhat"))
        credits.addView(label("Telegram:", 12f))
        credits.addView(creditLink("HizruModules", "https://t.me/HizruModules"))
        root.addView(credits)
        root.addView(label("Copyright (C) 2026 Sumit Rawat", 12f).apply {
            setPadding(0, dp(2), 0, 0)
        })

        setContentView(root)
    }

    private fun toast(message: String) =
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    private fun setStatus(message: String) {
        statusText.text = message
    }

    private fun refreshDeleteMode() {
        if (!::deleteBar.isInitialized) return
        deleteBar.visibility = if (deleteMode) View.VISIBLE else View.GONE
        hintText.text = if (deleteMode) {
            "Tap stickers to mark them for deletion"
        } else {
            "Tap to select, hold and drag to arrange, X to remove"
        }
    }

    private fun refreshSelection() {
        if (::deleteButton.isInitialized) {
            deleteButton.text = "Delete (${deleteSelected.size})"
        }
        val selectableCount = library.count { it.isSelectable }
        val videoSelected = selected.count { id ->
            library.firstOrNull { it.uniqueId == id }?.isVideo == true
        }
        countText.text = when {
            library.isEmpty() -> "No stickers yet"
            deleteMode -> "${deleteSelected.size} of ${library.size} marked for deletion"
            videoSelected > 0 ->
                "${selected.size} of $selectableCount selected ($videoSelected video)"
            else -> "${selected.size} of $selectableCount stickers selected"
        }
        adapter.notifyDataSetChanged()
    }

    // ---------- Fetch from the bot ----------

    private fun fetchNewStickers(auto: Boolean) {
        if (busy) return
        val token = tokenInput.text.toString().trim()
            .ifBlank { prefs.getString("bot_token", "").orEmpty() }
        if (token.isBlank()) {
            if (!auto) toast("Add your bot token first")
            return
        }
        prefs.edit().putString("bot_token", token).apply()
        busy = true
        setStatus("Checking your bot for new stickers...")
        io.execute {
            try {
                var offset = prefs.getLong("updates_offset", 0)
                val known = library.map { it.uniqueId }.toMutableSet()
                val added = mutableListOf<CollectedSticker>()
                var skipped = 0
                // Keep reading while Telegram hands back full batches, so a
                // big pile of stickers sent at once all comes in.
                while (true) {
                    val batch = TelegramApi.fetchUpdates(token, offset)
                    offset = batch.nextOffset
                    for (incoming in batch.stickers) {
                        if (known.contains(incoming.uniqueId)) {
                            skipped++
                            continue
                        }
                        val collected = downloadSticker(token, incoming)
                        known.add(collected.uniqueId)
                        added.add(collected)
                    }
                    // Save the offset as we go. If the app dies halfway, the
                    // stickers already downloaded are in the library and the
                    // rest is still waiting on Telegram.
                    prefs.edit().putLong("updates_offset", offset).apply()
                    if (batch.updateCount < 100) break
                }
                if (added.isNotEmpty()) {
                    val all = LibraryStore.load(this)
                    val existing = all.map { it.uniqueId }.toSet()
                    all.addAll(added.filter { !existing.contains(it.uniqueId) })
                    LibraryStore.save(this, all)
                }
                runOnUiThread {
                    busy = false
                    library.clear()
                    library.addAll(LibraryStore.load(this))
                    setStatus(
                        when {
                            added.isNotEmpty() ->
                                "Added ${added.size} new sticker(s). Library has ${library.size}."
                            skipped > 0 ->
                                "No new stickers. $skipped already in your library."
                            else ->
                                "No new stickers. Send stickers to your bot on Telegram, then fetch again."
                        }
                    )
                    refreshSelection()
                    loadThumbnails()
                }
            } catch (e: Exception) {
                logError(e)
                runOnUiThread {
                    busy = false
                    setStatus(e.message ?: "Could not fetch stickers from the bot")
                }
            }
        }
    }

    private fun downloadSticker(token: String, incoming: IncomingSticker): CollectedSticker {
        val base = LibraryStore.safeName(incoming.uniqueId)
        val extension = when (incoming.type) {
            "animated" -> "tgs"
            "video" -> "webm"
            else -> "webp"
        }
        val fileName = "$base.$extension"
        File(LibraryStore.libraryDir(this), fileName)
            .writeBytes(TelegramApi.downloadFile(token, incoming.fileId))
        var thumbName: String? = null
        if (incoming.type == "static") {
            thumbName = fileName
        } else if (incoming.thumbFileId != null) {
            try {
                thumbName = "${base}_thumb.webp"
                File(LibraryStore.libraryDir(this), thumbName)
                    .writeBytes(TelegramApi.downloadFile(token, incoming.thumbFileId))
            } catch (e: Exception) {
                thumbName = null
            }
        }
        return CollectedSticker(
            uniqueId = incoming.uniqueId,
            emoji = incoming.emoji,
            type = incoming.type,
            receivedAt = incoming.receivedAt,
            fileName = fileName,
            thumbFileName = thumbName
        )
    }

    private fun loadThumbnails() {
        for (sticker in library) {
            if (thumbs.containsKey(sticker.uniqueId)) continue
            io.execute {
                try {
                    val thumbFile = LibraryStore.thumbFile(this, sticker)
                    var bitmap: Bitmap? = null
                    if (thumbFile != null && thumbFile.exists()) {
                        bitmap = ImageConvert.thumbnail(thumbFile.readBytes())
                    }
                    if (bitmap == null && sticker.isVideo) {
                        // No Telegram thumbnail, so use the first frame.
                        val frame = VideoConvert.firstFrame(
                            LibraryStore.stickerFile(this, sticker)
                        )
                        if (frame != null) bitmap = ImageConvert.thumbnail(frame)
                    }
                    if (bitmap == null) return@execute
                    runOnUiThread {
                        thumbs[sticker.uniqueId] = bitmap
                        adapter.notifyDataSetChanged()
                    }
                } catch (e: Exception) {
                    // A missing thumbnail only leaves a blank tile.
                }
            }
        }
    }

    /** Keeps the pack order following the library order after a drag. */
    private fun syncSelectionOrder() {
        val order = library.mapIndexed { index, sticker -> sticker.uniqueId to index }.toMap()
        selected.sortBy { order[it] ?: Int.MAX_VALUE }
    }

    private fun confirmDeleteSticker(sticker: CollectedSticker) {
        AlertDialog.Builder(this)
            .setTitle("Delete sticker?")
            .setMessage("This removes it from your library. Packs already created keep their copy.")
            .setPositiveButton("Delete") { _, _ ->
                LibraryStore.delete(this, sticker)
                library.remove(sticker)
                selected.remove(sticker.uniqueId)
                thumbs.remove(sticker.uniqueId)
                LibraryStore.save(this, library)
                refreshSelection()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmBatchDelete() {
        if (deleteSelected.isEmpty()) {
            toast("Tap stickers to mark them for deletion first")
            return
        }
        val count = deleteSelected.size
        AlertDialog.Builder(this)
            .setTitle("Delete $count sticker(s)?")
            .setMessage(
                "This removes them from your library. " +
                    "Packs already created keep their copies."
            )
            .setPositiveButton("Delete") { _, _ ->
                val doomed = library.filter { deleteSelected.contains(it.uniqueId) }
                doomed.forEach { sticker ->
                    LibraryStore.delete(this, sticker)
                    selected.remove(sticker.uniqueId)
                    thumbs.remove(sticker.uniqueId)
                }
                library.removeAll(doomed)
                deleteSelected.clear()
                deleteMode = false
                LibraryStore.save(this, library)
                refreshDeleteMode()
                refreshSelection()
                setStatus("Deleted ${doomed.size} sticker(s). Library has ${library.size}.")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ---------- Create packs ----------

    /** Splits into groups of at most 30, keeping every group at 3 or more. */
    private fun chunkSizes(total: Int): List<Int> {
        val groups = (total + 29) / 30
        val base = total / groups
        val extra = total % groups
        return (0 until groups).map { if (it < extra) base + 1 else base }
    }

    private fun createPacks() {
        if (busy) return
        val chosen = selected.mapNotNull { id -> library.firstOrNull { it.uniqueId == id } }
        // WhatsApp packs cannot mix static and animated stickers, so
        // the two kinds are packed separately.
        val staticChosen = chosen.filter { it.isStatic }
        val videoChosen = chosen.filter { it.isVideo }
        if (chosen.size < 3) {
            toast("Select at least 3 stickers. WhatsApp packs need 3 or more")
            return
        }
        // One kind too small for its own pack: offer to skip it and
        // pack the other kind instead of just blocking.
        if (staticChosen.size in 1..2 && videoChosen.size >= 3) {
            AlertDialog.Builder(this)
                .setTitle("Not enough static stickers")
                .setMessage(
                    "Only ${staticChosen.size} static sticker(s) selected, and a " +
                        "WhatsApp pack needs at least 3. Static and video stickers " +
                        "cannot go in the same pack.\n\n" +
                        "Create the animated pack with ${videoChosen.size} video " +
                        "sticker(s) and skip the static one(s)?"
                )
                .setPositiveButton("Create animated pack") { _, _ ->
                    doCreatePacks(emptyList(), videoChosen)
                }
                .setNegativeButton("Cancel", null)
                .show()
            return
        }
        if (videoChosen.size in 1..2 && staticChosen.size >= 3) {
            AlertDialog.Builder(this)
                .setTitle("Not enough video stickers")
                .setMessage(
                    "Only ${videoChosen.size} video sticker(s) selected, and a " +
                        "WhatsApp pack needs at least 3. Static and video stickers " +
                        "cannot go in the same pack.\n\n" +
                        "Create the pack with ${staticChosen.size} static " +
                        "sticker(s) and skip the video one(s)?"
                )
                .setPositiveButton("Create pack") { _, _ ->
                    doCreatePacks(staticChosen, emptyList())
                }
                .setNegativeButton("Cancel", null)
                .show()
            return
        }
        if (staticChosen.size in 1..2 || videoChosen.size in 1..2) {
            toast("Each pack needs at least 3 stickers of one kind. " +
                "Static and video stickers go in separate packs")
            return
        }
        doCreatePacks(staticChosen, videoChosen)
    }

    private fun doCreatePacks(
        staticChosen: List<CollectedSticker>,
        videoChosen: List<CollectedSticker>
    ) {
        if (busy) return
        val chosen = staticChosen + videoChosen
        val baseName = packNameInput.text.toString().trim().ifBlank { "My Stickers" }
        busy = true
        setStatus("Converting ${chosen.size} stickers...")
        io.execute {
            try {
                val created = mutableListOf<SavedPack>()
                var converted = 0
                fun buildGroup(
                    group: List<CollectedSticker>,
                    name: String,
                    animated: Boolean,
                    groupIndex: Int
                ) {
                    val id = "pack_${System.currentTimeMillis()}_${created.size}_$groupIndex"
                    val dir = PackStore.newPackDir(this, id)
                    val files = mutableListOf<PackSticker>()
                    group.forEachIndexed { i, sticker ->
                        val fileName = "sticker_$i.webp"
                        val bytes = if (sticker.isVideo) {
                            VideoConvert.toAnimatedSticker(
                                LibraryStore.stickerFile(this, sticker)
                            ) { message ->
                                runOnUiThread {
                                    setStatus("$message (${converted + 1} of ${chosen.size})")
                                }
                            }
                        } else {
                            val raw = LibraryStore.stickerFile(this, sticker).readBytes()
                            ImageConvert.toWhatsAppSticker(raw)
                        }
                        File(dir, fileName).writeBytes(bytes)
                        files.add(PackSticker(fileName, sticker.emoji, sticker.uniqueId))
                        converted++
                        runOnUiThread {
                            setStatus("Converting $converted of ${chosen.size}...")
                        }
                    }
                    // Tray icon is a still PNG, from the first sticker
                    // (the first frame, for a video pack).
                    val first = group.first()
                    val trayBytes = if (first.isVideo) {
                        val frame = VideoConvert.firstFrame(
                            LibraryStore.stickerFile(this, first)
                        ) ?: throw IllegalStateException(
                            "Could not read the first video frame for the pack icon"
                        )
                        ImageConvert.toTrayIcon(frame)
                    } else {
                        val firstRaw = LibraryStore.stickerFile(this, first).readBytes()
                        ImageConvert.toTrayIcon(firstRaw)
                    }
                    File(dir, "tray.png").writeBytes(trayBytes)
                    val saved = SavedPack(
                        id = id,
                        name = name,
                        publisher = "Sumit Rawat",
                        trayIcon = "tray.png",
                        stickers = files,
                        dir = dir,
                        animated = animated
                    )
                    PackStore.saveMetadata(dir, saved)
                    val (repaired, _) = repairPack(saved)
                    val problems = PackCheck.problems(repaired)
                    if (problems.isNotEmpty()) {
                        throw IllegalStateException(problems.joinToString("\n"))
                    }
                    created.add(repaired)
                }
                fun buildKind(
                    kind: List<CollectedSticker>,
                    kindName: String,
                    animated: Boolean
                ) {
                    if (kind.isEmpty()) return
                    val sizes = chunkSizes(kind.size)
                    var offset = 0
                    sizes.forEachIndexed { groupIndex, size ->
                        val group = kind.subList(offset, offset + size)
                        offset += size
                        val name = if (sizes.size == 1) kindName
                        else "$kindName ${groupIndex + 1}"
                        buildGroup(group, name, animated, groupIndex)
                    }
                }
                val mixed = staticChosen.isNotEmpty() && videoChosen.isNotEmpty()
                buildKind(staticChosen, baseName, animated = false)
                buildKind(
                    videoChosen,
                    if (mixed) "$baseName Animated" else baseName,
                    animated = true
                )
                runOnUiThread {
                    busy = false
                    setStatus("Created ${created.size} pack(s). Tap Add to WhatsApp in My packs.")
                    showSavedPacks()
                }
            } catch (e: Exception) {
                logError(e)
                runOnUiThread {
                    busy = false
                    setStatus(e.message ?: "Could not create the pack")
                    toast(e.message ?: "Could not create the pack")
                }
            }
        }
    }

    // ---------- Saved packs ----------

    // Pack name on its own bold line, details on a second muted
    // line, tray icon on the left. Keeps the name easy to read
    // instead of merging everything into one long line.
    private fun packHeader(saved: SavedPack): LinearLayout {
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val trayFile = File(saved.dir, saved.trayIcon)
        val trayBitmap = if (trayFile.exists()) {
            try {
                BitmapFactory.decodeFile(trayFile.absolutePath)
            } catch (e: Exception) {
                null
            }
        } else {
            null
        }
        if (trayBitmap != null) {
            header.addView(ImageView(this).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                background = rounded(palette.button, 10)
                setPadding(dp(4), dp(4), dp(4), dp(4))
                setImageBitmap(trayBitmap)
            }, LinearLayout.LayoutParams(dp(48), dp(48)).apply {
                rightMargin = dp(12)
            })
        }
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        texts.addView(TextView(this).apply {
            text = saved.name
            textSize = 17f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(palette.text)
        })
        val type = if (saved.animated) "Animated" else "Static"
        texts.addView(label("${saved.stickers.size} stickers • $type", 13f).apply {
            setPadding(0, dp(2), 0, 0)
        })
        header.addView(texts, LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
        ))
        return header
    }

    private fun showSavedPacks() {
        val packs = PackStore.loadPacks(this)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(8))
        }
        if (packs.isEmpty()) {
            container.addView(label("No packs yet. Collect stickers and create one."))
        }
        var dialog: AlertDialog? = null
        for (saved in packs) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = rounded(palette.card)
                setPadding(dp(14), dp(12), dp(14), dp(12))
            }
            row.addView(packHeader(saved))
            val actions = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(10), 0, 0)
            }
            actions.addView(button("Add to WhatsApp", primary = true).apply {
                setOnClickListener {
                    dialog?.dismiss()
                    addToWhatsApp(saved)
                }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(actions)
            val secondRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(8), 0, 0)
            }
            secondRow.addView(button("Update pack").apply {
                setOnClickListener {
                    dialog?.dismiss()
                    showUpdatePack(saved)
                }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            secondRow.addView(button("Delete").apply {
                setOnClickListener {
                    PackStore.deletePack(this@MainActivity, saved.id)
                    dialog?.dismiss()
                    showSavedPacks()
                }
            }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { leftMargin = dp(8) })
            row.addView(secondRow)
            container.addView(row, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) })
        }
        val scroll = ScrollView(this).apply { addView(container) }
        dialog = AlertDialog.Builder(this)
            .setTitle("My packs")
            .setView(scroll)
            .setPositiveButton("Close", null)
            .create()
        dialog.show()
    }

    // ---------- Update an existing pack ----------

    private fun updateTile(
        bitmap: Bitmap?,
        badge: String?,
        highlighted: Boolean,
        dimmed: Boolean,
        onClick: () -> Unit
    ): FrameLayout {
        val tile = FrameLayout(this).apply {
            background = rounded(if (highlighted) palette.tileSelected else palette.card)
            setOnClickListener { onClick() }
        }
        tile.addView(ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(6), dp(6), dp(6), dp(6))
            alpha = if (dimmed) 0.35f else 1f
            bitmap?.let { setImageBitmap(it) }
        }, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        if (badge != null) {
            tile.addView(TextView(this).apply {
                text = badge
                textSize = 10f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(0xFF06281A.toInt())
                background = rounded(0xFF25D366.toInt(), 8)
                setPadding(dp(6), dp(1), dp(6), dp(1))
            }, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.START
            ).apply { leftMargin = dp(4); topMargin = dp(4) })
        }
        return tile
    }

    private fun tileGrid(tiles: List<FrameLayout>): LinearLayout {
        val gridLayout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        tiles.chunked(4).forEach { rowTiles ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            rowTiles.forEach { tile ->
                row.addView(tile, LinearLayout.LayoutParams(0, dp(76), 1f).apply {
                    rightMargin = dp(6); bottomMargin = dp(6)
                })
            }
            repeat(4 - rowTiles.size) {
                row.addView(View(this), LinearLayout.LayoutParams(0, dp(76), 1f).apply {
                    rightMargin = dp(6); bottomMargin = dp(6)
                })
            }
            gridLayout.addView(row)
        }
        return gridLayout
    }

    private fun showUpdatePackPicker() {
        if (busy) return
        val packs = PackStore.loadPacks(this)
        if (packs.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("Update pack")
                .setMessage("No packs yet. Create a pack first.")
                .setPositiveButton("OK", null)
                .show()
            return
        }
        // Two lines per pack: name bold on top, details muted
        // below, so the name stands out instead of merging into
        // one long line.
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(8))
        }
        var dialog: AlertDialog? = null
        for (saved in packs) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = rounded(palette.card)
                setPadding(dp(14), dp(12), dp(14), dp(12))
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    dialog?.dismiss()
                    showUpdatePack(saved, preselectSelected = true)
                }
            }
            row.addView(packHeader(saved))
            container.addView(row, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) })
        }
        val scroll = ScrollView(this).apply { addView(container) }
        dialog = AlertDialog.Builder(this)
            .setTitle("Choose a pack to update")
            .setView(scroll)
            .setNegativeButton("Cancel", null)
            .create()
        dialog.show()
    }

    private fun showUpdatePack(saved: SavedPack, preselectSelected: Boolean = false) {
        if (busy) return
        val kindLabel = if (saved.animated) "video" else "static"
        val inPackIds = saved.stickers.map { it.sourceId }.filter { it.isNotBlank() }.toSet()
        val candidates = library.filter {
            if (saved.animated) it.isVideo else it.isStatic
        }
        val toAdd = linkedSetOf<String>()
        if (preselectSelected) {
            // Carry the library selection into the update, keeping
            // only stickers that fit this pack's type and are new.
            candidates.forEach { sticker ->
                if (selected.contains(sticker.uniqueId) &&
                    !inPackIds.contains(sticker.uniqueId)
                ) {
                    toAdd.add(sticker.uniqueId)
                }
            }
        }
        val toRemove = mutableSetOf<String>()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(8))
        }
        root.addView(label(
            "Add new $kindLabel stickers to this pack, or tap a pack " +
                "sticker to remove it. WhatsApp will update the same " +
                "pack, no new pack is created.", 13f
        ))
        val summary = label("", 13f, palette.accent).apply {
            setPadding(0, dp(8), 0, dp(4))
        }
        root.addView(summary)
        root.addView(label("Pack name"))
        val nameInput = input("Pack name").apply { setText(saved.name) }
        root.addView(nameInput, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(6); bottomMargin = dp(10) })

        val grids = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply { addView(grids) }
        root.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(360)
        ))

        fun render() {
            val finalCount = saved.stickers.size - toRemove.size + toAdd.size
            summary.text = "Pack has ${saved.stickers.size} of 30 stickers. " +
                "After update: $finalCount."
            val scrollY = scroll.scrollY
            grids.removeAllViews()
            grids.addView(label("In this pack (tap to remove)").apply {
                setPadding(0, dp(4), 0, dp(6))
            })
            grids.addView(tileGrid(saved.stickers.map { packSticker ->
                val marked = toRemove.contains(packSticker.file)
                val bitmap = try {
                    ImageConvert.thumbnail(
                        File(saved.dir, packSticker.file).readBytes()
                    )
                } catch (e: Exception) {
                    null
                }
                updateTile(
                    bitmap = bitmap,
                    badge = if (marked) "Remove" else null,
                    highlighted = marked,
                    dimmed = marked
                ) {
                    if (marked) toRemove.remove(packSticker.file)
                    else toRemove.add(packSticker.file)
                    render()
                }
            }))
            grids.addView(label("Add from library ($kindLabel only)").apply {
                setPadding(0, dp(10), 0, dp(6))
            })
            if (candidates.isEmpty()) {
                grids.addView(label(
                    "No $kindLabel stickers in your library yet. " +
                        "Send some to your bot and fetch them first.", 13f
                ))
            } else {
                grids.addView(tileGrid(candidates.map { sticker ->
                    val alreadyIn = inPackIds.contains(sticker.uniqueId)
                    val chosen = toAdd.contains(sticker.uniqueId)
                    updateTile(
                        bitmap = thumbs[sticker.uniqueId],
                        badge = when {
                            alreadyIn -> "In pack"
                            chosen -> "${toAdd.indexOf(sticker.uniqueId) + 1}"
                            else -> null
                        },
                        highlighted = chosen,
                        dimmed = alreadyIn
                    ) {
                        when {
                            alreadyIn -> toast("Already in this pack")
                            chosen -> { toAdd.remove(sticker.uniqueId); render() }
                            else -> { toAdd.add(sticker.uniqueId); render() }
                        }
                    }
                }))
            }
            scroll.post { scroll.scrollTo(0, scrollY) }
        }
        render()

        var dialog: AlertDialog? = null
        root.addView(button("Update pack", primary = true).apply {
            setOnClickListener {
                val newName = nameInput.text.toString().trim().ifBlank { saved.name }
                if (toAdd.isEmpty() && toRemove.isEmpty() && newName == saved.name) {
                    toast("Select stickers to add or remove first")
                    return@setOnClickListener
                }
                val finalCount = saved.stickers.size - toRemove.size + toAdd.size
                if (finalCount < 3) {
                    toast("A WhatsApp pack needs at least 3 stickers, " +
                        "only $finalCount would be left")
                    return@setOnClickListener
                }
                val room = 30 - (saved.stickers.size - toRemove.size)
                val addStickers = toAdd.mapNotNull { id ->
                    library.firstOrNull { it.uniqueId == id }
                }
                if (addStickers.size > room) {
                    if (room <= 0) {
                        toast("This pack is full at 30 stickers. " +
                            "Remove some stickers first")
                        return@setOnClickListener
                    }
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("Pack is nearly full")
                        .setMessage(
                            "Only $room more sticker(s) fit in this pack " +
                                "(WhatsApp allows 30). Add the first $room " +
                                "selected sticker(s) and skip the rest?"
                        )
                        .setPositiveButton("Add $room") { _, _ ->
                            dialog?.dismiss()
                            doUpdatePack(
                                saved, addStickers.take(room), toRemove, newName
                            )
                        }
                        .setNegativeButton("Cancel", null)
                        .show()
                    return@setOnClickListener
                }
                dialog?.dismiss()
                doUpdatePack(saved, addStickers, toRemove, newName)
            }
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(10) })

        dialog = AlertDialog.Builder(this)
            .setTitle("Update \"${saved.name}\"")
            .setView(root)
            .setNegativeButton("Cancel", null)
            .create()
        dialog.show()
    }

    private fun doUpdatePack(
        saved: SavedPack,
        addStickers: List<CollectedSticker>,
        removeFiles: Set<String>,
        newName: String
    ) {
        if (busy) return
        busy = true
        setStatus("Updating \"${saved.name}\"...")
        io.execute {
            val written = mutableListOf<File>()
            try {
                val stamp = System.currentTimeMillis()
                val updatedStickers = saved.stickers
                    .filter { !removeFiles.contains(it.file) }
                    .toMutableList()
                addStickers.forEachIndexed { i, sticker ->
                    val fileName = "sticker_u${stamp}_$i.webp"
                    val bytes = if (sticker.isVideo) {
                        VideoConvert.toAnimatedSticker(
                            LibraryStore.stickerFile(this, sticker)
                        ) { message ->
                            runOnUiThread {
                                setStatus("$message (${i + 1} of ${addStickers.size})")
                            }
                        }
                    } else {
                        ImageConvert.toWhatsAppSticker(
                            LibraryStore.stickerFile(this, sticker).readBytes()
                        )
                    }
                    val file = File(saved.dir, fileName)
                    file.writeBytes(bytes)
                    written.add(file)
                    updatedStickers.add(
                        PackSticker(fileName, sticker.emoji, sticker.uniqueId)
                    )
                    runOnUiThread {
                        setStatus("Updating pack: ${i + 1} of ${addStickers.size}...")
                    }
                }
                // Keep the tray icon as it is, rebuild it only if missing.
                var trayIcon = saved.trayIcon
                if (!trayIcon.endsWith(".png") || !File(saved.dir, trayIcon).exists()) {
                    val first = updatedStickers.firstOrNull()
                        ?: throw IllegalStateException("This pack has no stickers")
                    File(saved.dir, "tray.png").writeBytes(
                        ImageConvert.toTrayIcon(
                            File(saved.dir, first.file).readBytes()
                        )
                    )
                    trayIcon = "tray.png"
                }
                val updated = saved.copy(
                    name = newName,
                    trayIcon = trayIcon,
                    stickers = updatedStickers,
                    // New version tells WhatsApp the pack content changed,
                    // so it updates the existing pack in place.
                    imageDataVersion = saved.id + "_" + stamp
                )
                val (repaired, _) = repairPack(updated)
                val problems = PackCheck.problems(repaired)
                if (problems.isNotEmpty()) {
                    throw IllegalStateException(problems.joinToString("\n"))
                }
                PackStore.saveMetadata(saved.dir, repaired)
                removeFiles.forEach { File(saved.dir, it).delete() }
                runOnUiThread {
                    busy = false
                    setStatus("Pack \"${repaired.name}\" updated with " +
                        "${repaired.stickers.size} stickers.")
                    AlertDialog.Builder(this)
                        .setTitle("Pack updated")
                        .setMessage(
                            "\"${repaired.name}\" now has ${repaired.stickers.size} " +
                                "stickers. Update it in WhatsApp so the same " +
                                "pack there gets the new stickers."
                        )
                        .setPositiveButton("Update in WhatsApp") { _, _ ->
                            addToWhatsApp(repaired, updating = true)
                        }
                        .setNegativeButton("Later") { _, _ -> showSavedPacks() }
                        .show()
                }
            } catch (e: Exception) {
                written.forEach { it.delete() }
                logError(e)
                runOnUiThread {
                    busy = false
                    setStatus(e.message ?: "Could not update the pack")
                    toast(e.message ?: "Could not update the pack")
                }
            }
        }
    }

    /**
     * Fixes everything about a pack that can be fixed on the phone:
     * tray icon, sticker size and dimensions, static/animated
     * mismatch, animation timing, emoji tags and pack name. Returns
     * the repaired pack and what was changed. Anything left over is
     * reported by [PackCheck.problems] in plain words.
     */
    private fun repairPack(savedIn: SavedPack): Pair<SavedPack, List<String>> {
        val fixes = mutableListOf<String>()
        var saved = savedIn

        val cleanName = PackCheck.sanitizeName(saved.name, "My Stickers")
        val cleanPublisher = PackCheck.sanitizeName(saved.publisher, "Sumit Rawat")
        if (cleanName != saved.name || cleanPublisher != saved.publisher) {
            saved = saved.copy(name = cleanName, publisher = cleanPublisher)
            fixes.add("Pack name cleaned up")
        }

        // Emoji tags, duplicate names and file extensions.
        val seen = mutableSetOf<String>()
        val stickers = saved.stickers.mapIndexed { index, sticker ->
            var fixed = sticker
            val emoji = PackCheck.sanitizeEmoji(sticker.emoji)
            if (emoji != sticker.emoji) {
                fixed = fixed.copy(emoji = emoji)
                fixes.add("Sticker ${index + 1}: emoji tag fixed")
            }
            if (!seen.add(fixed.file) ||
                !fixed.file.endsWith(".webp", ignoreCase = true)
            ) {
                val source = File(saved.dir, fixed.file)
                val newName = "sticker_fix_${System.currentTimeMillis()}_$index.webp"
                if (source.exists()) source.copyTo(File(saved.dir, newName), overwrite = true)
                seen.add(newName)
                fixed = fixed.copy(file = newName)
                fixes.add("Sticker ${index + 1}: file renamed")
            }
            fixed
        }
        if (stickers != saved.stickers) saved = saved.copy(stickers = stickers)

        // Each sticker file: resize, recompress, or convert between
        // still and animated so the whole pack is one kind.
        for ((index, sticker) in saved.stickers.withIndex()) {
            val file = File(saved.dir, sticker.file)
            if (!file.exists()) continue
            val bytes = file.readBytes()
            val info = PackCheck.inspectWebP(bytes)
            val maxBytes = if (saved.animated) {
                PackCheck.ANIMATED_MAX_BYTES
            } else {
                PackCheck.STATIC_MAX_BYTES
            }
            val needsFix = info.problem != null ||
                info.width != 512 || info.height != 512 ||
                bytes.size > maxBytes ||
                (saved.animated && !info.animated) ||
                (!saved.animated && info.animated) ||
                (info.animated && (info.frameCount < 2 ||
                    info.totalMs > PackCheck.MAX_ANIMATION_MS ||
                    info.minFrameMs in 1 until PackCheck.MIN_FRAME_MS))
            if (!needsFix) continue
            try {
                val fixedBytes = when {
                    saved.animated && info.animated && info.problem == null ->
                        PackCheck.rebuildAnimated(bytes, maxBytes)
                            ?: ImageConvert.toAnimatedSticker(bytes)
                    saved.animated -> ImageConvert.toAnimatedSticker(bytes)
                    else -> ImageConvert.toWhatsAppSticker(bytes)
                }
                file.writeBytes(fixedBytes)
                fixes.add("Sticker ${index + 1}: converted again to fit WhatsApp rules")
            } catch (e: Exception) {
                // Left as it is; PackCheck will name it in the error.
            }
        }

        // Tray icon must be a static 96x96 PNG under 50 KB. Older
        // packs used WebP, and some icons came out oversized.
        val tray = File(saved.dir, saved.trayIcon)
        val trayOk = saved.trayIcon.endsWith(".png", ignoreCase = true) &&
            tray.exists() && tray.length() <= PackCheck.TRAY_MAX_BYTES &&
            PackCheck.problems(saved.copy(stickers = saved.stickers.take(3)))
                .none { it.startsWith("Pack icon") }
        if (!trayOk) {
            val first = saved.stickers.firstOrNull()
            if (first != null) {
                try {
                    val firstBytes = File(saved.dir, first.file).readBytes()
                    File(saved.dir, "tray.png")
                        .writeBytes(ImageConvert.toTrayIcon(firstBytes))
                    if (saved.trayIcon != "tray.png") {
                        saved = saved.copy(trayIcon = "tray.png")
                    }
                    fixes.add("Pack icon rebuilt as 96x96 PNG")
                } catch (e: Exception) {
                    // PackCheck will report the icon problem.
                }
            }
        }

        if (fixes.isNotEmpty()) {
            saved = saved.copy(
                imageDataVersion = saved.id + "_" + System.currentTimeMillis()
            )
            PackStore.saveMetadata(saved.dir, saved)
        }
        return saved to fixes
    }

    private fun addToWhatsApp(savedIn: SavedPack, updating: Boolean = false) {
        if (busy) return
        busy = true
        pendingWhatsAppUpdate = updating
        pendingWhatsAppPackId = savedIn.id
        setStatus("Checking pack before sending to WhatsApp...")
        io.execute {
            val (saved, fixes) = try {
                repairPack(savedIn)
            } catch (e: Exception) {
                savedIn to emptyList()
            }
            val problems = PackCheck.problems(saved)
            runOnUiThread {
                busy = false
                if (problems.isNotEmpty()) {
                    val reason = problems.joinToString("\n")
                    logErrorText(
                        "WhatsApp pack check failed\n$reason\n\n" +
                            PackCheck.diagnostics(saved)
                    )
                    AlertDialog.Builder(this)
                        .setTitle("This pack cannot be added yet")
                        .setMessage(
                            reason + "\n\nFix the sticker above, or remove " +
                                "it from the pack and try again."
                        )
                        .setPositiveButton("OK", null)
                        .show()
                    setStatus(problems.first())
                    return@runOnUiThread
                }
                if (fixes.isNotEmpty()) {
                    setStatus("Pack repaired: ${fixes.joinToString("; ")}")
                }
                launchWhatsApp(saved)
            }
        }
    }

    private fun launchWhatsApp(saved: SavedPack) {
        // Prefer the main WhatsApp app, fall back to WhatsApp Business.
        val targetPackage = listOf("com.whatsapp", "com.whatsapp.w4b").firstOrNull { pkg ->
            val probe = Intent("com.whatsapp.intent.action.ENABLE_STICKER_PACK")
                .setPackage(pkg)
            packageManager.resolveActivity(probe, 0) != null
        }
        if (targetPackage == null) {
            toast("WhatsApp is not installed on this phone")
            setStatus("WhatsApp is not installed on this phone")
            return
        }
        val intent = Intent().apply {
            action = "com.whatsapp.intent.action.ENABLE_STICKER_PACK"
            setPackage(targetPackage)
            putExtra("sticker_pack_id", saved.id)
            putExtra("sticker_pack_authority", StickerContentProvider.AUTHORITY)
            putExtra("sticker_pack_name", saved.name)
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, ADD_PACK_REQUEST)
        } catch (e: ActivityNotFoundException) {
            logError(e)
            toast("WhatsApp is not installed on this phone")
        } catch (e: Exception) {
            logError(e)
            toast("Could not open WhatsApp: ${e.message}")
        }
    }

    @Deprecated("Plain Activity result, no AndroidX in this app")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != ADD_PACK_REQUEST) return
        // WhatsApp reports pack validation failures in this extra,
        // but often only as an internal code with no reason.
        val validationError = data?.getStringExtra("validation_error")
        val pack = pendingWhatsAppPackId?.let { PackStore.loadPack(this, it) }
        when {
            !validationError.isNullOrBlank() -> {
                val diagnostics = pack?.let { PackCheck.diagnostics(it) } ?: ""
                logErrorText(
                    "WhatsApp rejected the pack: $validationError\n\n$diagnostics"
                )
                setStatus("WhatsApp rejected the pack")
                // Try one automatic repair and offer a retry, instead
                // of leaving only a cryptic code on screen.
                if (pack != null) {
                    io.execute {
                        val (repaired, fixes) = repairPack(pack)
                        val problems = PackCheck.problems(repaired)
                        runOnUiThread {
                            val message = when {
                                problems.isNotEmpty() ->
                                    "WhatsApp rejected this pack. StickShift " +
                                        "found:\n" + problems.joinToString("\n")
                                fixes.isNotEmpty() ->
                                    "WhatsApp rejected this pack, so StickShift " +
                                        "repaired it:\n" +
                                        fixes.joinToString("\n") { "- $it" } +
                                        "\n\nTry adding it again."
                                else ->
                                    "WhatsApp rejected this pack without giving " +
                                        "a reason, and StickShift found nothing " +
                                        "wrong with it. This can happen when " +
                                        "WhatsApp already has an older copy of " +
                                        "the pack. Creating the pack again " +
                                        "usually fixes it. The full check is in " +
                                        "Last error, with Copy and Save options."
                            }
                            AlertDialog.Builder(this)
                                .setTitle("WhatsApp rejected the pack")
                                .setMessage(message)
                                .setPositiveButton(
                                    if (problems.isEmpty()) "Try again" else "OK"
                                ) { _, _ ->
                                    if (problems.isEmpty()) {
                                        addToWhatsApp(
                                            repaired,
                                            updating = pendingWhatsAppUpdate
                                        )
                                    }
                                }
                                .setNegativeButton("Close", null)
                                .show()
                        }
                    }
                } else {
                    toast("WhatsApp rejected the pack")
                }
            }
            resultCode == RESULT_OK -> {
                val message = if (pendingWhatsAppUpdate) {
                    "Pack updated in WhatsApp"
                } else {
                    "Pack added to WhatsApp"
                }
                toast(message)
                setStatus(message)
            }
            else -> setStatus(
                if (pendingWhatsAppUpdate) "Pack was not updated in WhatsApp"
                else "Pack was not added to WhatsApp"
            )
        }
        if (validationError.isNullOrBlank()) {
            pendingWhatsAppUpdate = false
            pendingWhatsAppPackId = null
        }
    }


    // ---------- Grid ----------

    private inner class StickerAdapter : BaseAdapter() {
        override fun getCount(): Int = library.size
        override fun getItem(position: Int): Any? = library.getOrNull(position)
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val sticker = library[position]
            val order = selected.indexOf(sticker.uniqueId)
            val markedForDelete = deleteMode && deleteSelected.contains(sticker.uniqueId)
            val tile = FrameLayout(this@MainActivity).apply {
                background = rounded(
                    when {
                        position == dragPosition -> palette.tileDrag
                        markedForDelete -> palette.tileSelected
                        !deleteMode && order >= 0 -> palette.tileSelected
                        else -> palette.card
                    }
                )
                layoutParams = android.widget.AbsListView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(84)
                )
            }
            val image = ImageView(this@MainActivity).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                setPadding(dp(6), dp(6), dp(6), dp(6))
                alpha = if (sticker.isSelectable) 1f else 0.45f
                thumbs[sticker.uniqueId]?.let { setImageBitmap(it) }
            }
            tile.addView(image, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            ))
            if (markedForDelete) {
                tile.addView(TextView(this@MainActivity).apply {
                    text = "✓"
                    textSize = 13f
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(0xFF06281A.toInt())
                    background = rounded(0xFF25D366.toInt(), 10)
                    setPadding(dp(7), dp(1), dp(7), dp(1))
                }, FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP or Gravity.START
                ).apply { leftMargin = dp(5); topMargin = dp(5) })
            } else if (!deleteMode && order >= 0) {
                // The number is the sticker's place in the pack.
                tile.addView(TextView(this@MainActivity).apply {
                    text = "${order + 1}"
                    textSize = 13f
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(0xFF06281A.toInt())
                    background = rounded(0xFF25D366.toInt(), 10)
                    setPadding(dp(7), dp(1), dp(7), dp(1))
                }, FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP or Gravity.START
                ).apply { leftMargin = dp(5); topMargin = dp(5) })
            }
            // X in the top corner removes the sticker, like the
            // corner button on Telegram's sticker grid. Hidden in
            // batch delete mode, where taps mark stickers instead.
            if (!deleteMode) tile.addView(TextView(this@MainActivity).apply {
                text = "✕"
                textSize = 13f
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(0xB3000000.toInt())
                }
                contentDescription = "Remove sticker"
                setOnClickListener { confirmDeleteSticker(sticker) }
            }, FrameLayout.LayoutParams(dp(30), dp(30), Gravity.TOP or Gravity.END)
                .apply { rightMargin = dp(4); topMargin = dp(4) })
            if (!sticker.isStatic) {
                tile.addView(TextView(this@MainActivity).apply {
                    text = if (sticker.type == "video") "VIDEO" else "ANIM"
                    textSize = 9f
                    setTextColor(Color.WHITE)
                    background = rounded(0xFF1A1A1A.toInt(), 6)
                    setPadding(dp(5), dp(2), dp(5), dp(2))
                }, FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                ).apply { bottomMargin = dp(5) })
            }
            return tile
        }
    }

    // ---------- Crash log ----------

    private fun crashFile(): File = File(filesDir, "last-crash.txt")

    private fun installCrashLog() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                crashFile().writeText(error.stackTraceToString())
            } catch (e: Exception) {
                // Nothing sensible left to do here.
            }
            previous?.uncaughtException(thread, error)
        }
    }

    private fun logError(error: Exception) {
        logErrorText(error.stackTraceToString())
    }

    private fun logErrorText(text: String) {
        try {
            crashFile().writeText(text)
        } catch (e: Exception) {
            // Ignore, the status line already shows the message.
        }
    }

    private fun showLastError() {
        val text = if (crashFile().exists()) crashFile().readText() else "No errors recorded."
        val body = TextView(this).apply {
            this.text = text
            textSize = 13f
            setTextColor(palette.text)
            setTextIsSelectable(true)
            setPadding(dp(20), dp(12), dp(20), dp(12))
        }
        val scroll = ScrollView(this).apply { addView(body) }
        AlertDialog.Builder(this)
            .setTitle("Last error")
            .setView(scroll)
            .setPositiveButton("Copy log") { _, _ ->
                val clipboard =
                    getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("StickShift log", text))
                toast("Log copied")
            }
            .setNeutralButton("Save to Downloads") { _, _ ->
                saveLogToDownloads(text)
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun saveLogToDownloads(text: String) {
        val fileName = "stickshift-log-" + System.currentTimeMillis() + ".txt"
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                    put(
                        MediaStore.Downloads.RELATIVE_PATH,
                        Environment.DIRECTORY_DOWNLOADS
                    )
                }
                val uri = contentResolver.insert(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI, values
                ) ?: throw IllegalStateException("Could not create the file")
                contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(text.toByteArray())
                } ?: throw IllegalStateException("Could not write the file")
                toast("Saved to Downloads: $fileName")
            } else {
                // Older Android needs a storage permission for the
                // shared Downloads folder, so save in the app folder.
                val dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                    ?: filesDir
                File(dir, fileName).writeText(text)
                toast("Saved: ${File(dir, fileName).absolutePath}")
            }
        } catch (e: Exception) {
            logError(e)
            toast("Could not save the log: ${e.message}")
        }
    }
}
