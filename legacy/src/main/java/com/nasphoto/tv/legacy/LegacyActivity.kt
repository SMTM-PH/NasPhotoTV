/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.legacy

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.AbsListView
import android.widget.AdapterView
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.concurrent.Executors

/** 兼容版只用系统控件。页面请求在单线程中串行，返回或换号会使旧回调失效。 */
class LegacyActivity : Activity() {
    private val t by lazy { LegacyTheme(this) }
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var revision = 0
    private var nas: LegacyNas? = null
    private var images: LegacyImages? = null
    private var video: LegacyVideo? = null
    private var viewing = false
    private var autoplay = false
    private var current: Page? = null
    private var selected = 0
    // 翻页记录只保留原始偏移、焦点和 ID，避免旧电视常驻整本相册的标题及地址。
    private data class Visited(val offset: Int, val focus: Int, val ids: LongArray)
    private val history = mutableListOf<Visited>()
    private var parent: Page? = null
    private var parentSelected = 0
    private var parentHistory = emptyList<Visited>()
    private val nextSlide = Runnable { advance(1) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
            WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        // 回收上次异常退出时未删除的私有图片临时文件。
        worker.execute {
            cacheDir.listFiles()?.filter { it.name.startsWith("nas_image_") && it.name.endsWith(".tmp") }
                ?.forEach { it.delete() }
        }
        signIn()
    }

    private fun reset() {
        revision++
        stopViewing()
        images?.close()
        images = null
        nas?.close()
        nas = null
        current = null
        parent = null
        history.clear()
        parentHistory = emptyList()
    }

    private fun root() = t.row(true).apply {
        setBackgroundColor(t.stage)
        setPadding(t.padding, t.space, t.padding, t.space)
    }

