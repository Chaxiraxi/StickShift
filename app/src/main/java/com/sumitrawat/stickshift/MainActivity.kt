package com.sumitrawat.stickshift

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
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

    private val prefs by lazy { getSharedPreferences("stickshift", MODE_PRIVATE) }
    private val io = Executors.newFixedThreadPool(4)

    private lateinit var tokenInput: EditText
    private lateinit var linkInput: EditText
    private lateinit var packNameInput: EditText
    private lateinit var statusText: TextView
    private lateinit var countText: TextView
    private lateinit var grid: GridView
    private lateinit var adapter: StickerAdapter

    private var pack: TgPack? = null
    private val selected = mutableSetOf<Int>()
    private val thumbs = mutableMapOf<Int, Bitmap>()
    private var busy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installCrashLog()
        buildUi()
        tokenInput.setText(prefs.getString("bot_token", ""))
    }

    // ---------- UI ----------

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun rounded(color: Int, radius: Int = 12): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
        }

    private fun label(text: String, size: Float = 14f, color: Int = 0xFFB8C2CC.toInt()): TextView =
        TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(color)
        }

    private fun input(hint: String, password: Boolean = false): EditText =
        EditText(this).apply {
            this.hint = hint
            setHintTextColor(0xFF6B7683.toInt())
            setTextColor(Color.WHITE)
            textSize = 15f
            background = rounded(0xFF1B222B.toInt())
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
            setTextColor(if (primary) 0xFF06281A.toInt() else Color.WHITE)
            background = rounded(if (primary) 0xFF25D366.toInt() else 0xFF232D38.toInt())
            stateListAnimator = null
        }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(14))
            setBackgroundColor(0xFF101418.toInt())
        }

        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        header.addView(TextView(this).apply {
            text = "StickShift"
            textSize = 26f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.WHITE)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(button("My packs").apply {
            setOnClickListener { showSavedPacks() }
        })
        root.addView(header)
        root.addView(label("Telegram sticker packs, shifted to WhatsApp", 14f).apply {
            setPadding(0, dp(2), 0, dp(16))
        })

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

        root.addView(label("Telegram sticker pack link"))
        linkInput = input("https://t.me/addstickers/PackName")
        root.addView(linkInput, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(6) })

        root.addView(button("Fetch pack", primary = true).apply {
            setOnClickListener { fetchPack() }
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(10) })

        statusText = label("", 14f, 0xFF8FE3B0.toInt()).apply { setPadding(0, dp(10), 0, 0) }
        root.addView(statusText)

        val selectRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, dp(8))
        }
        countText = label("No pack loaded", 14f, Color.WHITE)
        selectRow.addView(
            countText,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        selectRow.addView(button("Select all").apply {
            setOnClickListener {
                pack?.stickers?.forEachIndexed { index, sticker ->
                    if (sticker.isStatic) selected.add(index)
                }
                refreshSelection()
            }
        })
        selectRow.addView(button("Clear").apply {
            setOnClickListener {
                selected.clear()
                refreshSelection()
            }
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { leftMargin = dp(8) })
        root.addView(selectRow)

        adapter = StickerAdapter()
        grid = GridView(this).apply {
            numColumns = 4
            horizontalSpacing = dp(8)
            verticalSpacing = dp(8)
            this.adapter = this@MainActivity.adapter
            setOnItemClickListener { _, _, position, _ ->
                val sticker = pack?.stickers?.getOrNull(position) ?: return@setOnItemClickListener
                if (!sticker.isStatic) {
                    toast("Animated and video stickers are not supported yet")
                    return@setOnItemClickListener
                }
                if (selected.contains(position)) selected.remove(position)
                else selected.add(position)
                refreshSelection()
            }
        }
        root.addView(grid, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        root.addView(label("WhatsApp pack name").apply { setPadding(0, dp(12), 0, 0) })
        packNameInput = input("Pack name")
        root.addView(packNameInput, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(6) })

        root.addView(button("Create WhatsApp pack", primary = true).apply {
            setOnClickListener { createPacks() }
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(10) })

        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, 0)
        }
        footer.addView(label("StickShift v1.0 by Sumit Rawat", 12f),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        footer.addView(TextView(this).apply {
            text = "Last error"
            textSize = 12f
            setTextColor(0xFF6B7683.toInt())
            setPadding(dp(8), dp(4), dp(8), dp(4))
            setOnClickListener { showLastError() }
        })
        root.addView(footer)

        setContentView(root)
    }

    private fun toast(message: String) =
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    private fun setStatus(message: String) {
        statusText.text = message
    }

    private fun refreshSelection() {
        val total = pack?.stickers?.count { it.isStatic } ?: 0
        countText.text = if (pack == null) "No pack loaded"
        else "${selected.size} of $total static stickers selected"
        adapter.notifyDataSetChanged()
    }

    // ---------- Fetch ----------

    private fun fetchPack() {
        if (busy) return
        val token = tokenInput.text.toString().trim()
        if (token.isEmpty()) {
            toast("Add your bot token first")
            return
        }
        prefs.edit().putString("bot_token", token).apply()
        val packName = TelegramApi.parsePackName(linkInput.text.toString())
        if (packName == null) {
            toast("That does not look like a sticker pack link")
            return
        }
        busy = true
        setStatus("Fetching pack...")
        io.execute {
            try {
                val fetched = TelegramApi.fetchPack(token, packName)
                runOnUiThread {
                    pack = fetched
                    selected.clear()
                    thumbs.clear()
                    fetched.stickers.forEachIndexed { index, sticker ->
                        if (sticker.isStatic) selected.add(index)
                    }
                    packNameInput.setText(fetched.title)
                    val animated = fetched.stickers.count { !it.isStatic }
                    setStatus(
                        "${fetched.title}: ${fetched.stickers.size} stickers" +
                            if (animated > 0) " ($animated animated/video, not supported yet)" else ""
                    )
                    refreshSelection()
                    loadThumbnails(token, fetched)
                    busy = false
                }
            } catch (e: Exception) {
                logError(e)
                runOnUiThread {
                    setStatus(e.message ?: "Could not fetch the pack")
                    busy = false
                }
            }
        }
    }

    private fun loadThumbnails(token: String, fetched: TgPack) {
        fetched.stickers.forEachIndexed { index, sticker ->
            io.execute {
                try {
                    val fileId = if (sticker.isStatic) sticker.fileId
                    else sticker.thumbFileId ?: return@execute
                    val bytes = TelegramApi.downloadFile(token, fileId)
                    val bitmap = ImageConvert.thumbnail(bytes) ?: return@execute
                    runOnUiThread {
                        if (pack === fetched) {
                            thumbs[index] = bitmap
                            adapter.notifyDataSetChanged()
                        }
                    }
                } catch (e: Exception) {
                    // A missing thumbnail only leaves a blank tile.
                }
            }
        }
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
        val current = pack ?: run {
            toast("Fetch a pack first")
            return
        }
        val token = tokenInput.text.toString().trim()
        val chosen = selected.sorted().map { current.stickers[it] }
        if (chosen.size < 3) {
            toast("Select at least 3 stickers. WhatsApp packs need 3 or more")
            return
        }
        val baseName = packNameInput.text.toString().trim().ifBlank { current.title }
        busy = true
        setStatus("Converting ${chosen.size} stickers...")
        io.execute {
            try {
                val sizes = chunkSizes(chosen.size)
                val created = mutableListOf<SavedPack>()
                var offset = 0
                sizes.forEachIndexed { groupIndex, size ->
                    val group = chosen.subList(offset, offset + size)
                    offset += size
                    val name = if (sizes.size == 1) baseName else "$baseName ${groupIndex + 1}"
                    val id = "pack_${System.currentTimeMillis()}_$groupIndex"
                    val dir = PackStore.newPackDir(this, id)
                    val files = mutableListOf<Pair<String, String>>()
                    group.forEachIndexed { i, sticker ->
                        val raw = TelegramApi.downloadFile(token, sticker.fileId)
                        val fileName = "sticker_$i.webp"
                        File(dir, fileName).writeBytes(ImageConvert.toWhatsAppSticker(raw))
                        files.add(fileName to sticker.emoji)
                        val done = created.sumOf { it.stickers.size } + i + 1
                        runOnUiThread { setStatus("Converting $done of ${chosen.size}...") }
                    }
                    val firstRaw = TelegramApi.downloadFile(token, group.first().fileId)
                    File(dir, "tray.webp").writeBytes(ImageConvert.toTrayIcon(firstRaw))
                    val saved = SavedPack(
                        id = id,
                        name = name,
                        publisher = "Sumit Rawat",
                        trayIcon = "tray.webp",
                        stickers = files,
                        dir = dir
                    )
                    PackStore.saveMetadata(dir, saved)
                    created.add(saved)
                }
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
                }
            }
        }
    }

    // ---------- Saved packs ----------

    private fun showSavedPacks() {
        val packs = PackStore.loadPacks(this)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(8))
        }
        if (packs.isEmpty()) {
            container.addView(label("No packs yet. Fetch a Telegram pack and create one."))
        }
        var dialog: AlertDialog? = null
        for (saved in packs) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = rounded(0xFF1B222B.toInt())
                setPadding(dp(14), dp(12), dp(14), dp(12))
            }
            row.addView(TextView(this).apply {
                text = saved.name
                textSize = 16f
                setTextColor(Color.WHITE)
            })
            row.addView(label("${saved.stickers.size} stickers", 13f))
            val actions = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(10), 0, 0)
            }
            actions.addView(button("Add to WhatsApp", primary = true).apply {
                setOnClickListener { addToWhatsApp(saved) }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            actions.addView(button("Delete").apply {
                setOnClickListener {
                    PackStore.deletePack(this@MainActivity, saved.id)
                    dialog?.dismiss()
                    showSavedPacks()
                }
            }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { leftMargin = dp(8) })
            row.addView(actions)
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

    private fun addToWhatsApp(saved: SavedPack) {
        val intent = Intent().apply {
            action = "com.whatsapp.intent.action.ENABLE_STICKER_PACK"
            putExtra("sticker_pack_id", saved.id)
            putExtra("sticker_pack_authority", StickerContentProvider.AUTHORITY)
            putExtra("sticker_pack_name", saved.name)
        }
        try {
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            toast("WhatsApp is not installed on this phone")
        }
    }

    // ---------- Grid ----------

    private inner class StickerAdapter : BaseAdapter() {
        override fun getCount(): Int = pack?.stickers?.size ?: 0
        override fun getItem(position: Int): Any? = pack?.stickers?.getOrNull(position)
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val sticker = pack!!.stickers[position]
            val tile = FrameLayout(this@MainActivity).apply {
                background = rounded(
                    if (selected.contains(position)) 0xFF14532D.toInt() else 0xFF1B222B.toInt()
                )
                layoutParams = android.widget.AbsListView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(84)
                )
            }
            val image = ImageView(this@MainActivity).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                setPadding(dp(6), dp(6), dp(6), dp(6))
                alpha = if (sticker.isStatic) 1f else 0.45f
                thumbs[position]?.let { setImageBitmap(it) }
            }
            tile.addView(image, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            ))
            if (selected.contains(position)) {
                tile.addView(TextView(this@MainActivity).apply {
                    text = "✓"
                    textSize = 16f
                    setTextColor(0xFF25D366.toInt())
                    setPadding(dp(6), dp(2), 0, 0)
                })
            }
            if (!sticker.isStatic) {
                tile.addView(TextView(this@MainActivity).apply {
                    text = if (sticker.isVideo) "VIDEO" else "ANIM"
                    textSize = 9f
                    setTextColor(Color.WHITE)
                    background = rounded(0xFF374151.toInt(), 6)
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
        try {
            crashFile().writeText(error.stackTraceToString())
        } catch (e: Exception) {
            // Ignore, the status line already shows the message.
        }
    }

    private fun showLastError() {
        val text = if (crashFile().exists()) crashFile().readText() else "No errors recorded."
        AlertDialog.Builder(this)
            .setTitle("Last error")
            .setMessage(text.take(4000))
            .setPositiveButton("OK", null)
            .show()
    }
}