    private fun entry(hint: String, secret: Boolean = false) = EditText(this).apply {
        this.hint = hint
        setTextColor(t.ink)
        setHintTextColor(t.muted)
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, t.dp(18).toFloat())
        setSingleLine(true)
        inputType = InputType.TYPE_CLASS_TEXT or if (secret) InputType.TYPE_TEXT_VARIATION_PASSWORD
            else InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        setPadding(t.space, t.xs, t.space, t.xs)
        isSaveEnabled = false
        t.highlight(this, false, true)
        setOnFocusChangeListener { v, focus -> t.highlight(v, focus, true) }
        // 已填内容的 EditText 会把第一次上下键用于移动光标。遥控器上下始终切换字段。
        setOnKeyListener { v, key, event ->
            val direction = when (key) {
                KeyEvent.KEYCODE_DPAD_UP -> View.FOCUS_UP
                KeyEvent.KEYCODE_DPAD_DOWN -> View.FOCUS_DOWN
                else -> return@setOnKeyListener false
            }
            if (event.action == KeyEvent.ACTION_DOWN) v.focusSearch(direction)?.requestFocus()
            true
        }
    }

    private fun signIn(notice: String? = null) {
        reset()
        val prefs = getSharedPreferences("connection", MODE_PRIVATE)
        val form = root()
        val address = entry("NAS 地址").apply { setText(prefs.getString("address", "")) }
        val account = entry("飞牛账号").apply { setText(prefs.getString("account", "")) }
        val password = entry("密码", true)
        val gate = entry("访问码（选填）", true)
        val status = t.label(notice ?: "输入主机名或 IP，默认使用 HTTPS 5667。也可以填写完整地址。").apply {
            setTextColor(t.muted)
        }
        val code = entry("6 位动态码").apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            visibility = View.GONE
        }
        val fields = listOf(address, account, password, gate)
        lateinit var submit: TextView
        fun busy(enabled: Boolean) {
            submit.isEnabled = !enabled
            for (field in fields) field.isEnabled = !enabled && code.visibility != View.VISIBLE
            code.isEnabled = !enabled
            if (enabled) status.text = "正在连接飞牛 NAS…"
        }
        fun authenticate(client: LegacyNas, otp: String? = null) {
            busy(true)
            val ticket = ++revision
            worker.execute {
                val error = try {
                    if (otp == null) client.login() else client.verify(otp)
                    null
                } catch (e: Exception) { e }
                main.post {
                    if (ticket != revision) return@post
                    busy(false)
                    when (error) {
                        null -> {
                            prefs.edit().putString("address", address.text.toString().trim())
                                .putString("account", account.text.toString().trim()).apply()
                            password.text.clear()
                            gate.text.clear()
                            images = LegacyImages(applicationContext, client)
                            navigate(Shelf(Section.GALLERY))
                        }
                        is NeedCode -> {
                            fields.forEach { it.visibility = View.GONE }
                            code.visibility = View.VISIBLE
                            status.text = error.message
                            submit.text = "验证并进入"
                            code.requestFocus()
                        }
                        is CertificateChanged -> {
                            status.text = error.message
                            AlertDialog.Builder(this).setTitle("请核对 NAS 的新证书指纹")
                                .setMessage(error.fingerprint)
                                .setNegativeButton("取消", null)
                                .setPositiveButton("已核对，重新连接") { _, _ ->
                                    client.acceptCertificate(error.fingerprint)
                                    authenticate(client)
                                }.show()
                        }
                        else -> {
                            status.text = if (error is NasFailure) error.message else "连接失败，请检查 NAS 地址与网络"
                            submit.requestFocus()
                        }
                    }
                }
            }
        }
        submit = t.button("连接并进入图库", true) {
            if (code.visibility == View.VISIBLE) {
                nas?.let { authenticate(it, code.text.toString().trim()) }
            } else if (address.text.isBlank() || account.text.isBlank() || password.text.isEmpty()) {
                status.text = "请填写 NAS 地址、账号和密码"
            } else try {
                nas?.close()
                val client = LegacyNas(applicationContext, address.text.toString(), account.text.toString().trim(),
                    password.text.toString(), gate.text.toString())
                nas = client
                authenticate(client)
            } catch (e: NasFailure) {
                status.text = e.message
            }
        }
        val box = t.row(true)
        box.addView(t.label("连接飞牛相册", 30), t.fill, t.dp(64))
        box.addView(status, t.fill, t.height)
        for (field in fields + code) {
            box.addView(field, LinearLayout.LayoutParams(t.fill, t.height).apply { bottomMargin = t.xs })
        }
        box.addView(submit, t.fill, t.height)
        form.addView(box, t.dp(650), t.wrap)
        val scroll = ScrollView(this).apply {
            setFillViewport(true)
            setBackgroundColor(t.stage)
            addView(form, t.fill, t.wrap)
        }
        setContentView(scroll)
        address.requestFocus()
    }

    private fun navigate(shelf: Shelf, child: Boolean = false) {
        parent = if (child) current else null
        parentSelected = selected
        parentHistory = if (child) history.toList() else emptyList()
        history.clear()
        load(shelf, 0, 0)
    }

    private fun load(shelf: Shelf, offset: Int, focus: Int) {
        val client = nas ?: return
        val ticket = ++revision
        images?.clearPage()
        current = null
        val root = root()
        val status = t.label("正在读取${shelf.title}…", 22)
        root.addView(status, t.wrap, t.height)
        setContentView(root)
        val visited = history.toList()
        worker.execute {
            val previous = hashSetOf<Long>()
            visited.forEach { entry -> entry.ids.forEach { previous.add(it) } }
            val result = runCatching { LegacyLibrary(client::get).read(shelf, offset, previous) }
            main.post {
                if (ticket != revision) return@post
                result.onSuccess { display(it, focus) }.onFailure { error ->
                    if (error is NeedCode || error is CertificateChanged || error is AlbumUnavailable) {
                        // 清除列表、缩略图及账号会话，避免返回时恢复已经撤权的父页封面。
                        signIn(if (error is AlbumUnavailable) error.message else "请重新登录以验证连接")
                        return@onFailure
                    }
                    status.text = if (error is NasFailure) error.message else "暂时无法读取，请检查网络"
                    val retry = t.button("重试") { load(shelf, offset, focus) }
                    root.addView(retry, t.dp(240), t.height)
                    if (history.isNotEmpty()) {
                        root.addView(t.button("上一页") { previousPage(shelf) }, t.dp(240), t.height)
                    }
                    root.addView(t.button("返回登录") { signIn() }, t.dp(240), t.height)
                    retry.requestFocus()
                }
            }
        }
    }

    private fun previousPage(shelf: Shelf) {
        val entry = history.removeAt(history.lastIndex)
        load(shelf, entry.offset, entry.focus)
    }

    private fun display(page: Page, focus: Int) {
        stopViewing()
        images?.clearPage()
        current = page
        selected = focus.coerceIn(0, maxOf(0, page.tiles.lastIndex))
        val root = root().apply { setClipChildren(true) }
        val bar = t.row()
        fun action(text: String, chosen: Boolean = false, onClick: () -> Unit): TextView {
            val button = t.button(text, chosen, onClick)
            bar.addView(button, LinearLayout.LayoutParams(0, t.height, 1f).apply {
                leftMargin = t.xs / 2
                rightMargin = t.xs / 2
            })
            return button
        }
        for (section in listOf(Section.GALLERY, Section.YEARS, Section.PERSONAL, Section.SHARED)) {
            action(section.title, section == page.shelf.section) { navigate(Shelf(section)) }
        }
        val prev = if (history.isNotEmpty()) action("上一页") {
            previousPage(page.shelf)
        } else null
        page.next?.let { next ->
            action("下一页") {
                history.add(Visited(page.offset, selected, LongArray(page.tiles.size) { page.tiles[it].id }))
                load(page.shelf, next, 0)
            }
        }
        if (page.tiles.any { it.child == null && !it.video }) action("放映") {
            val first = page.tiles.indices.first { !page.tiles[it].video }
            showPhoto(first, true)
        }
        action("退出账号") { signIn() }
        root.addView(bar, t.fill, t.height)
        val title = if (page.tiles.isEmpty()) "暂无内容" else "第 ${history.size + 1} 页"
        root.addView(t.label("${page.shelf.title}    ·    $title", 20), t.fill, t.height)
        val grid = GridView(this).apply {
            numColumns = 4
            setVerticalSpacing(t.space)
            setHorizontalSpacing(t.space)
            setPadding(t.xs, t.xs, t.xs, t.xs)
            setClipToPadding(false)
            setSelector(ColorDrawable(Color.TRANSPARENT))
            adapter = Tiles(page.tiles)
            onItemClickListener = AdapterView.OnItemClickListener { _, _, position, _ ->
                selected = position
                val tile = page.tiles[position]
                when {
                    tile.child != null -> navigate(tile.child, true)
                    tile.video -> showVideo(tile.full)
                    else -> showPhoto(position, false)
                }
            }
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onNothingSelected(parent: AdapterView<*>?) = refreshFocus()
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    selected = position
                    refreshFocus()
                }
                private fun refreshFocus() = focusTiles(this@apply)
            }
            setOnFocusChangeListener { _, _ -> focusTiles(this) }
        }
        root.addView(grid, LinearLayout.LayoutParams(t.fill, 0, 1f))
        root.addView(t.label("方向键 移动     确认 打开     上移到菜单可翻页     返回 上一级", 13).apply {
            setTextColor(t.muted)
        }, t.fill, t.dp(28))
        setContentView(root)
        if (page.tiles.isNotEmpty()) {
            grid.requestFocus()
            grid.setSelection(focus.coerceIn(0, page.tiles.lastIndex))
            grid.post { focusTiles(grid) }
        } else (prev ?: bar.getChildAt(0)).requestFocus()
    }

    private fun focusTiles(grid: GridView) {
        for (i in 0 until grid.childCount) {
            t.highlight(grid.getChildAt(i), grid.hasFocus() && i + grid.firstVisiblePosition == grid.selectedItemPosition, true)
        }
    }

    private inner class Tiles(private val entries: List<Tile>) : BaseAdapter() {
        override fun getCount() = entries.size
        override fun getItem(position: Int) = entries[position]
        override fun getItemId(position: Int) = entries[position].id
        override fun getView(position: Int, recycled: View?, parent: ViewGroup): View {
            val item = entries[position]
            val box = recycled as? LinearLayout ?: t.row(true).apply {
                layoutParams = AbsListView.LayoutParams(t.fill, t.dp(116))
                setClipChildren(true)
                setPadding(t.xs, t.xs, t.xs, t.xs)
                addView(ImageView(this@LegacyActivity).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                }, LinearLayout.LayoutParams(t.fill, 0, 1f))
                addView(t.label(""), t.fill, t.dp(26))
            }
            val image = box.getChildAt(0) as ImageView
            val caption = box.getChildAt(1) as TextView
            caption.text = if (item.video) "▶  ${item.title}" else item.title
            box.contentDescription = caption.text
            image.visibility = if (item.thumb.isEmpty()) View.GONE else View.VISIBLE
            if (item.thumb.isNotEmpty() && image.tag != item.thumb) images?.load(image, item.thumb)
            t.highlight(box, parent.hasFocus() && selected == position, true)
            return box
        }
    }

    private fun stopViewing() {
        viewing = false
        autoplay = false
        main.removeCallbacks(nextSlide)
        video?.close()
        video = null
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun showVideo(path: String) {
        val client = nas ?: return
        images?.clearPage()
        val player = LegacyVideo(this, client, path) { returnToGrid() }
        video = player
        player.show()
    }

    private fun showPhoto(index: Int, play: Boolean) {
        val page = current ?: return
        selected = index
        val tile = page.tiles[index]
        viewing = true
        autoplay = play
        main.removeCallbacks(nextSlide)
        images?.clearPage()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val root = FrameLayout(this).apply { setBackgroundColor(t.stage) }
        val image = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = tile.title
        }
        val status = t.label("正在读取照片…").apply {
            gravity = Gravity.CENTER
            setBackgroundColor(t.stage)
        }
        root.addView(image, t.fill, t.fill)
        root.addView(status, FrameLayout.LayoutParams(t.fill, t.dp(32), Gravity.BOTTOM))
        setContentView(root)
        fun loaded(ok: Boolean) {
            if (ok) {
                status.text = "${tile.title}    ${index + 1} / ${page.tiles.size}     左右切换    确认放映"
                if (autoplay) status.visibility = View.GONE
            } else status.text = "照片无法显示，按左右键切换或返回"
            if (autoplay) main.postDelayed(nextSlide, if (ok) 6000L else 2000L)
        }
        images?.load(image, tile.full, true) { ok ->
            if (!ok && tile.thumb != tile.full) images?.load(image, tile.thumb, true, ::loaded)
            else loaded(ok)
        }
    }

    private fun advance(step: Int) {
        val items = current?.tiles ?: return
        var index = selected
        repeat(items.size) {
            index = (index + step + items.size) % items.size
            if (!items[index].video) {
                showPhoto(index, autoplay)
                return
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (viewing) when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> { advance(-1); return true }
            KeyEvent.KEYCODE_DPAD_RIGHT -> { advance(1); return true }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                if (event.repeatCount == 0) showPhoto(selected, !autoplay)
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun returnToGrid() {
        current?.let { display(it, selected) }
    }

    @Deprecated("Compatibility with Android 4 hardware back key")
    override fun onBackPressed() {
        when {
            viewing || video != null -> returnToGrid()
            parent != null -> {
                revision++
                history.clear()
                history.addAll(parentHistory)
                val back = parent!!
                parent = null
                display(back, parentSelected)
            }
            nas != null -> signIn()
            else -> finish()
        }
    }

    override fun onStop() {
        if (viewing || video != null) returnToGrid()
        super.onStop()
    }

    override fun onDestroy() {
        reset()
        worker.shutdownNow()
        super.onDestroy()
    }
}
