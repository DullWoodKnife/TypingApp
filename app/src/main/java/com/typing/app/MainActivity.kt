package com.typing.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.util.TypedValue
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.SoundPool
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.Spanned
import android.text.TextWatcher
import android.util.JsonReader
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.appcompat.app.AlertDialog
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileWriter
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader

class MainActivity : AppCompatActivity() {

    // Data
    private var appData = JSONObject()
    private var currentContentId = ""
    // 普通/限时练习上次选择的内容 id（与五笔专项互不影响，退出专项后回到该内容）
    private var normalContentId = ""
    private var practiceMode = "normal"
    private var userInput = ""
    private var isRunning = false
    private var isFinished = false
    // 是否已进入输入模式：进入练习页默认 false（阅读态），
    // 只有点击提示行「点击此地即开始输入」才置为 true 并弹出软键盘。
    private var inputModeActive = false
    private var isComposing = false
    private var isExportingHanzi = false

    // Activity Result Launcher for wordbook export
    private lateinit var createWordbookLauncher: androidx.activity.result.ActivityResultLauncher<String>
    private var startTime = 0L
    private var elapsed = 0
    private var editId: String? = null
    private var selectMode = false
    private var modalCallback: (() -> Unit)? = null

    // Timer & cursor
    private val handler = Handler(Looper.getMainLooper())
    private var timerRunnable: Runnable? = null
    private var cursorVisible = true
    // 计时器颜色常量：定时器每 200ms 触发一次，原先每次都 Color.parseColor(String)，
    // 属于纯重复解析开销，这里提取为字段只解析一次。
    private val colorStatTimeWarn = Color.parseColor("#E65C53")
    private val colorStatTimeNormal = Color.parseColor("#CC000000")
    private val cursorRunnable = object : Runnable {
        override fun run() {
            cursorVisible = !cursorVisible
            // 光标闪烁只影响光标本身：直接通知视图重绘，不再走 updateTextDisplay
            // 整条刷新链（重算提示/字数/统计/自动滚动）。否则每 500ms 一次的全量刷新
            // 会与逐键输入抢占主线程，外接键盘连续输入时表现为明显上屏卡顿。
            if (::typingTextView.isInitialized) {
                typingTextView.setCursorVisibleOnly(cursorVisible)
            }
            handler.postDelayed(this, 500)
        }
    }

    // Views - pages
    private lateinit var pageHome: View
    private lateinit var pagePractice: View
    private lateinit var pageContentList: View
    private lateinit var pageContentEdit: View
    private lateinit var pageContentDetail: View
    private lateinit var pageRecords: View
    private lateinit var pageChallenge: View
    private lateinit var pageSettings: View
    private lateinit var modalOverlay: FrameLayout

    // Practice views
    private lateinit var statTime: TextView
    private lateinit var statProgress: TextView
    private lateinit var statSpeed: TextView
    private lateinit var statAcc: TextView
    private lateinit var practiceHint: TextView
    // 练习内容字数（“正在输入…”左侧）
    private lateinit var charCount: TextView
    private lateinit var wubiHint: TextView
    // 光标处汉字的拆解过程（拼音 → 五笔 → 拆解）
    private lateinit var wubiDetail: TextView
    private lateinit var dictHint: TextView
    private lateinit var dictHintScroll: ScrollView
    private lateinit var practicePageTitle: TextView
    private lateinit var practiceHeader: View
    private lateinit var practiceStats: View
    private lateinit var practiceHintRow: View
    private lateinit var statTimeLabel: TextView
    private lateinit var statProgressLabel: TextView
    private lateinit var statSpeedLabel: TextView
    private lateinit var statAccLabel: TextView
    // 软键盘（IME）当前是否可见：横屏下据此进一步压缩顶部区域
    private var imeVisible = false
    // 词典表可能由 IO 预加载线程写入、主线程读取，@Volatile 保证可见性
    @Volatile
    private var wubiTable: HashMap<String, String>? = null
    @Volatile
    private var hanziDict: HashMap<String, HanziEntry>? = null
    @Volatile
    private var enZhDict: HashMap<String, String>? = null

    // getContent(id) 的 id -> 内容对象索引：避免每次调用都线性扫描 contents / 自定义文章数组。
    // 所有内容变更路径都会走 saveData()，在那里统一清空即可保证不读到旧数据。
    private val contentIndex = HashMap<String, JSONObject>()
    private lateinit var typingScrollView: ScrollView
    private lateinit var typingTextView: TypingTextView
    private lateinit var hiddenInput: EditText

    // Settings views
    private lateinit var settingsVersionValue: TextView
    private lateinit var switchKeySound: com.google.android.material.switchmaterial.SwitchMaterial
    private lateinit var switchBgMusic: com.google.android.material.switchmaterial.SwitchMaterial
    private lateinit var btnPickMusic: Button
    private lateinit var btnImportHanzi: Button
    private lateinit var btnImportEn: Button
    private lateinit var btnExportZhWordbook: Button
    private lateinit var btnExportEnWordbook: Button
    private lateinit var btnViewZhWordbook: Button
    private lateinit var btnViewEnWordbook: Button

    // 音效 & 背景音乐 & 词典数据库
    private val settingsPrefs by lazy { getSharedPreferences("typing_settings", Context.MODE_PRIVATE) }

    // ===== 高亮持久化 =====
    // 黄色高亮按“内容 id”持久保存（"start,end;start,end"），
    // 这样打字输入、界面来回切换、退出练习后再进入都能保留高亮，只有手动取消才会移除。
    private val highlightPrefs by lazy { getSharedPreferences("typing_highlights", Context.MODE_PRIVATE) }
    // 当前已在打字控件中恢复过高亮的内容 id，避免每次刷新都重设
    private var highlightContentId = ""

    private fun loadHighlightRanges(contentId: String): List<IntArray> {
        if (contentId.isEmpty()) return emptyList()
        val raw = highlightPrefs.getString(contentId, null) ?: return emptyList()
        val out = ArrayList<IntArray>()
        for (part in raw.split(";")) {
            if (part.isEmpty()) continue
            val bits = part.split(",")
            if (bits.size != 2) continue
            val s = bits[0].toIntOrNull() ?: continue
            val e = bits[1].toIntOrNull() ?: continue
            if (e > s) out.add(intArrayOf(s, e))
        }
        return out
    }

    private fun saveHighlightRanges(contentId: String) {
        if (contentId.isEmpty() || !::typingTextView.isInitialized) return
        val ranges = typingTextView.exportHighlightRanges()
        if (ranges.isEmpty()) {
            highlightPrefs.edit().remove(contentId).apply()
            return
        }
        val sb = StringBuilder()
        for (r in ranges) {
            if (sb.isNotEmpty()) sb.append(';')
            sb.append(r[0]).append(',').append(r[1])
        }
        highlightPrefs.edit().putString(contentId, sb.toString()).apply()
    }

    // 内容切换后把该内容已保存的高亮恢复到打字控件
    private fun restoreHighlightsIfNeeded() {
        if (!::typingTextView.isInitialized) return
        if (highlightContentId == currentContentId) return
        highlightContentId = currentContentId
        typingTextView.setHighlightRanges(loadHighlightRanges(currentContentId))
    }
    private var soundPool: SoundPool? = null
    private var clickSoundId = 0
    private var errorSoundId = 0
    private var bgPlayer: MediaPlayer? = null
    private var dictDb: DictDbHelper? = null
    private var importJob: Job? = null

    // 生词本：JSON 文件存储（中文/英文分开，每个 key 是一行条目：词\t拼音/音标\t释义）
    private val wordbookDir by lazy { File(filesDir, "wordbook").apply { if (!exists()) mkdirs() } }
    private val zhWordbookFile by lazy { File(wordbookDir, "zh_wordbook.json") }
    private val enWordbookFile by lazy { File(wordbookDir, "en_wordbook.json") }

    // 长按选词弹出的 PopupWindow
    private var wordInfoPopup: PopupWindow? = null
    // 所有曾创建且未销毁的查词弹窗实例：页面切换/Activity 暂停时统一关闭，避免有实例失去引用后残留
    private val liveWordPopups = mutableListOf<PopupWindow>()
    // 是否处于“长按查词”态：为 true 时保留 dictHint 释义，避免光标闪烁/输入刷新把它清空
    private var wordLookupActive = false

    // Content list
    private lateinit var contentListTitle: TextView
    private lateinit var contentListContainer: LinearLayout

    // Content edit
    private lateinit var editPageTitle: TextView
    private lateinit var editTitleInput: EditText
    private lateinit var editContentInput: EditText

    // Content detail
    private lateinit var detailPageTitle: TextView
    private lateinit var detailMeta: TextView
    private lateinit var detailContent: TextView

    // Records
    private lateinit var recordsContainer: LinearLayout

    // Challenge
    private lateinit var badgeIcon: TextView
    private lateinit var badgeTitle: TextView
    private lateinit var badgeSub: TextView
    private lateinit var rankProgress: ProgressBar
    private lateinit var rankInfo: TextView
    private lateinit var csGames: TextView
    private lateinit var csBestSpeed: TextView
    private lateinit var csBestAcc: TextView

    // Modal
    private lateinit var modalTitle: TextView
    private lateinit var modalBody: TextView
    private lateinit var modalBtn: Button

    // Nav items
    private lateinit var navChallenge: View
    private lateinit var navHome: View
    private lateinit var navRecords: View

    // 五笔打字专项
    private lateinit var pageWubiSpecial: View
    private lateinit var pageWubiLevels: View
    private lateinit var wubiLevelsContainer: LinearLayout
    private lateinit var wubiLevelsTitle: TextView
    private lateinit var wubiLevelsDesc: TextView
    private val wubiSingleLevels: MutableList<String> = mutableListOf()
    private val wubiXiehouyuLevels: MutableList<String> = mutableListOf()
    private val wubiChengyuLevels: MutableList<String> = mutableListOf()
    private val wubiPhraseLevels: MutableList<String> = mutableListOf()
    @Volatile
    private var chengyuDict: HashMap<String, JSONObject>? = null
    private val WUBI_SINGLE_LEVELS = 19
    private val XIEHOUYU_LEVELS = 50
    private val CHENGYU_LEVELS = 50
    private val PHRASE_LEVELS = 60
    private var wubiCategory = "single" // "single" | "xiehouyu" | "chengyu" | "phrase"
    // 五笔关卡练习模式标记：控制练习页右上角按钮文案、底部"重新开始/返回首页"是否显示
    private var isWubiPractice = false
    // 练习页右上角"返回"要返回到的页面：wubiLevels、customArticles 或 englishSpecial
    private var practiceReturnPage = "wubiLevels"

    // ===== 英文练习专项 =====
    private lateinit var pageEnglishSpecial: View
    private lateinit var englishListContainer: LinearLayout
    private var englishIndex: JSONArray? = null
    private val englishStories: HashMap<String, JSONObject> = HashMap()

    // ===== 自定义文章 =====
    private lateinit var pageCustomArticles: View
    private lateinit var pageCustomArticleEdit: View
    private lateinit var customArticlesContainer: LinearLayout
    private lateinit var customArticleInputTitle: EditText
    private lateinit var customArticleInputContent: EditText
    private lateinit var customArticleEditTitle: TextView
    private var customArticleEditId: String? = null
    private var customArticleOpenLauncher: androidx.activity.result.ActivityResultLauncher<Array<String>>? = null

    // ===== 英文练习：自定义文章 =====
    private lateinit var pageEnglishCustomArticles: View
    private lateinit var pageEnglishCustomArticleEdit: View
    private lateinit var englishCustomArticlesContainer: LinearLayout
    private lateinit var englishCustomArticleInputTitle: EditText
    private lateinit var englishCustomArticleInputContent: EditText
    private lateinit var englishCustomArticleEditTitle: TextView
    private var englishCustomArticleEditId: String? = null
    private var englishCustomArticleOpenLauncher: androidx.activity.result.ActivityResultLauncher<Array<String>>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        // 注册生词本导出 Activity Result Launcher
        createWordbookLauncher = registerForActivityResult(
            ActivityResultContracts.CreateDocument("text/plain")
        ) { uri ->
            if (uri != null) {
                writeWordbookToUri(uri, isExportingHanzi)
            }
        }

        // 注册自定义文章导入文件选择
        customArticleOpenLauncher = registerForActivityResult(
            ActivityResultContracts.OpenDocument()
        ) { uri ->
            if (uri != null) {
                importCustomArticleFromUri(uri)
            }
        }

        // 注册英文自定义文章导入文件选择
        englishCustomArticleOpenLauncher = registerForActivityResult(
            ActivityResultContracts.OpenDocument()
        ) { uri ->
            if (uri != null) {
                importEnglishCustomArticleFromUri(uri)
            }
        }

        loadData()
        bindViews()
        setupListeners()
        setupImeInsetsListener()
        initSounds()
        // 后台预加载内置词典，避免练习中首次查询卡顿
        // 之前只预加载了 hanzi/enZh，wubi / wubi_detail(约1MB) / chengyu(约3.5MB)
        // 仍是在第一次按键或第一次显示成语提示时于主线程同步解析，造成明显掉帧。
        CoroutineScope(Dispatchers.IO).launch {
            if (wubiTable == null) wubiTable = loadWubiTable()
            if (wubiDetailTable == null) wubiDetailTable = loadWubiDetailTable()
            if (chengyuDict == null) chengyuDict = loadChengyuDict()
            if (hanziDict == null) hanziDict = loadHanziDict()
            if (enZhDict == null) enZhDict = loadEnZhDict()
        }
        showPage("home")
    }

    private fun loadData() {
        val prefs = getSharedPreferences("typing_app_data", Context.MODE_PRIVATE)
        val json = prefs.getString("data", null)
        if (json != null) {
            try {
                appData = JSONObject(json)
            } catch (e: Exception) {
                appData = defaultData()
            }
        } else {
            appData = defaultData()
        }
        contentIndex.clear()
        applyPresetMigration()
        val contents = appData.optJSONArray("contents")
        if (contents != null && contents.length() > 0) {
            currentContentId = contents.getJSONObject(0).getString("id")
        }
        // 恢复上次普通练习选择的内容（独立于五笔专项）
        val savedNormal = prefs.getString("normal_content_id", null)
        if (savedNormal != null && getContent(savedNormal) != null) {
            normalContentId = savedNormal
        } else if (contents != null && contents.length() > 0) {
            normalContentId = contents.getJSONObject(0).getString("id")
        }
    }

    private fun saveData() {
        // 内容发生任何变更后都会走到这里：统一清空 getContent 索引
        contentIndex.clear()
        val prefs = getSharedPreferences("typing_app_data", Context.MODE_PRIVATE)
        prefs.edit()
            .putString("data", appData.toString())
            .putString("normal_content_id", normalContentId)
            .apply()
    }

    // 预置练习内容：固定 13 篇，顺序不可调整
    private val PRESET_TITLES = arrayOf(
        "三字经", "千字文", "百家姓", "般若波罗蜜多心经", "太上老君说常清静经",
        "经乱离后天恩流夜郎忆旧游书怀赠江夏韦太守良宰", "常用汉字 3500 字",
        "难拆字大全 200 字", "二级简码字大全", "成字字根大全", "常用 500 字文",
        "王弼版道德经", "黄帝阴符经"
    )
    private val PRESET_FILES = arrayOf(
        "preset/p01_sanzijing.txt", "preset/p02_qianziwen.txt", "preset/p03_baijiaxing.txt",
        "preset/p04_xinjing.txt", "preset/p05_qingjingjing.txt", "preset/p06_libai.txt",
        "preset/p07_hz3500.txt", "preset/p08_nanchaizi.txt", "preset/p09_erjijianma.txt",
        "preset/p10_chengzizigen.txt", "preset/p11_changyong500.txt",
        "preset/p12_daodejing_wangbi.txt", "preset/p13_huangdi_yinfujing.txt"
    )
    // 预置内容版本号：内容调整后递增，升级时整体替换旧预置内容
    private val PRESET_VERSION = 6

    private fun readAssetText(name: String): String {
        return try {
            assets.open(name).bufferedReader(Charsets.UTF_8).use { it.readText() }.trim()
        } catch (e: Exception) {
            ""
        }
    }

    private fun loadPresetContents(): JSONArray {
        val arr = JSONArray()
        val now = System.currentTimeMillis()
        for (i in PRESET_FILES.indices) {
            val text = readAssetText(PRESET_FILES[i])
            if (text.isEmpty()) continue
            val obj = JSONObject()
            obj.put("id", "p%02d".format(i + 1))
            obj.put("title", PRESET_TITLES[i])
            obj.put("content", text)
            obj.put("createdAt", now)
            arr.put(obj)
        }
        return arr
    }

    // 清除旧预置内容（c1..c9 及旧版本 p01..p13），按新顺序写入 13 篇；保留用户自建内容与练习记录
    private fun applyPresetMigration() {
        val current = appData.optInt("preset_version", 1)
        if (current >= PRESET_VERSION) return
        val presets = loadPresetContents()
        if (presets.length() == 0) return
        val presetIds = HashSet<String>()
        for (i in 0 until presets.length()) {
            presetIds.add(presets.getJSONObject(i).getString("id"))
        }
        for (i in 1..9) presetIds.add("c$i")
        val old = appData.optJSONArray("contents") ?: JSONArray()
        val kept = JSONArray()
        for (i in 0 until old.length()) {
            val obj = old.optJSONObject(i) ?: continue
            if (presetIds.contains(obj.optString("id"))) continue
            kept.put(obj)
        }
        val merged = JSONArray()
        for (i in 0 until presets.length()) merged.put(presets.getJSONObject(i))
        for (i in 0 until kept.length()) merged.put(kept.getJSONObject(i))
        appData.put("contents", merged)
        appData.put("preset_version", PRESET_VERSION)
        // 当前选中项若已被移除，回退到第一篇预置内容
        if (getContent(currentContentId) == null && presets.length() > 0) {
            currentContentId = presets.getJSONObject(0).getString("id")
        }
        if (getContent(normalContentId) == null && presets.length() > 0) {
            normalContentId = presets.getJSONObject(0).getString("id")
        }
        saveData()
    }

    private fun defaultData(): JSONObject {
        val data = JSONObject()
        data.put("contents", loadPresetContents())
        data.put("records", JSONArray())
        data.put("preset_version", PRESET_VERSION)
        return data
    }

    private fun bindViews() {
        pageHome = findViewById(R.id.page_home)
        pagePractice = findViewById(R.id.page_practice)
        pageContentList = findViewById(R.id.page_content_list)
        pageContentEdit = findViewById(R.id.page_content_edit)
        pageContentDetail = findViewById(R.id.page_content_detail)
        pageRecords = findViewById(R.id.page_records)
        pageChallenge = findViewById(R.id.page_challenge)
        pageSettings = findViewById(R.id.page_settings)
        modalOverlay = findViewById(R.id.modal_overlay)

        statTime = findViewById(R.id.stat_time)
        statProgress = findViewById(R.id.stat_progress)
        statSpeed = findViewById(R.id.stat_speed)
        statAcc = findViewById(R.id.stat_acc)
        practiceHint = findViewById(R.id.practice_hint)
        charCount = findViewById(R.id.char_count)
        practicePageTitle = findViewById(R.id.practice_page_title)
        practiceHeader = findViewById(R.id.practice_header)
        practiceStats = findViewById(R.id.practice_stats)
        practiceHintRow = findViewById(R.id.practice_hint_row)
        // 提示行“点击此地即开始输入”：点击提示区域直接聚焦输入框开始打字
        practiceHintRow.isClickable = true
        practiceHintRow.setOnClickListener { enterInputMode() }
        if (::practiceHint.isInitialized) {
            practiceHint.isClickable = true
            practiceHint.setOnClickListener { enterInputMode() }
        }
        statTimeLabel = findViewById(R.id.stat_time_label)
        statProgressLabel = findViewById(R.id.stat_progress_label)
        statSpeedLabel = findViewById(R.id.stat_speed_label)
        statAccLabel = findViewById(R.id.stat_acc_label)
        wubiHint = findViewById(R.id.wubi_hint)
        wubiDetail = findViewById(R.id.wubi_detail)
        dictHint = findViewById(R.id.dict_hint)
        dictHintScroll = findViewById(R.id.dict_hint_scroll)
        typingScrollView = findViewById(R.id.typing_scroll_view)
        typingTextView = findViewById(R.id.typing_text_view)
        hiddenInput = findViewById(R.id.hidden_input)

        contentListTitle = findViewById(R.id.content_list_title)
        contentListContainer = findViewById(R.id.content_list_container)

        editPageTitle = findViewById(R.id.edit_page_title)
        editTitleInput = findViewById(R.id.edit_title_input)
        editContentInput = findViewById(R.id.edit_content_input)

        detailPageTitle = findViewById(R.id.detail_page_title)
        detailMeta = findViewById(R.id.detail_meta)
        detailContent = findViewById(R.id.detail_content)

        recordsContainer = findViewById(R.id.records_container)

        badgeIcon = findViewById(R.id.badge_icon)
        badgeTitle = findViewById(R.id.badge_title)
        badgeSub = findViewById(R.id.badge_sub)
        rankProgress = findViewById(R.id.rank_progress)
        rankInfo = findViewById(R.id.rank_info)
        csGames = findViewById(R.id.cs_games)
        csBestSpeed = findViewById(R.id.cs_best_speed)
        csBestAcc = findViewById(R.id.cs_best_acc)

        modalTitle = findViewById(R.id.modal_title)
        modalBody = findViewById(R.id.modal_body)
        modalBtn = findViewById(R.id.modal_btn)

        settingsVersionValue = findViewById(R.id.settings_version_value)
        switchKeySound = findViewById(R.id.switch_key_sound)
        switchBgMusic = findViewById(R.id.switch_bg_music)
        btnPickMusic = findViewById(R.id.btn_pick_music)
        btnImportHanzi = findViewById(R.id.btn_import_hanzi)
        btnImportEn = findViewById(R.id.btn_import_en)
        btnExportZhWordbook = findViewById(R.id.btn_export_zh_wordbook)
        btnExportEnWordbook = findViewById(R.id.btn_export_en_wordbook)
        btnViewZhWordbook = findViewById(R.id.btn_view_zh_wordbook)
        btnViewEnWordbook = findViewById(R.id.btn_view_en_wordbook)

        navChallenge = findViewById(R.id.nav_challenge)
        navHome = findViewById(R.id.nav_home)
        navRecords = findViewById(R.id.nav_records)

        pageWubiSpecial = findViewById(R.id.page_wubi_special)
        pageEnglishSpecial = findViewById(R.id.page_english_special)
        englishListContainer = findViewById(R.id.english_list_container)
        pageWubiLevels = findViewById(R.id.page_wubi_levels)
        wubiLevelsContainer = findViewById(R.id.wubi_levels_container)
        wubiLevelsTitle = findViewById(R.id.wubi_levels_title)
        wubiLevelsDesc = findViewById(R.id.wubi_levels_desc)

        pageCustomArticles = findViewById(R.id.page_custom_articles)
        pageCustomArticleEdit = findViewById(R.id.page_custom_article_edit)
        customArticlesContainer = findViewById(R.id.custom_articles_container)
        customArticleInputTitle = findViewById(R.id.custom_article_input_title)
        customArticleInputContent = findViewById(R.id.custom_article_input_content)
        customArticleEditTitle = findViewById(R.id.custom_article_edit_title)

        pageEnglishCustomArticles = findViewById(R.id.page_english_custom_articles)
        pageEnglishCustomArticleEdit = findViewById(R.id.page_english_custom_article_edit)
        englishCustomArticlesContainer = findViewById(R.id.english_custom_articles_container)
        englishCustomArticleInputTitle = findViewById(R.id.english_custom_article_input_title)
        englishCustomArticleInputContent = findViewById(R.id.english_custom_article_input_content)
        englishCustomArticleEditTitle = findViewById(R.id.english_custom_article_edit_title)
    }

    private fun setupListeners() {
        // Home buttons
        findViewById<Button>(R.id.btn_settings).setOnClickListener {
            showPage("settings")
            renderSettings()
        }

        findViewById<Button>(R.id.btn_normal_practice).setOnClickListener {
            practiceMode = "normal"
            isWubiPractice = false
            if (!hasContents()) {
                showModal(getString(R.string.title_cannot_empty), getString(R.string.msg_add_content_first))
                return@setOnClickListener
            }
            // 恢复到普通练习上次选择的内容，避免沿用五笔专项留下的内容状态
            currentContentId = resolveNormalContentId()
            showPage("practice")
            initPractice()
        }

        findViewById<Button>(R.id.btn_timed_practice).setOnClickListener {
            practiceMode = "timed"
            isWubiPractice = false
            if (!hasContents()) {
                showModal(getString(R.string.title_cannot_empty), getString(R.string.msg_add_content_first))
                return@setOnClickListener
            }
            // 恢复到普通练习上次选择的内容，避免沿用五笔专项留下的内容状态
            currentContentId = resolveNormalContentId()
            showPage("practice")
            initPractice()
        }

        findViewById<Button>(R.id.btn_go_content_list).setOnClickListener {
            selectMode = false
            showPage("contentList")
            renderContentList()
        }

        // 五笔打字专项入口
        findViewById<Button>(R.id.btn_english_special).setOnClickListener {
            showPage("englishSpecial")
            renderEnglishList()
        }

        findViewById<Button>(R.id.btn_english_back_home).setOnClickListener {
            showPage("home")
        }

        findViewById<Button>(R.id.btn_wubi_special).setOnClickListener {
            showPage("wubiSpecial")
        }

        // 五笔专项：返回首页
        findViewById<Button>(R.id.btn_wubi_back_home).setOnClickListener {
            stopTimer()
            stopCursorBlink()
            showPage("home")
        }

        // 五笔专项：分类 -> 单字
        findViewById<Button>(R.id.btn_wubi_cat_single).setOnClickListener {
            ensureWubiSingleLevelsLoaded()
            wubiCategory = "single"
            showPage("wubiLevels")
            renderWubiLevels()
        }

        // 五笔专项：分类 -> 词组 / 成语 / 自定义文章（占位提示）
        findViewById<Button>(R.id.btn_wubi_cat_phrase).setOnClickListener {
            ensurePhraseLevelsLoaded()
            wubiCategory = "phrase"
            showPage("wubiLevels")
            renderWubiLevels()
        }
        findViewById<Button>(R.id.btn_wubi_cat_idiom).setOnClickListener {
            ensureChengyuLevelsLoaded()
            wubiCategory = "chengyu"
            showPage("wubiLevels")
            renderWubiLevels()
        }
        findViewById<Button>(R.id.btn_wubi_cat_xiehouyu).setOnClickListener {
            ensureXiehouyuLevelsLoaded()
            wubiCategory = "xiehouyu"
            showPage("wubiLevels")
            renderWubiLevels()
        }
        findViewById<Button>(R.id.btn_wubi_cat_custom).setOnClickListener {
            showPage("customArticles")
            renderCustomArticles()
            maybeShowCustomArticleTip()
        }

        // 五笔专项：自定义文章页面按钮
        findViewById<Button>(R.id.btn_custom_articles_back).setOnClickListener {
            showPage("wubiSpecial")
        }
        findViewById<Button>(R.id.btn_custom_article_import).setOnClickListener {
            customArticleOpenLauncher?.launch(arrayOf("text/plain", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "application/msword", "application/pdf"))
        }
        findViewById<Button>(R.id.btn_custom_article_new).setOnClickListener {
            openCustomArticleEdit(null)
        }
        findViewById<Button>(R.id.btn_custom_article_help).setOnClickListener {
            showModal(getString(R.string.custom_article_help_title), getString(R.string.custom_article_help_body))
        }
        findViewById<Button>(R.id.btn_custom_article_edit_cancel).setOnClickListener {
            showPage("customArticles")
            renderCustomArticles()
        }
        findViewById<Button>(R.id.btn_custom_article_save).setOnClickListener {
            saveCustomArticle()
        }

        // ===== 英文练习：自定义文章入口与页面按钮 =====
        findViewById<Button>(R.id.btn_english_custom_articles).setOnClickListener {
            showPage("englishCustomArticles")
            renderEnglishCustomArticles()
        }
        findViewById<Button>(R.id.btn_english_custom_articles_back).setOnClickListener {
            showPage("englishSpecial")
            renderEnglishList()
        }
        findViewById<Button>(R.id.btn_english_custom_article_import).setOnClickListener {
            englishCustomArticleOpenLauncher?.launch(
                arrayOf(
                    "text/plain",
                    "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                    "application/msword",
                    "application/pdf"
                )
            )
        }
        findViewById<Button>(R.id.btn_english_custom_article_new).setOnClickListener {
            openEnglishCustomArticleEdit(null)
        }
        findViewById<Button>(R.id.btn_english_custom_article_help).setOnClickListener {
            showModal(
                getString(R.string.english_custom_article_help_title),
                getString(R.string.english_custom_article_help_body)
            )
        }
        findViewById<Button>(R.id.btn_english_custom_article_edit_cancel).setOnClickListener {
            showPage("englishCustomArticles")
            renderEnglishCustomArticles()
        }
        findViewById<Button>(R.id.btn_english_custom_article_save).setOnClickListener {
            saveEnglishCustomArticle()
        }

        // 五笔专项：关卡返回
        findViewById<Button>(R.id.btn_wubi_levels_back).setOnClickListener {
            showPage("wubiSpecial")
        }

        // Practice buttons
        findViewById<Button>(R.id.btn_select_content).setOnClickListener {
            if (isWubiPractice) {
                // 五笔关卡/自定义文章练习：右上角为"返回"，返回对应列表界面
                stopTimer()
                stopCursorBlink()
                showPage(practiceReturnPage)
                // 返回后重新渲染列表，刷新各关卡"已完成N次"（否则要重进专项才刷新）
                refreshReturnPage()
            } else {
                selectMode = true
                showPage("contentList")
                renderContentList()
            }
        }

        // Typing text view click -> focus hidden input
        // 阅读态：点击正文区域不进入输入模式（避免误触弹键盘）。
        // 进入输入模式的唯一入口是提示行「点击此地即开始输入」。
        typingTextView.setOnClickListener {
            // 仅消费点击事件，不触发输入
        }

        pagePractice.setOnClickListener {
            // 阅读态：点击页面空白处不再聚焦输入框
        }

        // 长按打字区：选中最近的汉字或英文单词，弹出查词 PopupWindow
        typingTextView.onCharLongPress = onCharLongPress@ { idx ->
            if (isFinished || pagePractice.visibility != View.VISIBLE) return@onCharLongPress false
            val range = typingTextView.selectWordAt(idx)
            if (range.size != 2) return@onCharLongPress false
            val s = range[0]
            val e = range[1]
            val content = getContent(currentContentId) ?: return@onCharLongPress false
            val fullText = content.getString("content")
            val word = fullText.substring(s, e)
            if (word.isBlank()) return@onCharLongPress false
            showWordLookupPopup(word, isHanziChar(word[0]), typingTextView.lastTouchX().toInt(), typingTextView.lastTouchY().toInt())
            true
        }

        // 拖动前后选择手柄时，用新选中的词刷新查词弹窗
        typingTextView.onSelectionChanged = ls@{ start, end ->
            if (isFinished || pagePractice.visibility != View.VISIBLE) return@ls
            val content = getContent(currentContentId) ?: return@ls
            val fullText = content.getString("content")
            if (start in 0 until fullText.length && end in (start + 1)..fullText.length) {
                val word = fullText.substring(start, end)
                if (word.isNotBlank()) {
                    showWordLookupPopup(word, isHanziChar(word[0]), typingTextView.lastTouchX().toInt(), typingTextView.lastTouchY().toInt())
                }
            }
        }
        typingTextView.onSelectionDismissed = {
            dismissWordLookupPopup()
            // 选区结束（复制/高亮/点空白）都不再自动聚焦输入框：
            // 阅读态下长按操作不应唤起软键盘，光标也不应重新闪烁。
        }

        // Hidden input text watcher
        hiddenInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (isFinished) return
                // 由自身同步输入框内容引起的变化直接忽略，避免重复处理与递归
                if (isSyncingHiddenInput) return
                // 用 SPAN_COMPOSING 动态检测拼音/五笔 IME 组合输入：
                // 组合未提交前（如 "gu"）只是临时预览，不作为真实输入，避免提前报红。
                val composing = if (s is Spanned) {
                    val spans = s.getSpans(0, s.length, Any::class.java)
                    spans.any { (s.getSpanFlags(it) and Spanned.SPAN_COMPOSING) != 0 }
                } else false
                if (composing) {
                    isComposing = true
                    // 组合阶段每敲一个字母播一次普通敲击音（与英文逐键音效一致）
                    playKeySound(true)
                    // 注意：这里不能移动隐藏输入框的光标。
                    // 在输入法组合过程中 setSelection 会打断组合，导致空格或字母被丢弃
                    // （此前“英文输入时有时打不出空格”即由此引起，空格丢失后
                    //   后续字符必然与目标文本错位）。
                    return
                }
                isComposing = false
                handleInput(s?.toString() ?: "")
                // 不再强制把 caret 拉回末尾：保留输入法的插入位置（支持在中间回退修改），
                // 并把该位置换算成可见字符下标同步给正文视图，
                // 这样蓝色光标与实际插入点始终一致，不会出现“光标不动但删除位置错位”。
                syncCaretToView()
            }
        })

        // Content list buttons
        findViewById<Button>(R.id.btn_add_content_item).setOnClickListener {
            openEdit(null)
        }

        // Content edit buttons
        findViewById<Button>(R.id.btn_cancel_edit).setOnClickListener {
            showPage("contentList")
            renderContentList()
        }

        findViewById<Button>(R.id.btn_save_content).setOnClickListener {
            saveContent()
        }

        // Content detail
        findViewById<Button>(R.id.btn_back_to_list).setOnClickListener {
            showPage("contentList")
            renderContentList()
        }

        // Records
        findViewById<Button>(R.id.btn_clear_records).setOnClickListener {
            clearRecords()
        }

        // Challenge
        findViewById<Button>(R.id.btn_start_challenge).setOnClickListener {
            startChallenge()
        }

        // Modal
        modalBtn.setOnClickListener {
            hideModal()
        }

        modalOverlay.setOnClickListener {
            hideModal()
        }

        // Settings
        findViewById<Button>(R.id.btn_back_from_settings).setOnClickListener {
            showPage("home")
        }

        btnPickMusic.setOnClickListener {
            pickFile(REQUEST_PICK_MUSIC, "audio/*")
        }

        btnImportHanzi.setOnClickListener {
            if (importJob?.isActive == true) return@setOnClickListener
            pickFile(REQUEST_IMPORT_HANZI, "*/*")
        }

        btnImportEn.setOnClickListener {
            if (importJob?.isActive == true) return@setOnClickListener
            pickFile(REQUEST_IMPORT_EN, "*/*")
        }

        btnExportZhWordbook.setOnClickListener {
            isExportingHanzi = true
            createWordbookLauncher.launch("chinese_wordbook.txt")
        }

        btnExportEnWordbook.setOnClickListener {
            isExportingHanzi = false
            createWordbookLauncher.launch("english_wordbook.txt")
        }

        btnViewZhWordbook.setOnClickListener { showWordbookDialog(true) }
        btnViewEnWordbook.setOnClickListener { showWordbookDialog(false) }

        // Bottom nav
        navHome.setOnClickListener { showPage("home") }
        navChallenge.setOnClickListener {
            showPage("challenge")
            updateChallengePage()
        }
        navRecords.setOnClickListener {
            showPage("records")
            renderRecords()
        }
    }

    private fun hasContents(): Boolean {
        val contents = appData.optJSONArray("contents")
        return contents != null && contents.length() > 0
    }

    // ===== Page Navigation =====

    private fun showPage(pageId: String) {
        // 页面切换时，先关闭长按查词弹窗并结束查词态，避免弹窗悬浮在新页面上（如返回关卡选择界面）。
        dismissWordLookupPopup()
        if (::typingTextView.isInitialized) {
            typingTextView.clearSelectionSilently()
        }
        pageHome.visibility = View.GONE
        pagePractice.visibility = View.GONE
        pageContentList.visibility = View.GONE
        pageContentEdit.visibility = View.GONE
        pageContentDetail.visibility = View.GONE
        pageRecords.visibility = View.GONE
        pageChallenge.visibility = View.GONE
        pageSettings.visibility = View.GONE
        pageWubiSpecial.visibility = View.GONE
        pageEnglishSpecial.visibility = View.GONE
        pageWubiLevels.visibility = View.GONE
        pageCustomArticles.visibility = View.GONE
        pageCustomArticleEdit.visibility = View.GONE
        pageEnglishCustomArticles.visibility = View.GONE
        pageEnglishCustomArticleEdit.visibility = View.GONE

        when (pageId) {
            "home" -> pageHome.visibility = View.VISIBLE
            "practice" -> pagePractice.visibility = View.VISIBLE
            "contentList" -> pageContentList.visibility = View.VISIBLE
            "contentEdit" -> pageContentEdit.visibility = View.VISIBLE
            "contentDetail" -> pageContentDetail.visibility = View.VISIBLE
            "records" -> pageRecords.visibility = View.VISIBLE
            "challenge" -> pageChallenge.visibility = View.VISIBLE
            "wubiSpecial" -> pageWubiSpecial.visibility = View.VISIBLE
            "englishSpecial" -> pageEnglishSpecial.visibility = View.VISIBLE
            "wubiLevels" -> pageWubiLevels.visibility = View.VISIBLE
            "customArticles" -> pageCustomArticles.visibility = View.VISIBLE
            "customArticleEdit" -> pageCustomArticleEdit.visibility = View.VISIBLE
            "englishCustomArticles" -> pageEnglishCustomArticles.visibility = View.VISIBLE
            "englishCustomArticleEdit" -> pageEnglishCustomArticleEdit.visibility = View.VISIBLE
            "settings" -> {
                pageSettings.visibility = View.VISIBLE
                renderSettingsImportButtons()
                renderWordbookButtons()
            }
        }

        // Update nav active state
        updateNavActive(pageId)
        // 进入/切换页面时按当前方向套用布局（横屏隐藏导航、压缩顶部）
        applyOrientationLayout()
    }

    // 返回列表页后重新渲染，刷新“已完成N次”等动态内容（否则需重进专项才刷新）
    private fun refreshReturnPage() {
        when (practiceReturnPage) {
            "wubiLevels" -> renderWubiLevels()
            "customArticles" -> renderCustomArticles()
            "englishCustomArticles" -> renderEnglishCustomArticles()
            "englishSpecial" -> renderEnglishList()
            "contentList" -> renderContentList()
        }
    }

    private fun updateNavActive(pageId: String) {
        val activeColor = Color.parseColor("#E65C53")
        val inactiveColor = Color.parseColor("#59000000")

        val navMap = mapOf(
            "home" to navHome,
            "practice" to navHome,
            "challenge" to navChallenge,
            "records" to navRecords,
            "contentList" to navHome,
            "contentEdit" to navHome,
            "contentDetail" to navHome,
            "settings" to navHome
        )

        val activeNav = navMap[pageId] ?: navHome

        listOf(navChallenge, navHome, navRecords).forEach { nav ->
            val labelView = (nav as LinearLayout).getChildAt(1) as TextView
            if (nav === activeNav) {
                labelView.setTextColor(activeColor)
                labelView.typeface = Typeface.DEFAULT_BOLD
            } else {
                labelView.setTextColor(inactiveColor)
                labelView.typeface = Typeface.DEFAULT
            }
        }
    }

    // ===== 86版五笔拆字提示 =====

    // 加载 assets/wubi86.txt：覆盖2013年《通用规范汉字表》全部8105字
    // 每行格式：字\t全码,简码…（完整码在前，简码逗号隔开跟后，如：仞\tWVYY,WVY）
    private fun loadWubiTable(): HashMap<String, String> {
        val map = HashMap<String, String>()
        try {
            assets.open("wubi86.txt").bufferedReader().useLines { lines ->
                for (line in lines) {
                    val t = line.trim()
                    if (t.isEmpty()) continue
                    val idx = t.indexOf('\t')
                    if (idx > 0) map[t.substring(0, idx)] = t.substring(idx + 1)
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return map
    }

    private fun getWubiCode(ch: Char): String {
        val table = wubiTable ?: loadWubiTable().also { wubiTable = it }
        return table[ch.toString()] ?: ""
    }

    // ===== 拼音/音标 + 释义数据 =====

    data class HanziEntry(val pinyin: String, val defs: String)

    // 加载 assets/hanzi_dict.txt：只收录 wubi86_码表.txt 中的 8105 个汉字
    // 格式：字\t拼音1;拼音2\t释义1;释义2
    private fun loadHanziDict(): HashMap<String, HanziEntry> {
        val map = HashMap<String, HanziEntry>()
        try {
            assets.open("hanzi_dict.txt").bufferedReader().useLines { lines ->
                for (line in lines) {
                    val t = line.trim()
                    if (t.isEmpty()) continue
                    val parts = t.split('\t')
                    if (parts.size >= 3) {
                        map[parts[0]] = HanziEntry(parts[1], parts[2])
                    }
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return map
    }

    // 加载 assets/en_zh_dict.txt：英文单词 -> 中文释义（从 cc-cedict 反向构建）
    // 格式：word\t中文1;中文2
    private fun loadEnZhDict(): HashMap<String, String> {
        val map = HashMap<String, String>()
        try {
            assets.open("en_zh_dict.txt").bufferedReader().useLines { lines ->
                for (line in lines) {
                    val t = line.trim()
                    if (t.isEmpty()) continue
                    val idx = t.indexOf('\t')
                    if (idx > 0) map[t.substring(0, idx).lowercase()] = t.substring(idx + 1)
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return map
    }

    private fun getHanziEntry(ch: Char): HanziEntry? {
        val dict = hanziDict ?: loadHanziDict().also { hanziDict = it }
        return dict[ch.toString()]
    }

    private fun getEnZh(word: String): String? {
        val dict = enZhDict ?: loadEnZhDict().also { enZhDict = it }
        return dict[word.lowercase()]
    }

    // ===== 词典数据库（用户导入的 SQLite，优先于内置数据）=====

    class DictDbHelper(context: Context) : SQLiteOpenHelper(context, "dicts.db", null, 1) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE IF NOT EXISTS hanzi(word TEXT PRIMARY KEY, pinyin TEXT, def TEXT)")
            db.execSQL("CREATE TABLE IF NOT EXISTS enword(word TEXT PRIMARY KEY, phonetic TEXT, definition TEXT, translation TEXT)")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}
    }

    private fun getDictDb(): DictDbHelper {
        return dictDb ?: DictDbHelper(this).also { dictDb = it }
    }

    data class EnEntry(val phonetic: String, val definition: String, val translation: String)

    // 查询汉字：优先用户导入的 SQLite 词典，回退内置 hanzi_dict.txt
    private fun queryHanzi(ch: Char): HanziEntry? {
        try {
            getDictDb().readableDatabase.rawQuery(
                "SELECT pinyin, def FROM hanzi WHERE word = ?", arrayOf(ch.toString())
            ).use { c ->
                if (c.moveToFirst()) return HanziEntry(c.getString(0) ?: "", c.getString(1) ?: "")
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return getHanziEntry(ch)
    }

    // 查询英文单词：优先用户导入的 SQLite 词典，回退内置 en_zh_dict.txt（仅中文释义）
    private fun queryEn(word: String): EnEntry? {
        val w = word.lowercase()
        try {
            getDictDb().readableDatabase.rawQuery(
                "SELECT phonetic, definition, translation FROM enword WHERE word = ?", arrayOf(w)
            ).use { c ->
                if (c.moveToFirst()) {
                    return EnEntry(
                        c.getString(0) ?: "",
                        c.getString(1) ?: "",
                        c.getString(2) ?: ""
                    )
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        val zh = getEnZh(w) ?: return null
        return EnEntry("", "", zh)
    }

    // 在"正在输入…"同行最右侧，显示光标**右侧**汉字的86版五笔拆字（完整码,简码）。
    // 光标所对应的正文下标由 currentHintIndex 计算（按非空白字符对齐）。
    private fun updateWubiHint(text: String) {
        val idx = currentHintIndex(text)
        val ch = if (idx >= 0 && idx < text.length) text[idx] else null
        val entry = if (ch != null) getWubiDetail(ch) else null
        val pinyin = entry?.pinyin?.takeIf { it.isNotEmpty() }
        val code = entry?.wubi?.takeIf { it.isNotEmpty() }
            ?: if (ch != null) getWubiCode(ch) else ""
        val hint = buildString {
            if (!pinyin.isNullOrEmpty()) append("拼音：").append(pinyin)
            if (code.isNotEmpty()) {
                if (isNotEmpty()) append("  ·  ")
                append("五笔：").append(code)
            }
        }
        val detail = entry?.detail?.takeIf { it.isNotEmpty() }?.let { "拆解：" + it } ?: ""
        if (wubiHint.text.toString() != hint) wubiHint.text = hint
        if (::wubiDetail.isInitialized && wubiDetail.text.toString() != detail) {
            wubiDetail.text = detail
        }
    }

    // 五笔数据（拼音 / 五笔编码 / 拆解过程），见 assets/wubi_detail.json
    data class WubiDetailEntry(val pinyin: String, val wubi: String, val detail: String)

    @Volatile
    private var wubiDetailTable: HashMap<String, WubiDetailEntry>? = null

    private fun loadWubiDetailTable(): HashMap<String, WubiDetailEntry> {
        val map = HashMap<String, WubiDetailEntry>()
        try {
            val text = assets.open("wubi_detail.json").bufferedReader().use { it.readText() }
            val root = JSONObject(text)
            val keys = root.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val o = root.optJSONObject(k) ?: continue
                map[k] = WubiDetailEntry(
                    o.optString("p", ""),
                    o.optString("w", ""),
                    o.optString("d", "")
                )
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return map
    }

    private fun getWubiDetail(ch: Char): WubiDetailEntry? {
        val table = wubiDetailTable ?: loadWubiDetailTable().also { wubiDetailTable = it }
        return table[ch.toString()]
    }


    // 计算光标右侧待输入汉字的字符下标（即下一个要打的字）。
    // 关键：输入与正文按“非空白字符”一一对齐（与 TypingTextView 的 visibleIndices 一致），
    // 因此“已输入字数”应是 userInput 中非空白字符的数量，正文下标也要跳过空白字符，
    // 否则遇到空格/换行（如歇后语内容）后下标会错位，导致五笔编码与光标处汉字不一致。
    private fun currentHintIndex(text: String): Int {
        if (isFinished) return -1
        // 输入与正文均按“非空白字符”一一对齐：正文中的空格/窄空格是排版分隔符，用户不会输入，
        // 因此已输入字数取 userInput 中非空白字符数，再映射到 text 中第 n 个非空白字符的下标。
        // 这样五笔编码始终指向光标右侧真正待输入的汉字，不会因光标落在分隔空格上而变空（竖屏偶发消失）。
        ensureContentIndex(text)
        val typed = userVisibleLength()
        if (idxPos.isEmpty()) return -1
        if (typed >= idxPos.size) return -1
        return idxPos[typed]
    }

    // 更新五笔码 + 拼音/音标释义区。成语关卡自动显示光标所在成语的拼音和释义。
    private fun updateHints(text: String) {
        if (isFinished || text.isEmpty()) {
            wubiHint.text = ""
            if (::wubiDetail.isInitialized) wubiDetail.text = ""
            // 长按查词期间保留释义：打字打到结尾/输入被清空时也会走到这里，
            // 若无条件清空，释义就会在长按后“闪一下消失”。
            if (!wordLookupActive) dictHint.text = ""
            return
        }
        // 英文练习没有五笔/成语提示：直接返回，省掉每键一次的五笔表查询
        // （getWubiDetail/getWubiCode 对英文字母必然查不到，纯属无效开销）。
        val englishMode = ::typingTextView.isInitialized && typingTextView.isEnglishContent
        if (englishMode) {
            if (wubiHint.text.isNotEmpty()) wubiHint.text = ""
            if (::wubiDetail.isInitialized && wubiDetail.text.isNotEmpty()) wubiDetail.text = ""
            if (!wordLookupActive && dictHint.text.isNotEmpty()) dictHint.text = ""
            return
        }
        updateWubiHint(text)
        // 长按查词期间：保留 dictHint 中正在展示的字词释义，
        // 否则光标闪烁 / 输入刷新会反复执行到这里，把释义重置为空，表现为“闪一下就不见了”。
        if (wordLookupActive) return
        // 成语关卡：自动显示光标所在成语的拼音和释义；非成语关卡清空释义
        if (currentContentId.startsWith("wubi_chengyu_")) {
            updateChengyuHint(text)
        } else {
            dictHint.text = ""
        }
    }

    // 成语练习：根据光标位置找到当前成语，在 dictHint 显示拼音和释义
    private fun updateChengyuHint(text: String) {
        val idx = currentHintIndex(text)
        if (idx < 0) {
            dictHint.text = ""
            return
        }
        // 向前找空白或开头，向后找空白或结尾，确定当前成语范围
        var start = idx
        while (start > 0 && !text[start - 1].isWhitespace()) start--
        var end = idx
        while (end < text.length && !text[end].isWhitespace()) end++
        val chengyu = text.substring(start, end)
        if (chengyu.isBlank() || chengyu.length < 2) {
            dictHint.text = ""
            return
        }
        val dict = chengyuDict ?: loadChengyuDict().also { chengyuDict = it }
        val entry = dict[chengyu]
        if (entry != null) {
            val pinyin = entry.optString("pinyin", "")
            val meaning = entry.optString("meaning", "")
            dictHint.text = if (pinyin.isNotBlank() && meaning.isNotBlank()) {
                "[$pinyin] $meaning"
            } else if (pinyin.isNotBlank()) {
                "[$pinyin]"
            } else if (meaning.isNotBlank()) {
                meaning
            } else ""
        } else {
            dictHint.text = ""
        }
    }

    private fun isHanziChar(ch: Char): Boolean {
        return ch.code in 0x4E00..0x9FA5
    }

    // 仅英文字母（排除汉字：Char.isLetter() 对汉字也返回 true）
    private fun isEnLetter(ch: Char): Boolean {
        return ch.isLetter() && !isHanziChar(ch)
    }

    // 是否为 ASCII 字母（A-Z / a-z）—— 用于识别 IME 组合中的临时字母
    private fun Char.isAsciiLetter(): Boolean {
        return this in 'A'..'Z' || this in 'a'..'z'
    }

    // 设置释义文本：内容变化后回滚到顶部，保证切换字/词后新释义从开头可见
    private fun setDictHintText(text: String) {
        if (dictHint.text.toString() == text) return
        dictHint.text = text
        dictHintScroll.scrollTo(0, 0)
    }

    // 清理释义文本：内部换行（含字面 \n 转义）统一替换为分号分隔
    private fun cleanDef(s: String): String {
        return s.replace("\\r", "")
            .replace("\\n", "; ")
            .replace("\r", "")
            .replace("\n", "; ")
            .trim()
    }

    // ===== 长按查词 / 生词本 =====

    private val NOT_FOUND_TXT = "该字词典中未收录"

    // 在"正在输入..."下方的 dict_hint 区显示释义；单词未收录显示提示文案
    private fun showWordInfoInDictHint(word: String, isHanzi: Boolean) {
        val display: String
        if (isHanzi) {
            val entry = queryHanzi(word[0])
            display = if (entry != null) "${entry.pinyin}  ${cleanDef(entry.defs)}" else NOT_FOUND_TXT
        } else {
            val entry = queryEn(word)
            display = if (entry != null) {
                val parts = mutableListOf<String>()
                if (entry.phonetic.isNotBlank()) parts.add("/${entry.phonetic.trim('/')}/")
                if (entry.definition.isNotBlank()) parts.add(cleanDef(entry.definition))
                if (entry.translation.isNotBlank()) parts.add(cleanDef(entry.translation))
                if (parts.isEmpty()) NOT_FOUND_TXT else parts.joinToString("; ")
            } else NOT_FOUND_TXT
        }
        setDictHintText(display)
    }

    // 弹出"添加到生词本"小卡片；长按位置附近
    private fun showWordLookupPopup(word: String, isHanzi: Boolean, anchorX: Int, anchorY: Int) {
        // 先摘掉旧引用再关闭旧弹窗：dismiss 回调会做“是否仍是当前弹窗”的身份校验，
        // 所以旧弹窗的关闭不会把下面刚建立的新查词态复位（否则释义会闪一下消失）。
        val oldPopup = wordInfoPopup
        wordInfoPopup = null
        if (oldPopup != null && oldPopup.isShowing) oldPopup.dismiss()
        // 进入长按查词态：此后光标闪烁/输入刷新不再清空释义
        wordLookupActive = true
        // 先填充释义
        showWordInfoInDictHint(word, isHanzi)
        // 弹窗
        val view = LayoutInflater.from(this).inflate(R.layout.popup_wordbook, null)
        val tvAdd = view.findViewById<TextView>(R.id.popup_add)
        val tvHighlight = view.findViewById<TextView>(R.id.popup_highlight)
        val tvCopy = view.findViewById<TextView>(R.id.popup_copy)
        tvAdd.text = "添加到生词本"
        // 选区已被高亮时按钮显示“取消高亮”，点击后撤销高亮；否则显示“高亮”
        val alreadyHighlighted = typingTextView.isSelectionHighlighted()
        tvHighlight.text = if (alreadyHighlighted) "取消高亮" else "高亮"
        tvCopy.text = "复制"

        val density = resources.displayMetrics.density
        val screenW = resources.displayMetrics.widthPixels
        val screenH = resources.displayMetrics.heightPixels
        val margin = (8 * density).toInt()

        // 测量弹窗内容，最大宽度限制为屏幕宽度（超出部分由横向滚动承载，避免弹出屏幕外）
        val maxW = (screenW - 2 * margin).coerceAtLeast((160 * density).toInt())
        view.measure(
            View.MeasureSpec.makeMeasureSpec(maxW, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val popupW = view.measuredWidth.coerceAtMost(maxW)
        val popupH = if (view.measuredHeight > 0) view.measuredHeight else (44 * density).toInt()

        val pw = PopupWindow(view, popupW, ViewGroup.LayoutParams.WRAP_CONTENT, false)
        // 透明背景：整块圆角由 popup_wordbook 的 bg_popup_box 提供，避免出现白色方角
        pw.setBackgroundDrawable(ColorDrawable(0x00000000))
        pw.elevation = 12f

        // 计算锚点：基于 TypingTextView 位置 + 触摸坐标，并做屏幕边界处理
        val loc = IntArray(2)
        typingTextView.getLocationOnScreen(loc)
        val x = (loc[0] + anchorX - popupW / 2)
            .coerceIn(margin, (screenW - popupW - margin).coerceAtLeast(margin))
        val y = (loc[1] + anchorY - popupH - (12 * density).toInt())
            .coerceIn(margin, (screenH - popupH - margin).coerceAtLeast(margin))
        // 监听器必须在 show 之前注册，避免 show 期间被系统关闭时状态未复位而残留实例
        liveWordPopups.add(pw)
        pw.setOnDismissListener {
            liveWordPopups.remove(pw)
            // 只有“被关闭的正是当前弹窗”时才复位状态，
            // 避免旧弹窗的关闭回调误伤新弹窗刚建立的查词态。
            if (wordInfoPopup === pw) {
                wordInfoPopup = null
                wordLookupActive = false
            }
        }
        wordInfoPopup = pw
        pw.showAtLocation(typingTextView, Gravity.NO_GRAVITY, x, y)

        // 添加到生词本
        tvAdd.setOnClickListener {
            addToWordbook(word, isHanzi)
            pw.dismiss()
        }
        // 高亮 / 取消高亮：切换所选区域的黄色高亮状态，并立即持久化到该内容
        tvHighlight.setOnClickListener {
            val idAtClick = currentContentId
            val nowHighlighted = typingTextView.toggleHighlightFromSelection()
            saveHighlightRanges(idAtClick)
            Toast.makeText(
                this,
                if (nowHighlighted) "已高亮" else "已取消高亮",
                Toast.LENGTH_SHORT
            ).show()
            pw.dismiss()
        }
        // 复制：复制所选文本到系统剪贴板
        tvCopy.setOnClickListener {
            val sel = typingTextView.selectedText()
            if (sel.isNotEmpty()) {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("typing", sel))
                Toast.makeText(this, "已复制", Toast.LENGTH_SHORT).show()
            }
            // 复制后立即取消选中态：选区不应继续以蓝色选中样式保留，
            // 否则切到其它应用再回来时残留选区会吞掉第一次点击（表现为“点一下就跳过首行”）。
            // 复制属于非输入操作：视图必须停留在当前被复制的文本所在行，不能跳回首行。
            // 先记住当前滚动位置，清选区/关弹窗后原样恢复，保证阅读位置不被打断。
            val savedScrollY = typingScrollView.scrollY
            typingTextView.clearSelectionSilently()
            pw.dismiss()
            typingScrollView.post {
                if (typingScrollView.scrollY != savedScrollY) {
                    typingScrollView.scrollTo(0, savedScrollY)
                }
            }
        }

        // 非焦点 + 非外部可触摸：不拦截弹窗外的触摸，避免吞掉选中手柄的按下事件（否则无法拖动扩选）。
        // 弹窗的关闭由“点击按钮”或“点击正文其它位置（clearSelection -> onSelectionDismissed）”驱动，
        // 不再在 dismiss 时无条件清空选中，避免复用同一弹窗刷新时误清选中。
        pw.isOutsideTouchable = false
    }

    // 关闭查词/添加到生词本弹窗：除当前引用外，兜底清理所有仍在显示的实例，
    // 避免某个实例失去引用后继续悬浮在其它页面上（如返回关卡选择界面仍不消失）。
    private fun dismissWordLookupPopup() {
        val current = wordInfoPopup
        wordInfoPopup = null
        wordLookupActive = false
        val pending = liveWordPopups.toList()
        liveWordPopups.clear()
        for (popup in pending) {
            try {
                if (popup.isShowing) popup.dismiss()
            } catch (_: Exception) {
            }
        }
        if (current != null && current.isShowing) {
            try {
                current.dismiss()
            } catch (_: Exception) {
            }
        }
    }

    private fun isClickOnView(v: View, rawX: Int, rawY: Int): Boolean {
        val loc = IntArray(2)
        v.getLocationOnScreen(loc)
        return rawX >= loc[0] && rawX <= loc[0] + v.width && rawY >= loc[1] && rawY <= loc[1] + v.height
    }

    private fun getWordbookLines(isHanzi: Boolean): List<String> {
        val file = if (isHanzi) zhWordbookFile else enWordbookFile
        if (!file.exists()) return emptyList()
        return try {
            val json = file.readText()
            val arr = JSONArray(json)
            List(arr.length()) { arr.getString(it) }
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun addToWordbook(word: String, isHanzi: Boolean) {
        val file = if (isHanzi) zhWordbookFile else enWordbookFile
        val lines = getWordbookLines(isHanzi).toMutableList()
        val entry = buildWordbookLine(word, isHanzi)
        if (lines.contains(entry)) {
            Toast.makeText(this, "已在生词本中", Toast.LENGTH_SHORT).show()
            return
        }
        lines.add(entry)
        try {
            file.writeText(JSONArray(lines).toString())
            Toast.makeText(this, "已加入生词本", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "加入失败", Toast.LENGTH_SHORT).show()
        }
    }

    private fun buildWordbookLine(word: String, isHanzi: Boolean): String {
        return if (isHanzi) {
            val entry = queryHanzi(word[0])
            val pinyin = entry?.pinyin ?: ""
            val def = entry?.let { cleanDef(it.defs) } ?: NOT_FOUND_TXT
            "$word\t$pinyin\t$def"
        } else {
            val entry = queryEn(word)
            val phonetic = entry?.phonetic ?: ""
            val definition = entry?.let { cleanDef(it.definition) } ?: ""
            val translation = entry?.let { cleanDef(it.translation) } ?: ""
            "$word\t$phonetic\t$definition; $translation"
        }
    }


    private fun writeWordbookToUri(uri: Uri, isHanzi: Boolean) {
        val lines = getWordbookLines(isHanzi)
        try {
            contentResolver.openOutputStream(uri)?.use { out ->
                out.write(("\uFEFF").toByteArray(Charsets.UTF_8))
                for (l in lines) {
                    out.write((l + "\n").toByteArray(Charsets.UTF_8))
                }
            }
            Toast.makeText(this, "已导出 ${lines.size} 条", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            e.printStackTrace()
            Toast.makeText(this, "导出失败", Toast.LENGTH_SHORT).show()
        }
    }

    // ===== 生字本 / 生词本：查看与编辑 =====

    // 词条行格式：词 \t 拼音/音标 \t 释义
    private fun parseWordbookLine(line: String): Array<String> {
        val parts = line.split("\t")
        return arrayOf(
            parts.getOrNull(0) ?: "",
            parts.getOrNull(1) ?: "",
            parts.getOrNull(2) ?: ""
        )
    }

    private fun composeWordbookLine(word: String, pron: String, def: String): String {
        return "$word\t$pron\t$def"
    }

    private fun saveWordbookLines(isHanzi: Boolean, lines: List<String>): Boolean {
        val file = if (isHanzi) zhWordbookFile else enWordbookFile
        return try {
            file.writeText(JSONArray(lines).toString())
            true
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    // 单条词条编辑框（新增/修改共用）
    private fun showEditWordbookEntry(
        title: String,
        word: String,
        pron: String,
        def: String,
        onSave: (String, String, String) -> Unit
    ) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(4))
        }
        val etWord = EditText(this).apply {
            hint = getString(R.string.wordbook_field_word)
            setText(word)
            setSingleLine(true)
        }
        val etPron = EditText(this).apply {
            hint = getString(R.string.wordbook_field_pron)
            setText(pron)
            setSingleLine(true)
        }
        val etDef = EditText(this).apply {
            hint = getString(R.string.wordbook_field_def)
            setText(def)
            minLines = 2
            gravity = Gravity.TOP
        }
        box.addView(etWord)
        box.addView(etPron)
        box.addView(etDef)

        val dialog = AlertDialog.Builder(this)
            .setTitle(title)
            .setView(box)
            .setPositiveButton(R.string.wordbook_confirm, null)
            .setNegativeButton(R.string.wordbook_cancel, null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val w = etWord.text.toString().trim()
                if (w.isEmpty()) {
                    Toast.makeText(this, R.string.wordbook_word_required, Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                onSave(w, etPron.text.toString().trim(), etDef.text.toString().trim())
                dialog.dismiss()
            }
        }
        dialog.show()
    }

    private fun showWordbookDialog(isHanzi: Boolean) {
        val lines = getWordbookLines(isHanzi).toMutableList()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(8))
        }
        val countText = TextView(this).apply {
            textSize = 12f
            setTextColor(getColor(R.color.text_secondary))
            setPadding(0, 0, 0, dp(8))
        }
        val listContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply { addView(listContainer) }

        root.addView(countText)
        root.addView(
            scroll,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (resources.displayMetrics.heightPixels * 0.5f).toInt()
            )
        )

        val dialog = AlertDialog.Builder(this)
            .setTitle(if (isHanzi) R.string.wordbook_zh_title else R.string.wordbook_en_title)
            .setView(root)
            .setPositiveButton(R.string.wordbook_add, null)
            .setNegativeButton(R.string.wordbook_close, null)
            .create()

        // 先声明再赋值，避免两个本地函数互相前向引用
        var rebuild: () -> Unit = {}

        fun persistAndRebuild(updated: List<String>) {
            if (!saveWordbookLines(isHanzi, updated)) {
                Toast.makeText(this, R.string.wordbook_save_fail, Toast.LENGTH_SHORT).show()
                return
            }
            lines.clear()
            lines.addAll(updated)
            rebuild()
            renderWordbookButtons()
        }

        rebuild = {
            listContainer.removeAllViews()
            countText.text = getString(R.string.wordbook_count_format, lines.size)
            if (lines.isEmpty()) {
                listContainer.addView(TextView(this).apply {
                    text = getString(R.string.wordbook_empty)
                    textSize = 13f
                    setTextColor(getColor(R.color.text_secondary))
                    setPadding(0, dp(16), 0, dp(16))
                })
            } else {
                lines.forEachIndexed { index, line ->
                    val parts = parseWordbookLine(line)
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(0, dp(6), 0, dp(6))
                    }
                    val texts = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        layoutParams = LinearLayout.LayoutParams(
                            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
                        )
                        setPadding(0, dp(4), 0, dp(4))
                    }
                    texts.addView(TextView(this).apply {
                        text = if (parts[1].isEmpty()) parts[0] else "${parts[0]}  ${parts[1]}"
                        textSize = 15f
                        setTextColor(getColor(R.color.text_primary))
                        setTypeface(typeface, Typeface.BOLD)
                    })
                    if (parts[2].isNotEmpty()) {
                        texts.addView(TextView(this).apply {
                            text = parts[2]
                            textSize = 12f
                            setTextColor(getColor(R.color.text_secondary))
                            setPadding(0, dp(2), 0, 0)
                        })
                    }
                    texts.setOnClickListener {
                        showEditWordbookEntry(
                            getString(R.string.wordbook_dialog_edit),
                            parts[0], parts[1], parts[2]
                        ) { w, p, d ->
                            val updated = lines.toMutableList()
                            updated[index] = composeWordbookLine(w, p, d)
                            persistAndRebuild(updated)
                            Toast.makeText(this, R.string.wordbook_saved, Toast.LENGTH_SHORT).show()
                        }
                    }
                    row.addView(texts)

                    val del = TextView(this).apply {
                        text = "✕"
                        textSize = 15f
                        setTextColor(getColor(R.color.text_secondary))
                        setPadding(dp(12), dp(6), dp(4), dp(6))
                    }
                    del.setOnClickListener {
                        AlertDialog.Builder(this)
                            .setTitle(R.string.wordbook_delete_title)
                            .setMessage(getString(R.string.wordbook_delete_msg, parts[0]))
                            .setPositiveButton(R.string.wordbook_confirm) { _, _ ->
                                val updated = lines.toMutableList()
                                updated.removeAt(index)
                                persistAndRebuild(updated)
                                Toast.makeText(this, R.string.wordbook_deleted, Toast.LENGTH_SHORT).show()
                            }
                            .setNegativeButton(R.string.wordbook_cancel, null)
                            .show()
                    }
                    row.addView(del)
                    listContainer.addView(row)
                }
            }
        }
        rebuild()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                showEditWordbookEntry(
                    getString(
                        if (isHanzi) R.string.wordbook_dialog_add_zh else R.string.wordbook_dialog_add_en
                    ),
                    "", "", ""
                ) { w, p, d ->
                    val updated = lines.toMutableList()
                    updated.add(composeWordbookLine(w, p, d))
                    persistAndRebuild(updated)
                    Toast.makeText(this, R.string.wordbook_saved, Toast.LENGTH_SHORT).show()
                }
            }
        }
        dialog.show()
    }

    // ===== Practice =====

    private fun initPractice() {
        val content = getContent(currentContentId)
        if (content == null) {
            showModal(getString(R.string.title_cannot_empty), getString(R.string.msg_select_content)) {
                selectMode = true
                showPage("contentList")
                renderContentList()
            }
            return
        }

        stopTimer()
        stopCursorBlink()
        isRunning = false
        isFinished = false
        elapsed = 0
        userInput = ""
        // 新练习：光标回到末尾（取消任何残留的中间插入点）
        if (::typingTextView.isInitialized) typingTextView.setCaretVisibleIndex(-1)
        // 换内容后清掉正文索引/统计增量缓存（首次调用会按新正文重建）
        idxFor = null
        statTextFor = null
        statInputFor = null
        statCorrect = 0
        statWrong = 0
        statCovered = 0
        userVisLenFor = null

        // 更新练习页标题：五笔关卡模式显示"分类-第X关-练习模式"
        if (isWubiPractice && practiceReturnPage == "wubiLevels") {
            val levelNum = currentContentId.removePrefix("wubi_${wubiCategory}_").toIntOrNull() ?: 1
            val categoryName = when (wubiCategory) {
                "single" -> "单字"
                "chengyu" -> "成语"
                "xiehouyu" -> "歇后语"
                "phrase" -> "词组"
                else -> "单字"
            }
            practicePageTitle.text = "${categoryName}-第${levelNum}关-练习模式"
        } else if (currentContentId.startsWith("en")) {
            // 英文练习：显示短篇标题
            val t = content.optString("title","")
            practicePageTitle.text = if (t.isEmpty()) getString(R.string.practice_title) else t
        } else {
            practicePageTitle.text = getString(R.string.practice_title)
        }

        statTime.text = "00:00"
        statTime.setTextColor(Color.parseColor("#CC000000"))
        statProgress.text = "0%"
        statSpeed.text = "0"
        statAcc.text = "0%"
        practiceHint.text = getString(R.string.practice_hint)

        hiddenInput.setText("")
        // 进入练习页默认阅读态：光标不显示、不闪烁、不聚焦输入框
        inputModeActive = false
        cursorVisible = false

        // 用 currentContentText() 取正文：与后续每次刷新使用同一 String 实例，
        // 否则每按键都会被记账为“正文变化”并触发全篇重新排版（大文本明显卡顿）。
        val text = currentContentText() ?: content.getString("content")
        typingTextView.setTextData(text, userInput, cursorVisible)
        // 阅读态就按内容选好 inputType：英文禁用候选联想，避免空格被候选吞掉、快速输入丢字
        applyInputTypeForContent()
        // 进入练习即恢复该内容已保存的高亮（强制刷新，保证退出后再进入仍显示）
        highlightContentId = ""
        restoreHighlightsIfNeeded()
        updateHints(text)
        updateCharCount(text)
        stopCursorBlink()

        // 阅读态：不自动聚焦、不弹软键盘，只可阅读与长按（复制/高亮/加生词本）。
        // 输入模式只能通过点击提示行「点击此地即开始输入」进入。
        applyKeyboardMode()

        // 五笔关卡练习模式：右上角按钮改为"返回"
        // 普通练习页底部"重新开始/返回首页"按钮已移除，页面切换由右上角按钮与系统返回承担
        val selectBtn = findViewById<Button>(R.id.btn_select_content)
        if (isWubiPractice) {
            selectBtn.text = getString(R.string.btn_back)
        } else {
            selectBtn.text = getString(R.string.practice_select_content)
        }
    }

    // 需输入的字符数：忽略空白分隔符（空格/换行等用户不输入）
    private fun isSkippableChar(c: Char): Boolean {
        // 仅换行无法由键盘输入，自动跳过；空格类字符（普通空格/全角空格/薄空格）
        // 必须由用户手动输入，输入后对应素材字符才会判定为正确并变绿。
        return c == 10.toChar() || c == 13.toChar()
    }

    // 字符等价匹配：普通空格、全角空格(U+3000)、薄空格(U+2009)等空格类字符互相等价，
    // 用户在手机上按一次空格键即可匹配素材中的各类空格。
    private fun charsMatch(a: Char, b: Char): Boolean {
        if (a == b) return true
        return a.isWhitespace() && b.isWhitespace()
    }

    // 正文可见字符索引缓存：正文（去换行）字符序列 + 每个可见字符在正文中的下标。
    // 1 万字符时每次按键都要多次全文扫描（定位光标、统计正确/错误、字数），
    // 这里按正文实例缓存一次，之后取用为 O(1)，追加输入时统计只处理新增部分。
    private var idxFor: String? = null
    private var idxChars: CharArray = CharArray(0)
    private var idxPos: IntArray = IntArray(0)

    private fun ensureContentIndex(text: String) {
        // 同一实例直接命中；内容相同但实例不同（JSON 重新取值）也视为同一正文，
        // 避免每次按键重建索引（重建需一次全文扫描并分配两个数组）。
        val cached = idxFor
        if (cached === text) return
        if (cached != null && cached.length == text.length && cached == text) {
            idxFor = text
            return
        }
        var n = 0
        for (c in text) if (!isSkippableChar(c)) n++
        val chars = CharArray(n)
        val pos = IntArray(n)
        var k = 0
        for (i in text.indices) {
            val c = text[i]
            if (isSkippableChar(c)) continue
            chars[k] = c
            pos[k] = i
            k++
        }
        idxChars = chars
        idxPos = pos
        idxFor = text
        // 正文变化后，历史统计结果失效
        statTextFor = null
        statInputFor = null
        statCorrect = 0
        statWrong = 0
        statCovered = 0
    }

    // 已输入可见字符数缓存（同一 userInput 实例只统计一次）
    private var userVisLenFor: String? = null
    private var userVisLen = 0

    private fun userVisibleLength(): Int {
        val s = userInput
        val cachedInput = userVisLenFor
        if (cachedInput === s) return userVisLen
        if (cachedInput != null && cachedInput.length == s.length && cachedInput == s) {
            userVisLenFor = s
            return userVisLen
        }
        var n = 0
        for (c in s) if (!isSkippableChar(c)) n++
        userVisLenFor = s
        userVisLen = n
        return n
    }

    // 统计增量状态：按键通常是尾部追加，只需比对新增部分
    private var statTextFor: String? = null
    private var statInputFor: String? = null
    private var statCorrect = 0
    private var statWrong = 0
    private var statCovered = 0

    // 说明：原 inputableCountCached / visibleCharsOf（按字符串实例缓存全文 filter 结果）
    // 已被上面的“正文可见字符索引 + 增量统计”取代，这里不再保留，避免每键构造 1 万字级副本。

    // 刷新“字数:xxx”（当前练习内容的可输入字数）
    // 当前正文缓存：每次按键都会用到，避免重复 getContent（JSON 扫描 / 资源读取）
    private var cachedContentId: String? = null
    private var cachedContentText: String = ""

    private fun currentContentText(): String? {
        if (cachedContentId == currentContentId && cachedContentText.isNotEmpty()) {
            return cachedContentText
        }
        val obj = getContent(currentContentId) ?: return null
        val t = obj.optString("content", "")
        if (t.isEmpty()) return null
        cachedContentId = currentContentId
        cachedContentText = t
        return t
    }

    private var lastCharCountShown = -1

    private fun updateCharCount(text: String) {
        if (!::charCount.isInitialized) return
        ensureContentIndex(text)
        val n = idxChars.size
        // 每次按键字数都不变：跳过 getString + setText（避免无谓布局/分配）
        if (lastCharCountShown == n) return
        lastCharCountShown = n
        charCount.text = getString(R.string.char_count_format, n)
    }

    private fun updateTextDisplay(keepScroll: Boolean = false) {
        // 走 currentContentText 缓存（与 initPractice 传入同一 String 实例）：
        // 否则每次按键都要 JSON 扫描取正文，且新实例会让 TypingTextView 判定“正文变化”
        // 而重新做整篇排版（1 万字文本下表现为明显卡顿）。
        val text = currentContentText() ?: return
        typingTextView.setTextData(text, userInput, cursorVisible)
        // 输入/界面刷新时补上高亮恢复（同一内容只恢复一次，不会覆盖本次手动改动）
        restoreHighlightsIfNeeded()
        updateHints(text)
        updateCharCount(text)
        // 仅在输入内容变化时自动滚动到当前行；光标闪烁(keepScroll=true)时保留用户手动滚动位置
        if (!keepScroll) {
            autoScrollToCurrent()
        }
    }

    private fun autoScrollToCurrent() {
        if (isFinished) return
        val text = currentContentText() ?: return

        // 光标对应的正文下标（按非空白字符对齐，与光标/五笔编码一致）
        val caretIdx = currentHintIndex(text)
        if (caretIdx < 0) return

        val rowHeight = typingTextView.rowHeight
        val scrollViewHeight = typingScrollView.height
        if (rowHeight <= 0f || scrollViewHeight <= 0) return

        // 光标所在行：统一取真实排版行（与光标绘制行号一致，含空格换行造成的不等宽行）
        val currentRow = typingTextView.rowOfIndex(caretIdx)
        // 每个“行”内包含“原文行 + 输入行”，故以整行高度为边界，保证两者都完整可见
        val rowTop = (typingTextView.topPadding + currentRow * rowHeight).toInt()
        val rowBottom = (rowTop + rowHeight).toInt()

        // 内容总高度，用于夹取滚动目标，避免滚出底部空白
        val contentHeight = (typingTextView.topPadding + typingTextView.totalRows() * rowHeight).toInt()
        val maxScroll = (contentHeight - scrollViewHeight).coerceAtLeast(0)

        val scrollY = typingScrollView.scrollY
        val viewportBottom = scrollY + scrollViewHeight
        val margin = (rowHeight * 0.25f).toInt()

        when {
            // 当前行底部超出可视区：向下滚动，使整行（含输入行）完整显示在底部之上
            rowBottom + margin > viewportBottom -> {
                val target = (rowBottom + margin - scrollViewHeight).coerceIn(0, maxScroll)
                if (target != scrollY) typingScrollView.smoothScrollTo(0, target)
            }
            // 当前行顶部被上边缘遮挡：向上滚动，使整行完整显示
            rowTop - margin < scrollY -> {
                val target = (rowTop - margin).coerceIn(0, maxScroll)
                if (target != scrollY) typingScrollView.smoothScrollTo(0, target)
            }
            // 否则：当前行已完整可见，保持用户当前滚动位置
        }
    }

    private fun startCursorBlink() {
        handler.removeCallbacks(cursorRunnable)
        cursorVisible = true
        handler.post(cursorRunnable)
    }

    private fun stopCursorBlink() {
        handler.removeCallbacks(cursorRunnable)
    }

    // 进入输入模式：阅读态 -> 输入态（弹软键盘、光标开始闪烁）
    // 英文练习关闭输入法联想与候选：候选栏会吞掉空格（空格变成选中候选），
    // 组合态还会在快速输入时丢字母。VISIBLE_PASSWORD + NO_SUGGESTIONS 保证逐键直接可见。
    private fun applyInputTypeForContent() {
        if (!::hiddenInput.isInitialized) return
        val english = ::typingTextView.isInitialized && typingTextView.isEnglishMode()
        val newType = if (english) {
            android.text.InputType.TYPE_CLASS_TEXT or
                    android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or
                    android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        } else {
            android.text.InputType.TYPE_CLASS_TEXT or
                    android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                    android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        if (hiddenInput.inputType != newType) {
            isSyncingHiddenInput = true
            try {
                hiddenInput.inputType = newType
                hiddenInput.setSelection(hiddenInput.text.length)
            } catch (_: Exception) {
            } finally {
                isSyncingHiddenInput = false
            }
        }
    }

    // 把隐藏输入框的插入点（原始字符下标）换算为“可见字符下标”并同步给正文视图。
    // 视图按该下标把蓝色光标画在对应目标字符的槽位上；等于可见总数时传 -1（跟随末尾）。
    private fun syncCaretToView() {
        if (!::typingTextView.isInitialized) return
        val text = hiddenInput.text?.toString() ?: ""
        val sel = try { hiddenInput.selectionStart } catch (_: Exception) { -1 }
        if (sel < 0) {
            typingTextView.setCaretVisibleIndex(-1)
            return
        }
        val upto = sel.coerceIn(0, text.length)
        var vis = 0
        for (i in 0 until upto) if (!isSkippableChar(text[i])) vis++
        var total = vis
        for (i in upto until text.length) if (!isSkippableChar(text[i])) total++
        typingTextView.setCaretVisibleIndex(if (vis >= total) -1 else vis)
    }

    private fun enterInputMode() {
        if (isFinished) return
        if (::typingTextView.isInitialized) typingTextView.clearSelectionSilently()
        inputModeActive = true
        cursorVisible = true
        updateTextDisplay(keepScroll = true)
        // 必须在正文加载之后：需按 setTextData 判定的排版模式选择 inputType
        applyInputTypeForContent()
        startCursorBlink()
        focusInput(keepScroll = true)
    }

    private fun focusInput(keepScroll: Boolean = false) {
        hiddenInput.showSoftInputOnFocus = !hasHardKeyboard()
        hiddenInput.requestFocus()
        if (hasHardKeyboard()) {
            // 蓝牙/物理键盘已连接：不弹软键盘，保持全屏干净，直接物理按键输入
            hideKeyboard()
        } else {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(hiddenInput, InputMethodManager.SHOW_IMPLICIT)
        }
        if (!isFinished) {
            practiceHint.text = getString(R.string.inputting)
        }
        // 开始输入前（尚未输入任何字符）：确保第一行完整显示在可视区顶部。
        // keepScroll=true 时保持当前滚动位置，避免高亮等非输入操作把视图拉回首行。
        if (!keepScroll && userInput.isEmpty()) {
            typingScrollView.post { typingScrollView.scrollTo(0, 0) }
        }
    }

    // 文本变化回调内同步输入框内容时置位，避免递归触发监听
    private var isSyncingHiddenInput = false

    // 在 TextWatcher 回调里不要用 setText 重置输入框：那会清掉输入法的组合态，
    // 快速输入时会丢字母、丢空格，甚至与还在处理的按键事件互相覆盖而乱序。
    // 这里改为就地删除多余字符，不做全量替换。
    private fun truncateHiddenInputSilently(target: CharSequence) {
        val editable = hiddenInput.text ?: return
        if (editable.toString() == target.toString()) return
        isSyncingHiddenInput = true
        try {
            if (editable.length > target.length) {
                editable.delete(target.length, editable.length)
            } else {
                editable.append(target, editable.length, target.length)
            }
        } catch (_: Exception) {
        } finally {
            isSyncingHiddenInput = false
        }
    }

    private fun handleInput(text: String) {
        // 正文走 contentId 缓存：每次按键不再重复查 JSON / 读资源
        val originalText = currentContentText() ?: return
        val prevInput = userInput
        val prevLen = userInput.length

        if (!isRunning && text.isNotEmpty()) {
            isRunning = true
            startTime = System.currentTimeMillis()
            elapsed = 0
            practiceHint.text = getString(R.string.inputting)
            startTimer()
        }

        // 练习内容需输入的字符数：忽略空白分隔符（空格/换行等用户不输入）
        val enMode = typingTextView.isEnglishContent
        ensureContentIndex(originalText)
        val needLen = idxChars.size
        // Limit input length
        // 中文按“非空白字符”计数，并去除输入中的空白，避免正文分隔空格或键盘/输入法产生的隐形空白
        // 把长度撑到正文长度而误判“已完成”（英文按原长度处理，空格有意义）。
        userInput = if (enMode) {
            // 英文：空格必须由用户输入，但换行无法输入需剔除，长度按可输入字符数限制
            // 绝大多数按键输入不含换行：无换行时直接用原串，省掉一次 10KB 级字符串分配
            val noBreak = if (text.indexOf(10.toChar()) >= 0 || text.indexOf(13.toChar()) >= 0) {
                text.filter { it != 10.toChar() && it != 13.toChar() }
            } else {
                text
            }
            val limited = if (noBreak.length > needLen) noBreak.substring(0, needLen) else noBreak
            if (limited !== text) {
                truncateHiddenInputSilently(limited)
            }
            limited
        } else {
            val sanitized = if (text.indexOf(10.toChar()) >= 0 || text.indexOf(13.toChar()) >= 0) {
                text.filter { !isSkippableChar(it) }
            } else {
                text
            }
            val limited = if (sanitized.length > needLen) sanitized.substring(0, needLen) else sanitized
            if (limited !== text) {
                truncateHiddenInputSilently(limited)
            }
            limited
        }

// 键盘音效：对 hiddenInput 新旧文本差异字符播放敲击/错误音。
        // IME（拼音/五笔）commit 字母时会先替换已有字母（例如 nih → ni → nihao）。
        // 用 LCP（最长公共前缀）找到新旧文本真正不同的部分，仅对差异字符播放音效。
        if (originalText.isNotEmpty()) {
            // 键盘音效：输入与正文按“非空白字符”对齐（正文分隔空格用户不输入），避免错位误报
            // 只为本次新增字符播音效：原先每键都构造三份 1 万字级“去空白副本”，
            // 大文本下光字符串分配就足以造成输入卡顿，这里改为按下标原地比较。
            val minRaw = minOf(prevInput.length, userInput.length)
            var rawLcp = 0
            while (rawLcp < minRaw && prevInput[rawLcp] == userInput[rawLcp]) rawLcp++
            var r = 0
            for (i in 0 until rawLcp) if (!isSkippableChar(prevInput[i])) r++
            val origVis = idxChars
            for (i in rawLcp until userInput.length) {
                val gotC = userInput[i]
                if (isSkippableChar(gotC)) continue
                val expectC = if (r < origVis.size) origVis[r] else null
                // IME（拼音/五笔）组合过程中会先出现字母：目标不是字母时视为组合过程，不播音效
                if (gotC.isAsciiLetter() && (expectC == null || !expectC.isAsciiLetter())) {
                    continue
                }
                playKeySound(expectC != null && charsMatch(gotC, expectC))
                r++
            }
        }

        updateTextDisplay()
        updateStats(originalText)

        // Check completion：按“非空白字符”判断是否已输入完所有需输入的字符（避免空白误判提前完成）
        val typedLen = userVisibleLength()
        if (needLen > 0 && typedLen >= needLen && !isFinished) {
            isFinished = true
            stopTimer()
            stopCursorBlink()
            hideKeyboard()
            practiceHint.text = getString(R.string.completed)

            val stats = recalcStats(originalText)
            updateHints(originalText)
            val secs = if (elapsed > 0) elapsed else 1
            val speed = Math.round(stats[0].toFloat() / secs * 60)
            val acc = if (stats[0] + stats[1] > 0) Math.round(stats[0].toFloat() / (stats[0] + stats[1]) * 100) else 0
            saveRecord(stats[0], acc, speed)

            // 五笔关卡：完成一次则累加该关卡完成次数
            if (isWubiPractice && practiceReturnPage == "wubiLevels") {
                when {
                    currentContentId.startsWith("wubi_single_") -> {
                        val level = currentContentId.removePrefix("wubi_single_").toIntOrNull()
                        if (level != null) incrementWubiLevelDone("wubi_single_done", level)
                    }
                    currentContentId.startsWith("wubi_xiehouyu_") -> {
                        val level = currentContentId.removePrefix("wubi_xiehouyu_").toIntOrNull()
                        if (level != null) incrementWubiLevelDone("wubi_xiehouyu_done", level)
                    }
                    currentContentId.startsWith("wubi_chengyu_") -> {
                        val level = currentContentId.removePrefix("wubi_chengyu_").toIntOrNull()
                        if (level != null) incrementWubiLevelDone("wubi_chengyu_done", level)
                    }
                    currentContentId.startsWith("wubi_phrase_") -> {
                        val level = currentContentId.removePrefix("wubi_phrase_").toIntOrNull()
                        if (level != null) incrementWubiLevelDone("wubi_phrase_done", level)
                    }
                }
            }

            showModal(
                getString(R.string.modal_complete),
                "速度：$speed 字/分\n正确率：$acc%\n正确：${stats[0]} 字\n错误：${stats[1]} 字\n用时：$secs 秒"
            ) {
                updateChallengePage()
            }
        }
    }

    private fun hideKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(hiddenInput.windowToken, 0)
    }

    // 外接（蓝牙/物理）键盘适配：已连接硬件键盘时禁止软键盘弹出，避免输入法候选栏占用练习区，
    // 让练习内容获得完整空间；未连接时恢复软键盘输入。
    private fun applyKeyboardMode() {
        if (!::hiddenInput.isInitialized) return
        val hard = hasHardKeyboard()
        hiddenInput.showSoftInputOnFocus = !hard
        if (hard) hideKeyboard()
    }

    private fun recalcStats(text: String): IntArray {
        // 输入与正文逐字符对齐统计（换行自动跳过，空格需用户输入且空格类字符等价）。
        // 1 万字文本每次按键都全文重算会累积成卡顿：这里按正文/输入实例缓存结果，
        // 输入为纯追加时只比对新增字符，只有删除/整体替换才回退到全量统计。
        ensureContentIndex(text)
        val chars = idxChars
        val cur = userInput
        if (statTextFor === text && statInputFor === cur) {
            return intArrayOf(statCorrect, statWrong)
        }
        if (statTextFor === text && statInputFor != null && cur.startsWith(statInputFor!!)) {
            var r = statCovered
            var c = statCorrect
            var w = statWrong
            val from = statInputFor!!.length
            for (i in from until cur.length) {
                val ch = cur[i]
                if (isSkippableChar(ch)) continue
                if (r >= chars.size) break
                if (charsMatch(ch, chars[r])) c++ else w++
                r++
            }
            statCorrect = c
            statWrong = w
            statCovered = r
        } else {
            var r = 0
            var c = 0
            var w = 0
            for (ch in cur) {
                if (isSkippableChar(ch)) continue
                if (r >= chars.size) break
                if (charsMatch(ch, chars[r])) c++ else w++
                r++
            }
            statCorrect = c
            statWrong = w
            statCovered = r
        }
        statTextFor = text
        statInputFor = cur
        return intArrayOf(statCorrect, statWrong)
    }

    private fun updateStats(text: String) {
        val stats = recalcStats(text)
        // 进度按“需输入字符数”计算：仅换行不计入，空格计入需输入
        ensureContentIndex(text)
        val totalLen = idxChars.size
        val typedLen = userVisibleLength()
        val prog = if (totalLen > 0) Math.min(100, Math.round(typedLen.toFloat() / totalLen * 100)) else 0
        // 四项统计每次按键都会被刷：先比对字符串再决定是否 setText，
        // TextView.setText 会触发请求布局/重绘，值没变时纯属浪费（定时器 200ms 一次尤其明显）。
        setTextIfChanged(statProgress, "$prog%")

        val acc = if (stats[0] + stats[1] > 0) Math.round(stats[0].toFloat() / (stats[0] + stats[1]) * 100) else 0
        setTextIfChanged(statAcc, "$acc%")

        val secs = if (elapsed > 0) elapsed else 1
        val speed = Math.round(stats[0].toFloat() / secs * 60)
        setTextIfChanged(statSpeed, "$speed")

        if (practiceMode == "timed") {
            val remain = 60 - elapsed
            val min = remain / 60
            val sec = remain % 60
            val timeStr = String.format("%02d:%02d", min, sec)
            setTextIfChanged(statTime, timeStr)
            statTime.setTextColor(if (remain <= 10) colorStatTimeWarn else colorStatTimeNormal)
        }
    }

    // 仅在文本确实变化时写入，避免无谓的 measure/layout/draw。
    private fun setTextIfChanged(tv: TextView, value: String) {
        // 直接用 contentEquals 比较，省掉每次 tv.text.toString() 的临时字符串分配
        if (!tv.text.contentEquals(value)) tv.text = value
    }

    // ===== Timer =====

    private fun startTimer() {
        if (timerRunnable != null) return
        timerRunnable = object : Runnable {
            // 上一次已刷新的整秒数：200ms 一拍但界面只按秒变化，
            // 秒数没变时不再无条件 setText（否则每秒 5 次布局请求 + 字符串分配）。
            private var lastElapsed = -1
            override fun run() {
                if (!isRunning) return
                val nowElapsed = ((System.currentTimeMillis() - startTime) / 1000).toInt()
                if (nowElapsed != lastElapsed) {
                    lastElapsed = nowElapsed
                    elapsed = nowElapsed

                    if (practiceMode == "timed") {
                        if (elapsed >= 60) {
                            stopTimer()
                            finishTimedPractice()
                            return
                        }
                        val remain = 60 - elapsed
                        val min = remain / 60
                        val sec = remain % 60
                        setTextIfChanged(statTime, String.format("%02d:%02d", min, sec))
                        val warnColor = if (remain <= 10) colorStatTimeWarn else colorStatTimeNormal
                        if (statTime.currentTextColor != warnColor) statTime.setTextColor(warnColor)
                    } else {
                        val min = elapsed / 60
                        val sec = elapsed % 60
                        setTextIfChanged(statTime, String.format("%02d:%02d", min, sec))
                    }

                    // 走 currentContentText() 缓存，不再每 200ms 反序列化/扫描一次 JSON 内容：
                    // 定时器只为推进时间与速度显示，正文不变就没有必要重复取内容。
                    val text = currentContentText()
                    if (text != null) {
                        updateStats(text)
                    }
                }

                handler.postDelayed(this, 200)
            }
        }
        handler.postDelayed(timerRunnable!!, 200)
    }

    private fun stopTimer() {
        timerRunnable?.let { handler.removeCallbacks(it) }
        timerRunnable = null
    }

    private fun finishTimedPractice() {
        isRunning = false
        isFinished = true
        stopCursorBlink()
        hideKeyboard()
        practiceHint.text = getString(R.string.time_up)

        val content = getContent(currentContentId) ?: return
        val text = content.getString("content")
        val raw = hiddenInput.text.toString()
        ensureContentIndex(text)
        val needLen = idxChars.size
        userInput = if (typingTextView.isEnglishContent) {
            val noBreak = raw.filter { it != 10.toChar() && it != 13.toChar() }
            if (noBreak.length > needLen) noBreak.substring(0, needLen) else noBreak
        } else {
            val sanitized = if (raw.any { isSkippableChar(it) }) raw.filter { !isSkippableChar(it) } else raw
            if (sanitized.length > needLen) sanitized.substring(0, needLen) else sanitized
        }
        if (userInput != raw) hiddenInput.setText(userInput)

        val stats = recalcStats(text)
        updateTextDisplay()

        val secs = 60
        val speed = Math.round(stats[0].toFloat() / secs * 60)
        val acc = if (stats[0] + stats[1] > 0) Math.round(stats[0].toFloat() / (stats[0] + stats[1]) * 100) else 0
        saveRecord(stats[0], acc, speed)
        updateStats(text)

        showModal(
            getString(R.string.modal_timeout),
            "速度：$speed 字/分\n正确率：$acc%\n正确：${stats[0]} 字\n错误：${stats[1]} 字"
        ) {
            updateChallengePage()
        }
    }

    // ===== Records =====

    private fun saveRecord(correct: Int, acc: Int, speed: Int) {
        val content = getContent(currentContentId)
        val stats = recalcStats(content?.optString("content", "") ?: "")

        val record = JSONObject()
        record.put("id", "r${System.currentTimeMillis()}")
        record.put("contentId", currentContentId)
        record.put("contentTitle", content?.optString("title") ?: "未知")
        record.put("mode", practiceMode)
        record.put("speed", speed)
        record.put("accuracy", acc)
        record.put("correctChars", correct)
        record.put("wrongChars", stats[1])
        record.put("totalChars", correct + stats[1])
        record.put("duration", elapsed)
        record.put("date", System.currentTimeMillis())

        val records = appData.optJSONArray("records") ?: JSONArray()
        records.put(record)
        appData.put("records", records)
        saveData()
    }

    private fun renderRecords() {
        recordsContainer.removeAllViews()
        val records = appData.optJSONArray("records") ?: JSONArray()

        if (records.length() == 0) {
            val emptyView = TextView(this).apply {
                text = getString(R.string.empty_records)
                setTextColor(Color.parseColor("#59000000"))
                textSize = 14f
                gravity = android.view.Gravity.CENTER
                setPadding(0, 80, 0, 80)
            }
            recordsContainer.addView(emptyView)
            return
        }

        // Reverse order
        for (i in records.length() - 1 downTo 0) {
            val r = records.getJSONObject(i)
            val item = createRecordItemView(r)
            recordsContainer.addView(item)
        }
    }

    private fun createRecordItemView(r: JSONObject): View {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 24, 0, 24)
        }

        val leftLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val titleView = TextView(this).apply {
            text = r.optString("contentTitle", "未知")
            textSize = 15f
            setTextColor(Color.parseColor("#CC000000"))
            typeface = Typeface.DEFAULT_BOLD
        }

        val date = java.util.Date(r.optLong("date"))
        val cal = java.util.Calendar.getInstance()
        cal.time = date
        val dateStr = String.format(
            "%d月%d日 %02d:%02d",
            cal.get(java.util.Calendar.MONTH) + 1,
            cal.get(java.util.Calendar.DAY_OF_MONTH),
            cal.get(java.util.Calendar.HOUR_OF_DAY),
            cal.get(java.util.Calendar.MINUTE)
        )
        val modeLabel = if (r.optString("mode") == "timed") "限时" else "普通"
        val metaStr = "$dateStr · ${modeLabel}模式 · 正确率${r.optInt("accuracy")}% "

        val metaView = TextView(this).apply {
            text = metaStr
            textSize = 11f
            setTextColor(Color.parseColor("#80000000"))
        }

        leftLayout.addView(titleView)
        leftLayout.addView(metaView)

        val rightLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = android.view.Gravity.CENTER_HORIZONTAL or android.view.Gravity.CENTER_VERTICAL
        }

        val speedView = TextView(this).apply {
            text = "${r.optInt("speed")}"
            textSize = 16f
            setTextColor(Color.parseColor("#E65C53"))
            typeface = Typeface.DEFAULT_BOLD
            gravity = android.view.Gravity.CENTER
        }

        val unitView = TextView(this).apply {
            text = getString(R.string.chars_per_min)
            textSize = 11f
            setTextColor(Color.parseColor("#80000000"))
            gravity = android.view.Gravity.CENTER
        }

        rightLayout.addView(speedView)
        rightLayout.addView(unitView)

        layout.addView(leftLayout)
        layout.addView(rightLayout)

        // Divider
        val divider = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 1
            ).also { it.setMargins(0, 0, 0, 0) }
            setBackgroundColor(Color.parseColor("#14000000"))
        }

        val wrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        wrapper.addView(layout)
        wrapper.addView(divider)

        return wrapper
    }

    private fun clearRecords() {
        AlertDialog.Builder(this)
            .setMessage(getString(R.string.confirm_clear_records))
            .setPositiveButton("确定") { _, _ ->
                appData.put("records", JSONArray())
                saveData()
                renderRecords()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    // ===== Content Management =====

    private fun getContent(id: String): JSONObject? {
        // 英文练习：自定义文章（id 以 en_custom_article_ 开头，须先于英文短篇分支判断）
        if (id.startsWith("en_custom_article_")) {
            val enArts = appData.optJSONArray("englishCustomArticles") ?: return null
            for (i in 0 until enArts.length()) {
                val c = enArts.getJSONObject(i)
                if (c.optString("id") == id) return c
            }
            return null
        }
        // 英文练习专项：按 id 从 assets/preset_english 读取，不写入 contents 列表
        if (id.startsWith("en")) {
            return getEnglishStory(id)
        }
        // 命中 id 索引直接返回（预置/自定义内容/五笔关卡对象都在内）
        contentIndex[id]?.let { return it }
        // 五笔打字专项关卡内容：无需进入 contents 列表，直接按 id 生成
        // 关卡内容来自 assets，生成后对象不可变，可放心缓存到 contentIndex
        if (id.startsWith("wubi_single_")) {
            val level = id.removePrefix("wubi_single_").toIntOrNull() ?: return null
            if (level in 1..WUBI_SINGLE_LEVELS) {
                val text = wubiSingleLevels.getOrNull(level - 1) ?: return null
                val obj = JSONObject()
                obj.put("id", id)
                obj.put("title", "五笔单字·第${level}关")
                obj.put("content", text)
                contentIndex[id] = obj
                return obj
            }
        }
        if (id.startsWith("wubi_xiehouyu_")) {
            val level = id.removePrefix("wubi_xiehouyu_").toIntOrNull() ?: return null
            ensureXiehouyuLevelsLoaded()
            if (level in 1..wubiXiehouyuLevels.size) {
                val text = wubiXiehouyuLevels.getOrNull(level - 1) ?: return null
                val obj = JSONObject()
                obj.put("id", id)
                obj.put("title", "歇后语·第${level}关")
                obj.put("content", text)
                contentIndex[id] = obj
                return obj
            }
        }
        if (id.startsWith("wubi_chengyu_")) {
            val level = id.removePrefix("wubi_chengyu_").toIntOrNull() ?: return null
            ensureChengyuLevelsLoaded()
            if (level in 1..wubiChengyuLevels.size) {
                val text = wubiChengyuLevels.getOrNull(level - 1) ?: return null
                val obj = JSONObject()
                obj.put("id", id)
                obj.put("title", "成语·第${level}关")
                obj.put("content", text)
                contentIndex[id] = obj
                return obj
            }
        }
        if (id.startsWith("wubi_phrase_")) {
            val level = id.removePrefix("wubi_phrase_").toIntOrNull() ?: return null
            ensurePhraseLevelsLoaded()
            if (level in 1..wubiPhraseLevels.size) {
                val text = wubiPhraseLevels.getOrNull(level - 1) ?: return null
                val obj = JSONObject()
                obj.put("id", id)
                obj.put("title", "词组·第${level}关")
                obj.put("content", text)
                contentIndex[id] = obj
                return obj
            }
        }
        // 自定义文章内容
        if (id.startsWith("custom_article_")) {
            val arts = appData.optJSONArray("customArticles") ?: return null
            for (i in 0 until arts.length()) {
                val c = arts.getJSONObject(i)
                if (c.getString("id") == id) {
                    contentIndex[id] = c
                    return c
                }
            }
        }
        val contents = appData.optJSONArray("contents") ?: return null
        for (i in 0 until contents.length()) {
            val c = contents.getJSONObject(i)
            if (c.getString("id") == id) {
                contentIndex[id] = c
                return c
            }
        }
        return null
    }

    // ===== 自定义文章 =====

    private fun getCustomArticles(): JSONArray {
        return appData.optJSONArray("customArticles") ?: JSONArray()
    }

    private fun renderCustomArticles() {
        val arts = getCustomArticles()
        customArticlesContainer.removeAllViews()
        if (arts.length() == 0) {
            val empty = TextView(this).apply {
                text = getString(R.string.custom_articles_empty)
                setTextColor(Color.parseColor("#999999"))
                textSize = 14f
                gravity = Gravity.CENTER
                setPadding(dp(24), dp(40), dp(24), dp(40))
            }
            customArticlesContainer.addView(empty)
            return
        }
        for (i in 0 until arts.length()) {
            val c = arts.getJSONObject(i)
            val title = c.optString("title", "未命名")
            val content = c.optString("content", "")
            val layout = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(14), dp(16), dp(14))
            }
            val titleTv = TextView(this).apply {
                text = title
                textSize = 15f
                setTextColor(Color.parseColor("#CC000000"))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val metaTv = TextView(this).apply {
                text = "共${content.length}字"
                textSize = 12f
                setTextColor(Color.parseColor("#80000000"))
                setPadding(dp(8), 0, dp(8), 0)
            }
            layout.addView(titleTv)
            layout.addView(metaTv)
            layout.setOnClickListener {
                val targetId = c.optString("id")
                selectCustomArticleForPractice(targetId)
            }
            layout.setOnLongClickListener {
                val targetId = c.optString("id")
                showCustomArticleActions(targetId, c.optString("title", ""))
                true
            }
            val divider = View(this).apply {
                setBackgroundColor(Color.parseColor("#14000000"))
            }
            customArticlesContainer.addView(layout)
            customArticlesContainer.addView(divider, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1))
        }
    }

    // ===== 英文练习专项：数据加载与列表 =====

    // 读取 assets/english_index.json，构建 101 篇短篇小说索引
    private fun ensureEnglishIndexLoaded(): JSONArray {
        englishIndex?.let { return it }
        val arr = try {
            val raw = assets.open("english_index.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
            JSONArray(raw)
        } catch (e: Exception) {
            JSONArray()
        }
        englishIndex = arr
        return arr
    }

    // 按 id 读取英文短篇正文（带缓存），返回可直接练习的内容对象
    private fun getEnglishStory(id: String): JSONObject? {
        englishStories[id]?.let { return it }
        val idx = ensureEnglishIndexLoaded()
        for (i in 0 until idx.length()) {
            val o = idx.optJSONObject(i) ?: continue
            if (o.optString("id") == id) {
                val text = readAssetText(o.optString("file"))
                if (text.isEmpty()) return null
                val obj = JSONObject()
                obj.put("id", id)
                obj.put("title", o.optString("title"))
                obj.put("author", o.optString("author"))
                obj.put("content", text)
                englishStories[id] = obj
                return obj
            }
        }
        return null
    }

    // 渲染英文短篇小说列表：按短篇名逐条展示
    // ===== 英文练习：自定义文章（数据 / 规范化 / 渲染 / 编辑 / 导入） =====

    private fun getEnglishCustomArticles(): JSONArray {
        return appData.optJSONArray("englishCustomArticles") ?: JSONArray()
    }

    // 计算单个字符应映射成的英文标点；返回 0 表示该字符不是需要转换的标点
    private fun englishPunctFor(code: Int): Char {
        return when (code) {
            0xFF0C, 0x3001, 0xFF64, 0xFE50, 0xFE51 -> ','
            0xFF0E, 0x3002, 0xFF61, 0xFE52 -> '.'
            0xFF1B -> ';'
            0xFF1A, 0xFE55 -> ':'
            0xFF01, 0xFE15 -> '!'
            0xFF1F, 0xFE56 -> '?'
            0xFF08, 0xFE59 -> '('
            0xFF09, 0xFE5A -> ')'
            0x3010, 0x3014, 0xFF3B, 0x3016 -> '['
            0x3011, 0x3015, 0xFF3D, 0x3017 -> ']'
            0x300A, 0x3008, 0x2329, 0xFF1C -> '<'
            0x300B, 0x3009, 0x232A, 0xFF1E -> '>'
            0x300C, 0x300D, 0x300E, 0x300F, 0x201C, 0x201D, 0x201E, 0xFF02, 0x301D, 0x301E -> 0x22.toChar()
            0x2018, 0x2019, 0x201A, 0xFF07, 0x301F -> 0x27.toChar()
            0x2014, 0x2013, 0xFF0D, 0x2500, 0x2501, 0x2212, 0x3010 -> '-'
            0x2026, 0x2025 -> '.'
            0xFF5E, 0x301C -> '~'
            0x00B7, 0xFF65, 0x2022, 0x2027, 0x30FB -> '.'
            0xFF0F, 0x2571 -> '/'
            0xFF3C, 0x2572 -> 0x5C.toChar()
            0xFF20 -> '@'
            0xFF03 -> '#'
            0xFF05 -> '%'
            0xFF06 -> '&'
            0xFF0A -> '*'
            0xFF0B -> '+'
            0xFF1D -> '='
            0xFF04 -> '$'
            0xFF5B -> '{'
            0xFF5D -> '}'
            0x3000, 0x00A0, 0x2002, 0x2003, 0x2009, 0x202F -> ' '
            else -> 0.toChar()
        }
    }

    // 英文文本规范化：任何来源（导入文件 / 粘贴新建）在显示到页面前都走这里
    // 1) 统一转为 UTF-8 语义的文本（导入按 UTF-8 解码，写入 SharedPreferences 亦为 UTF-8）
    // 2) 全角字母数字与兼容字符归一为半角
    // 3) 中文与全角标点全部转为英文标点
    // 4) 去除表情符号、汉字、控制字符等非常规字符
    private fun normalizeEnglishText(raw: String): String {
        if (raw.isEmpty()) return ""
        val normalized = try {
            java.text.Normalizer.normalize(raw, java.text.Normalizer.Form.NFKC)
        } catch (e: Exception) {
            raw
        }

        val sb = StringBuilder(normalized.length)
        for (ch in normalized) {
            val mapped = englishPunctFor(ch.code)
            if (mapped != 0.toChar()) {
                sb.append(mapped)
                continue
            }
            when {
                ch.code == 10 || ch.code == 13 || ch.code == 9 -> sb.append(' ')
                ch.code in 32..126 -> sb.append(ch)
                ch.code in 0x00C0..0x024F -> sb.append(ch)
                else -> Unit
            }
        }

        // 连续空白合并为单个空格，并去掉首尾空白
        val out = StringBuilder(sb.length)
        var lastSpace = false
        for (ch in sb) {
            if (ch == ' ') {
                if (!lastSpace) out.append(' ')
                lastSpace = true
            } else {
                out.append(ch)
                lastSpace = false
            }
        }
        return out.toString().trim()
    }

    private fun renderEnglishCustomArticles() {
        if (!::englishCustomArticlesContainer.isInitialized) return
        englishCustomArticlesContainer.removeAllViews()
        val arts = getEnglishCustomArticles()
        if (arts.length() == 0) {
            val empty = TextView(this).apply {
                text = getString(R.string.english_custom_articles_empty)
                setTextColor(Color.parseColor("#999999"))
                textSize = 14f
                gravity = Gravity.CENTER
                setPadding(dp(24), dp(40), dp(24), dp(40))
            }
            englishCustomArticlesContainer.addView(empty)
            return
        }
        for (i in 0 until arts.length()) {
            val c = arts.getJSONObject(i)
            val title = c.optString("title", "Untitled")
            val content = c.optString("content", "")

            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(14), dp(16), dp(14))
            }
            val titleTv = TextView(this).apply {
                text = "${i + 1}. $title"
                textSize = 15f
                setTextColor(Color.parseColor("#CC000000"))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val metaTv = TextView(this).apply {
                text = getString(R.string.english_chars_count, content.length)
                textSize = 12f
                setTextColor(Color.parseColor("#80000000"))
                setPadding(dp(8), 0, dp(8), 0)
            }
            row.addView(titleTv)
            row.addView(metaTv)
            row.setOnClickListener { startEnglishCustomArticlePractice(c.optString("id")) }
            row.setOnLongClickListener {
                showEnglishCustomArticleActions(c.optString("id"), c.optString("title", ""))
                true
            }
            englishCustomArticlesContainer.addView(row)

            val divider = View(this).apply { setBackgroundColor(Color.parseColor("#14000000")) }
            englishCustomArticlesContainer.addView(
                divider,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1)
            )
        }
    }

    private fun startEnglishCustomArticlePractice(id: String) {
        if (getContent(id) == null) return
        currentContentId = id
        practiceMode = "normal"
        isWubiPractice = true
        practiceReturnPage = "englishCustomArticles"
        showPage("practice")
        initPractice()
    }

    private fun openEnglishCustomArticleEdit(id: String?) {
        englishCustomArticleEditId = id
        if (id == null) {
            englishCustomArticleEditTitle.text = getString(R.string.custom_article_new)
            englishCustomArticleInputTitle.setText("")
            englishCustomArticleInputContent.setText("")
        } else {
            val c = getContent(id)
            if (c == null) {
                englishCustomArticleEditId = null
                englishCustomArticleEditTitle.text = getString(R.string.custom_article_new)
                englishCustomArticleInputTitle.setText("")
                englishCustomArticleInputContent.setText("")
            } else {
                englishCustomArticleEditTitle.text = getString(R.string.custom_article_edit)
                englishCustomArticleInputTitle.setText(c.optString("title", ""))
                englishCustomArticleInputContent.setText(c.optString("content", ""))
            }
        }
        showPage("englishCustomArticleEdit")
    }

    private fun saveEnglishCustomArticle() {
        val title = englishCustomArticleInputTitle.text.toString().trim()
        val raw = englishCustomArticleInputContent.text.toString()
        if (title.isEmpty() || raw.isBlank()) {
            showModal(getString(R.string.title_cannot_empty), getString(R.string.msg_title_content_empty))
            return
        }
        // 显示/保存前统一规范化：UTF-8、英文标点、去非常规字符
        val content = normalizeEnglishText(raw)
        if (content.isBlank()) {
            showModal(getString(R.string.title_cannot_empty), getString(R.string.english_custom_article_no_valid))
            return
        }
        val arts = getEnglishCustomArticles()
        val editId = englishCustomArticleEditId
        if (editId != null) {
            for (i in 0 until arts.length()) {
                if (arts.getJSONObject(i).optString("id") == editId) {
                    arts.getJSONObject(i).put("title", title)
                    arts.getJSONObject(i).put("content", content)
                    break
                }
            }
        } else {
            val obj = JSONObject()
            obj.put("id", "en_custom_article_${System.currentTimeMillis()}_${(Math.random() * 10000).toInt().toString(36)}")
            obj.put("title", title)
            obj.put("content", content)
            obj.put("createdAt", System.currentTimeMillis())
            arts.put(obj)
        }
        appData.put("englishCustomArticles", arts)
        saveData()
        showPage("englishCustomArticles")
        renderEnglishCustomArticles()
        Toast.makeText(this, getString(R.string.english_custom_article_saved), Toast.LENGTH_SHORT).show()
    }

    private fun showEnglishCustomArticleActions(id: String, title: String) {
        AlertDialog.Builder(this)
            .setTitle(title)
            .setItems(arrayOf("编辑", "删除")) { _, which ->
                when (which) {
                    0 -> openEnglishCustomArticleEdit(id)
                    1 -> deleteEnglishCustomArticle(id)
                }
            }
            .show()
    }

    private fun deleteEnglishCustomArticle(id: String) {
        AlertDialog.Builder(this)
            .setMessage(getString(R.string.custom_article_delete_confirm))
            .setPositiveButton("确定") { _, _ ->
                val arts = getEnglishCustomArticles()
                val kept = JSONArray()
                for (i in 0 until arts.length()) {
                    val c = arts.getJSONObject(i)
                    if (c.optString("id") != id) kept.put(c)
                }
                appData.put("englishCustomArticles", kept)
                saveData()
                renderEnglishCustomArticles()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    // 导入英文自定义文章：读取文件 → 按 UTF-8 解码 → 规范化 → 再显示到页面
    private fun importEnglishCustomArticleFromUri(uri: Uri) {
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val mime = contentResolver.getType(uri)
                val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                if (bytes == null || bytes.isEmpty()) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(this@MainActivity, getString(R.string.custom_article_read_fail), Toast.LENGTH_SHORT).show()
                    }
                    return@launch
                }
                if (bytes.size > 5 * 1024 * 1024) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(this@MainActivity, getString(R.string.english_custom_article_too_large), Toast.LENGTH_LONG).show()
                    }
                    return@launch
                }

                val isPdf = mime == "application/pdf" ||
                        (bytes.size >= 4 && bytes[0].toInt() == 0x25 && bytes[1].toInt() == 0x50 &&
                                bytes[2].toInt() == 0x44 && bytes[3].toInt() == 0x46)

                val text = when {
                    isPdf -> extractPdfText(bytes)
                    mime == "application/vnd.openxmlformats-officedocument.wordprocessingml.document" ||
                            uri.toString().endsWith(".docx") -> extractDocxText(bytes)
                    else -> decodeWithFallback(bytes)
                }

                if (text.isBlank()) {
                    withContext(Dispatchers.Main) {
                        val msg = if (isPdf) getString(R.string.english_custom_article_pdf_fail)
                        else getString(R.string.custom_article_read_fail)
                        Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
                    }
                    return@launch
                }

                // 关键：显示在页面前完成规范化（UTF-8 / 英文标点 / 去非常规字符）
                val normalized = normalizeEnglishText(text)
                if (normalized.isBlank()) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(this@MainActivity, getString(R.string.english_custom_article_no_valid), Toast.LENGTH_LONG).show()
                    }
                    return@launch
                }

                val title = queryFileName(uri).ifBlank { getString(R.string.english_custom_article_default_title) }
                val arts = getEnglishCustomArticles()
                val obj = JSONObject()
                obj.put("id", "en_custom_article_${System.currentTimeMillis()}_${(Math.random() * 10000).toInt().toString(36)}")
                obj.put("title", title)
                obj.put("content", normalized)
                obj.put("createdAt", System.currentTimeMillis())
                arts.put(obj)
                appData.put("englishCustomArticles", arts)
                saveData()

                withContext(Dispatchers.Main) {
                    showPage("englishCustomArticles")
                    renderEnglishCustomArticles()
                    Toast.makeText(this@MainActivity, getString(R.string.english_custom_article_saved), Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                e.printStackTrace()
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, getString(R.string.custom_article_read_fail), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun renderEnglishList() {
        if (!::englishListContainer.isInitialized) return
        englishListContainer.removeAllViews()
        val idx = ensureEnglishIndexLoaded()
        if (idx.length() == 0) {
            val empty = TextView(this).apply {
                text = getString(R.string.empty_content)
                setTextColor(Color.parseColor("#59000000"))
                textSize = 14f
                gravity = Gravity.CENTER
                setPadding(0, 80, 0, 80)
            }
            englishListContainer.addView(empty)
            return
        }
        for (i in 0 until idx.length()) {
            val o = idx.optJSONObject(i) ?: continue
            val id = o.optString("id")
            val title = o.optString("title")
            val author = o.optString("author")

            val layout = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(4, 22, 4, 22)
                isClickable = true
                setOnClickListener { startEnglishPractice(id) }
            }

            val titleView = TextView(this).apply {
                text = "${i + 1}. $title"
                textSize = 14f
                setTextColor(Color.parseColor("#CC000000"))
                typeface = Typeface.DEFAULT_BOLD
            }
            val authorView = TextView(this).apply {
                text = author
                textSize = 11f
                setTextColor(Color.parseColor("#80000000"))
                setPadding(0, 4, 0, 0)
            }
            layout.addView(titleView)
            layout.addView(authorView)
            englishListContainer.addView(layout)

            val divider = View(this).apply { setBackgroundColor(Color.parseColor("#14000000")) }
            englishListContainer.addView(divider, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1))
        }
    }

    // 从英文短篇列表进入练习
    private fun startEnglishPractice(id: String) {
        if (getEnglishStory(id) == null) return
        currentContentId = id
        practiceMode = "normal"
        isWubiPractice = true
        practiceReturnPage = "englishSpecial"
        showPage("practice")
        initPractice()
    }

    private fun selectCustomArticleForPractice(id: String) {
        currentContentId = id
        practiceMode = "normal"
        isWubiPractice = true
        practiceReturnPage = "customArticles"
        showPage("practice")
        initPractice()
    }

    private fun openCustomArticleEdit(id: String?) {
        customArticleEditId = id
        if (id == null) {
            customArticleEditTitle.text = getString(R.string.custom_article_new)
            customArticleInputTitle.setText("")
            customArticleInputContent.setText("")
        } else {
            val c = getContent(id)
            if (c == null) {
                customArticleEditId = null
                customArticleEditTitle.text = getString(R.string.custom_article_new)
                customArticleInputTitle.setText("")
                customArticleInputContent.setText("")
                return
            }
            customArticleEditTitle.text = getString(R.string.custom_article_new)
            customArticleInputTitle.setText(c.optString("title", ""))
            customArticleInputContent.setText(c.optString("content", ""))
        }
        showPage("customArticleEdit")
    }

    private fun saveCustomArticle() {
        val title = customArticleInputTitle.text.toString().trim()
        var content = customArticleInputContent.text.toString().trim()
        if (title.isEmpty() || content.isEmpty()) {
            showModal(getString(R.string.title_cannot_empty), getString(R.string.msg_title_content_empty))
            return
        }
        // 清理格式：合并连续空白为单个空格，移除不可见控制字符
        content = content.replace(Regex("\\s+"), " ")
        content = content.filter { it.code !in 0x00..0x08 && it.code !in 0x0B..0x0C && it.code !in 0x0E..0x1F && it.code != 0x7F }
        val arts = getCustomArticles()
        val editId = customArticleEditId
        if (editId != null) {
            for (i in 0 until arts.length()) {
                if (arts.getJSONObject(i).optString("id") == editId) {
                    arts.getJSONObject(i).put("title", title)
                    arts.getJSONObject(i).put("content", content)
                    break
                }
            }
        } else {
            val obj = JSONObject()
            obj.put("id", "custom_article_${System.currentTimeMillis()}_${(Math.random() * 10000).toInt().toString(36)}")
            obj.put("title", title)
            obj.put("content", content)
            obj.put("createdAt", System.currentTimeMillis())
            arts.put(obj)
        }
        appData.put("customArticles", arts)
        saveData()
        showPage("customArticles")
        renderCustomArticles()
        Toast.makeText(this, getString(R.string.custom_article_saved), Toast.LENGTH_SHORT).show()
    }

    private fun showCustomArticleActions(id: String, title: String) {
        AlertDialog.Builder(this)
            .setTitle(title)
            .setItems(arrayOf("编辑", "删除")) { _, which ->
                when (which) {
                    0 -> openCustomArticleEdit(id)
                    1 -> deleteCustomArticle(id)
                }
            }
            .show()
    }

    private fun deleteCustomArticle(id: String) {
        AlertDialog.Builder(this)
            .setMessage(getString(R.string.custom_article_delete_confirm))
            .setPositiveButton("确定") { _, _ ->
                val arts = getCustomArticles()
                val newArts = JSONArray()
                for (i in 0 until arts.length()) {
                    val c = arts.getJSONObject(i)
                    if (c.optString("id") != id) newArts.put(c)
                }
                appData.put("customArticles", newArts)
                saveData()
                renderCustomArticles()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun importCustomArticleFromUri(uri: Uri) {
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val mime = contentResolver.getType(uri)
                val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                if (bytes == null || bytes.isEmpty()) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(this@MainActivity, getString(R.string.custom_article_read_fail), Toast.LENGTH_SHORT).show()
                    }
                    return@launch
                }
                // 文件大小限制 5MB，避免超大文件导致 OOM
                if (bytes.size > 5 * 1024 * 1024) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(this@MainActivity, "文件过大，请选择小于 5MB 的文件", Toast.LENGTH_LONG).show()
                    }
                    return@launch
                }

                var text: String = ""
                val isPdf = mime == "application/pdf" ||
                        (bytes.size >= 4 && bytes[0] == 0x25.toByte() && bytes[1] == 0x50.toByte() && bytes[2] == 0x44.toByte() && bytes[3] == 0x46.toByte())

                text = if (isPdf) {
                    extractPdfText(bytes)
                } else if (mime == "application/vnd.openxmlformats-officedocument.wordprocessingml.document" || uri.toString().endsWith(".docx")) {
                    extractDocxText(bytes)
                } else {
                    decodeWithFallback(bytes)
                }

                if (text.isBlank()) {
                    withContext(Dispatchers.Main) {
                        val msg = if (isPdf) "PDF 文件内容不支持导入（可能是纯图片或扫描件）" else getString(R.string.custom_article_read_fail)
                        Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
                    }
                    return@launch
                }

                // 清理空白：仅合并连续空白为单个空格，保留单词间分隔
                text = text.replace(Regex("\\s+"), " ").trim()
                // 移除不可见控制字符（0x00-0x08、0x0B-0x0C、0x0E-0x1F、0x7F）
                text = text.filter { it.code !in 0x00..0x08 && it.code !in 0x0B..0x0C && it.code !in 0x0E..0x1F && it.code != 0x7F }

                val title = queryFileName(uri).ifBlank { "导入文章" }
                val arts = getCustomArticles()
                val obj = JSONObject()
                obj.put("id", "custom_article_${System.currentTimeMillis()}_${(Math.random() * 10000).toInt().toString(36)}")
                obj.put("title", title)
                obj.put("content", text)
                obj.put("createdAt", System.currentTimeMillis())
                arts.put(obj)
                appData.put("customArticles", arts)
                saveData()

                withContext(Dispatchers.Main) {
                    showPage("customArticles")
                    renderCustomArticles()
                    Toast.makeText(this@MainActivity, getString(R.string.custom_article_saved), Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                e.printStackTrace()
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, getString(R.string.custom_article_read_fail), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun extractDocxText(bytes: ByteArray): String {
        try {
            val zip = java.util.zip.ZipInputStream(bytes.inputStream())
            var entry = zip.nextEntry
            while (entry != null) {
                if (entry.name == "word/document.xml") {
                    val xml = zip.readBytes().toString(Charsets.UTF_8)
                    // 提取 <w:t> 文本节点
                    val sb = StringBuilder()
                    val re = Regex("<w:t[^>]*>([^<]*)</w:t>")
                    for (m in re.findAll(xml)) sb.append(m.groupValues[1])
                    return sb.toString()
                }
                entry = zip.nextEntry
            }
            return ""
        } catch (e: Exception) {
            return ""
        }
    }

    // 从 PDF 字节中提取文本内容。先尝试通过流解析 xref / stream 中的 text operators (TJ/Tj)。
    // 若未提取到任何文本，则视为图片/扫描件 PDF，返回空字符串让上层提示用户。
    private fun extractPdfText(bytes: ByteArray): String {
        try {
            val content = String(bytes, Charsets.ISO_8859_1)
            val sb = StringBuilder()
            // 匹配 text-showing operators：Tj (string) 和 TJ [array]
            val tjRe = Regex("\\(([^\\)]{1,4000})\\)\\s*Tj")
            val tJRe = Regex("\\[([^\\]]{1,4000})\\]\\s*TJ")
            for (m in tjRe.findAll(content)) {
                sb.append(unescapePdfString(m.groupValues[1]))
            }
            for (m in tJRe.findAll(content)) {
                val arr = m.groupValues[1]
                // TJ 数组里每个 (string) 是文本片段，数字是字距调整
                val partRe = Regex("\\(([^\\)]{1,4000})\\)")
                for (pm in partRe.findAll(arr)) {
                    sb.append(unescapePdfString(pm.groupValues[1]))
                }
            }
            // 部分 PDF 用 <...> 十六进制字符串表示文本
            val hexRe = Regex("<([0-9A-Fa-f]{2,4000})>\\s*Tj")
            for (m in hexRe.findAll(content)) {
                val hex = m.groupValues[1]
                try {
                    for (i in 0 until hex.length step 2) {
                        val b = hex.substring(i, i + 2).toInt(16)
                        sb.append(b.toChar())
                    }
                } catch (_: Exception) { }
            }
            return sb.toString()
        } catch (e: Exception) {
            e.printStackTrace()
            return ""
        }
    }

    // 处理 PDF 字符串转义：\\n -> 换行, \\r -> 回车, \\t -> 制表, \\\\ -> 反斜杠, \\( -> (, \\) -> )
    private fun unescapePdfString(s: String): String {
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                when (s[i + 1]) {
                    'n' -> { sb.append('\n'); i += 2; continue }
                    'r' -> { sb.append('\r'); i += 2; continue }
                    't' -> { sb.append('\t'); i += 2; continue }
                    'b' -> { sb.append('\b'); i += 2; continue }
                    'f' -> { sb.append('\u000C'); i += 2; continue }
                    '\\' -> { sb.append('\\'); i += 2; continue }
                    '(' -> { sb.append('('); i += 2; continue }
                    ')' -> { sb.append(')'); i += 2; continue }
                    else -> { sb.append(s[i + 1]); i += 2; continue }
                }
            }
            sb.append(c)
            i++
        }
        return sb.toString()
    }

    // 按 UTF-8 -> UTF-8 with BOM -> GB18030 -> GBK -> GB2312 -> ISO-8859-1 顺序尝试解码
    private fun decodeWithFallback(bytes: ByteArray): String {
        // 先检测 BOM
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        }
        val candidates = listOf(Charsets.UTF_8, Charsets.UTF_16, Charsets.UTF_16BE, Charsets.UTF_16LE,
            java.nio.charset.Charset.forName("GB18030"),
            java.nio.charset.Charset.forName("GBK"),
            java.nio.charset.Charset.forName("GB2312"),
            java.nio.charset.Charset.forName("Big5"),
            Charsets.ISO_8859_1)
        for (charset in candidates) {
            try {
                val decoded = String(bytes, charset)
                // 简单校验：解码后如果全是替换符则跳过
                if (decoded.contains('\uFFFD')) continue
                // 若 UTF-16/LE/BE 解码后字节数异常小，说明可能误判
                if ((charset == Charsets.UTF_16 || charset == Charsets.UTF_16LE || charset == Charsets.UTF_16BE)
                    && decoded.length < bytes.size / 4) continue
                return decoded
            } catch (_: Exception) {
                continue
            }
        }
        return String(bytes, Charsets.UTF_8)
    }

    private fun maybeShowCustomArticleTip() {
        val prefs = getSharedPreferences("typing_app_data", Context.MODE_PRIVATE)
        if (prefs.getBoolean("custom_article_tip_shown", false)) return
        prefs.edit().putBoolean("custom_article_tip_shown", true).apply()
        showModal(getString(R.string.custom_article_tip_title), getString(R.string.custom_article_tip_body))
    }

    private fun ensureWubiSingleLevelsLoaded() {
        if (wubiSingleLevels.isNotEmpty()) return
        try {
            assets.open("wubi_single.txt").bufferedReader().useLines { lines ->
                wubiSingleLevels.clear()
                lines.forEach { line ->
                    if (line.isNotBlank()) wubiSingleLevels.add(line)
                }
            }
        } catch (e: Exception) {
            wubiSingleLevels.clear()
            e.printStackTrace()
        }
    }

    private fun ensureXiehouyuLevelsLoaded() {
        if (wubiXiehouyuLevels.isNotEmpty()) return
        try {
            assets.open("xiehouyu_levels.json").bufferedReader().use { reader ->
                val json = org.json.JSONObject(reader.readText())
                val levels = json.getJSONArray("levels")
                wubiXiehouyuLevels.clear()
                for (i in 0 until levels.length()) {
                    val levelObj = levels.getJSONObject(i)
                    val items = levelObj.getJSONArray("items")
                    val sb = StringBuilder()
                    for (j in 0 until items.length()) {
                        if (j > 0) sb.append("\u2009")
                        val item = items.getString(j).replace("-", "\u2014\u2014")
                        sb.append(item)
                    }
                    wubiXiehouyuLevels.add(sb.toString())
                }
            }
        } catch (e: Exception) {
            wubiXiehouyuLevels.clear()
            e.printStackTrace()
        }
    }

    private fun ensureChengyuLevelsLoaded() {
        if (wubiChengyuLevels.isNotEmpty()) return
        try {
            assets.open("chengyu_levels.json").bufferedReader().use { reader ->
                val json = org.json.JSONObject(reader.readText())
                val levels = json.getJSONArray("levels")
                wubiChengyuLevels.clear()
                for (i in 0 until levels.length()) {
                    val levelObj = levels.getJSONObject(i)
                    val content = levelObj.getString("content")
                    // 将普通空格替换为窄空格，缩小成语间距
                    wubiChengyuLevels.add(content.replace(" ", "\u2009"))
                }
            }
        } catch (e: Exception) {
            wubiChengyuLevels.clear()
            e.printStackTrace()
        }
    }

    private fun ensurePhraseLevelsLoaded() {
        if (wubiPhraseLevels.isNotEmpty()) return
        try {
            assets.open("phrase_levels.json").bufferedReader().use { reader ->
                val json = org.json.JSONObject(reader.readText())
                val levels = json.getJSONArray("levels")
                wubiPhraseLevels.clear()
                for (i in 0 until levels.length()) {
                    val levelObj = levels.getJSONObject(i)
                    val content = levelObj.getString("content")
                    // 将普通空格替换为窄空格，缩小词组间距
                    wubiPhraseLevels.add(content.replace(" ", "\u2009"))
                }
            }
        } catch (e: Exception) {
            wubiPhraseLevels.clear()
            e.printStackTrace()
        }
    }

    private fun loadChengyuDict(): HashMap<String, JSONObject> {
        val map = HashMap<String, JSONObject>()
        try {
            assets.open("chengyu_dict.json").bufferedReader().use { reader ->
                val json = org.json.JSONObject(reader.readText())
                for (key in json.keys()) {
                    map[key] = json.getJSONObject(key)
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return map
    }

    private fun renderWubiLevels() {
        val levels: Int
        val doneKey: String
        when (wubiCategory) {
            "xiehouyu" -> {
                ensureXiehouyuLevelsLoaded()
                levels = wubiXiehouyuLevels.size
                doneKey = "wubi_xiehouyu_done"
                wubiLevelsTitle.text = getString(R.string.wubi_levels_title)
                wubiLevelsDesc.text = getString(R.string.wubi_level_desc_xiehouyu)
            }
            "chengyu" -> {
                ensureChengyuLevelsLoaded()
                levels = wubiChengyuLevels.size
                doneKey = "wubi_chengyu_done"
                wubiLevelsTitle.text = getString(R.string.wubi_levels_title)
                wubiLevelsDesc.text = getString(R.string.wubi_level_desc_chengyu)
            }
            "phrase" -> {
                ensurePhraseLevelsLoaded()
                levels = wubiPhraseLevels.size
                doneKey = "wubi_phrase_done"
                wubiLevelsTitle.text = getString(R.string.wubi_levels_title)
                wubiLevelsDesc.text = getString(R.string.wubi_level_desc_phrase)
            }
            else -> {
                ensureWubiSingleLevelsLoaded()
                levels = wubiSingleLevels.size
                doneKey = "wubi_single_done"
                wubiLevelsTitle.text = getString(R.string.wubi_levels_title)
                wubiLevelsDesc.text = getString(R.string.wubi_level_desc_single)
            }
        }
        wubiLevelsContainer.removeAllViews()
        val prefs = getSharedPreferences("typing_app_data", Context.MODE_PRIVATE)
        val doneMap = try { JSONObject(prefs.getString(doneKey, "{}")) } catch (e: Exception) { JSONObject() }
        for (i in 0 until levels) {
            val level = i + 1
            val btn = Button(this)
            val doneCount = doneMap.optInt(level.toString(), 0)
            btn.text = getString(R.string.wubi_level_done_format, level, doneCount)
            btn.textSize = 16f
            btn.setAllCaps(false)
            btn.isAllCaps = false
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.setMargins(0, dp(6), 0, dp(6))
            btn.layoutParams = lp
            btn.setBackgroundResource(R.drawable.bg_level_button)
            btn.setTextColor(Color.parseColor("#E65C53"))
            btn.setOnClickListener {
                startWubiLevelPractice(level)
            }
            wubiLevelsContainer.addView(btn)
        }
    }

    private fun startWubiLevelPractice(level: Int) {
        val text = when (wubiCategory) {
            "xiehouyu" -> {
                ensureXiehouyuLevelsLoaded()
                if (level < 1 || level > wubiXiehouyuLevels.size) return
                wubiXiehouyuLevels.getOrNull(level - 1) ?: return
            }
            "chengyu" -> {
                ensureChengyuLevelsLoaded()
                if (level < 1 || level > wubiChengyuLevels.size) return
                wubiChengyuLevels.getOrNull(level - 1) ?: return
            }
            "phrase" -> {
                ensurePhraseLevelsLoaded()
                if (level < 1 || level > wubiPhraseLevels.size) return
                wubiPhraseLevels.getOrNull(level - 1) ?: return
            }
            else -> {
                ensureWubiSingleLevelsLoaded()
                if (level < 1 || level > wubiSingleLevels.size) return
                wubiSingleLevels.getOrNull(level - 1) ?: return
            }
        }
        currentContentId = "wubi_${wubiCategory}_$level"
        practiceMode = "normal"
        isWubiPractice = true
        practiceReturnPage = "wubiLevels"
        showPage("practice")
        initPractice()
    }

    private fun startWubiSinglePractice(level: Int) {
        wubiCategory = "single"
        startWubiLevelPractice(level)
    }

    // ===== 五笔单字关卡完成次数 =====
    private fun wubiDonePrefs() = getSharedPreferences("typing_app_data", Context.MODE_PRIVATE)
    private fun getWubiLevelDone(level: Int): Int {
        return wubiDonePrefs().getInt("wubi_level_done_$level", 0)
    }
    private fun incrementWubiLevelDone(key: String, level: Int) {
        val prefs = getSharedPreferences("typing_app_data", Context.MODE_PRIVATE)
        val map = try { JSONObject(prefs.getString(key, "{}")) } catch (e: Exception) { JSONObject() }
        map.put(level.toString(), map.optInt(level.toString(), 0) + 1)
        prefs.edit().putString(key, map.toString()).apply()
    }

    private fun dp(value: Int): Int {
        return (value * resources.displayMetrics.density).toInt()
    }

    private fun getContentIndex(id: String): Int {
        val contents = appData.optJSONArray("contents") ?: return -1
        for (i in 0 until contents.length()) {
            if (contents.getJSONObject(i).getString("id") == id) return i
        }
        return -1
    }

    private fun genId(): String {
        return "c${System.currentTimeMillis()}_${(Math.random() * 10000).toInt().toString(36)}"
    }

    private fun renderContentList() {
        contentListContainer.removeAllViews()

        if (selectMode) {
            contentListTitle.text = getString(R.string.content_select_title)
        } else {
            contentListTitle.text = getString(R.string.content_list_title)
        }

        val contents = appData.optJSONArray("contents") ?: JSONArray()

        if (contents.length() == 0) {
            val emptyView = TextView(this).apply {
                text = getString(R.string.empty_content)
                setTextColor(Color.parseColor("#59000000"))
                textSize = 14f
                gravity = android.view.Gravity.CENTER
                setPadding(0, 80, 0, 80)
            }
            contentListContainer.addView(emptyView)
            return
        }

        for (i in 0 until contents.length()) {
            val c = contents.getJSONObject(i)
            val itemView = createContentListItem(c)
            contentListContainer.addView(itemView)
        }
    }

    private fun createContentListItem(c: JSONObject): View {
        val id = c.getString("id")
        val title = c.optString("title", "")

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(0, 28, 0, 28)
        }

        val titleView = TextView(this).apply {
            text = title
            textSize = 15f
            setTextColor(Color.parseColor("#CC000000"))
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        if (selectMode) {
            titleView.setOnClickListener {
                selectContentForPractice(id)
            }
        } else {
            titleView.setOnClickListener {
                viewContent(id)
            }
        }

        val actionsLayout = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }

        if (!selectMode) {
            val editBtn = TextView(this).apply {
                text = "✏️"
                textSize = 16f
                setPadding(12, 8, 12, 8)
                setOnClickListener { openEdit(id) }
            }

            val deleteBtn = TextView(this).apply {
                text = "🗑️"
                textSize = 16f
                setPadding(12, 8, 12, 8)
                setOnClickListener { deleteContent(id) }
            }

            actionsLayout.addView(editBtn)
            actionsLayout.addView(deleteBtn)
        }

        layout.addView(titleView)
        layout.addView(actionsLayout)

        // Divider
        val divider = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 1
            )
            setBackgroundColor(Color.parseColor("#14000000"))
        }

        val wrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        wrapper.addView(layout)
        wrapper.addView(divider)

        return wrapper
    }

    private fun selectContentForPractice(id: String) {
        currentContentId = id
        normalContentId = id
        saveData()
        isWubiPractice = false
        showPage("practice")
        initPractice()
    }

    // 取普通/限时练习应使用的内容 id：优先上次选择，其次第一条，确保与五笔专项状态隔离
    private fun resolveNormalContentId(): String {
        if (normalContentId.isNotEmpty() && getContent(normalContentId) != null) return normalContentId
        val contents = appData.optJSONArray("contents")
        if (contents != null && contents.length() > 0) {
            normalContentId = contents.getJSONObject(0).getString("id")
            return normalContentId
        }
        return ""
    }

    private fun viewContent(id: String) {
        val c = getContent(id) ?: return
        detailPageTitle.text = c.optString("title", "")
        detailMeta.text = getString(R.string.char_count, c.optString("content", "").length)
        detailContent.text = c.optString("content", "")
        showPage("contentDetail")
    }

    private fun openEdit(id: String?) {
        editId = id
        if (id != null) {
            val c = getContent(id)
            if (c != null) {
                editPageTitle.text = getString(R.string.edit_title_edit)
                editTitleInput.setText(c.optString("title", ""))
                editContentInput.setText(c.optString("content", ""))
            } else {
                editId = null
                editPageTitle.text = getString(R.string.edit_title)
                editTitleInput.setText("")
                editContentInput.setText("")
            }
        } else {
            editPageTitle.text = getString(R.string.edit_title)
            editTitleInput.setText("")
            editContentInput.setText("")
        }
        showPage("contentEdit")
    }

    private fun saveContent() {
        val title = editTitleInput.text.toString().trim()
        val content = editContentInput.text.toString().trim()
        if (title.isEmpty() || content.isEmpty()) {
            showModal(getString(R.string.title_cannot_empty), getString(R.string.msg_title_content_empty))
            return
        }

        if (editId != null) {
            val idx = getContentIndex(editId!!)
            if (idx >= 0) {
                val contents = appData.getJSONArray("contents")
                val c = contents.getJSONObject(idx)
                c.put("title", title)
                c.put("content", content)
            }
        } else {
            val newContent = JSONObject()
            newContent.put("id", genId())
            newContent.put("title", title)
            newContent.put("content", content)
            newContent.put("createdAt", System.currentTimeMillis())
            appData.getJSONArray("contents").put(newContent)
        }

        saveData()
        editId = null
        showPage("contentList")
        renderContentList()
    }

    private fun deleteContent(id: String) {
        AlertDialog.Builder(this)
            .setMessage(getString(R.string.confirm_delete))
            .setPositiveButton("确定") { _, _ ->
                val idx = getContentIndex(id)
                if (idx >= 0) {
                    val contents = appData.getJSONArray("contents")
                    // Remove by creating new array
                    val newContents = JSONArray()
                    for (i in 0 until contents.length()) {
                        if (i != idx) {
                            newContents.put(contents.getJSONObject(i))
                        }
                    }
                    appData.put("contents", newContents)

                    if (currentContentId == id) {
                        currentContentId = if (newContents.length() > 0) {
                            newContents.getJSONObject(0).getString("id")
                        } else {
                            ""
                        }
                    }
                    saveData()
                    renderContentList()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    // ===== Challenge =====

    private fun updateChallengePage() {
        val records = appData.optJSONArray("records") ?: JSONArray()
        var totalGames = records.length()
        var bestSpeed = 0
        var bestAcc = 0
        var totalScore = 0

        for (i in 0 until records.length()) {
            val r = records.getJSONObject(i)
            val speed = r.optInt("speed")
            val accuracy = r.optInt("accuracy")
            if (speed > bestSpeed) bestSpeed = speed
            if (accuracy > bestAcc) bestAcc = accuracy
            totalScore += Math.round(speed.toFloat() * accuracy / 100)
        }

        val rank = getRank(totalScore)
        badgeIcon.text = rank.icon
        badgeTitle.text = "${rank.name} ${rank.star}"
        badgeSub.text = if (rank.next != null) {
            getString(R.string.rank_next_fmt, rank.next - totalScore)
        } else {
            getString(R.string.rank_max)
        }

        val pct = if (rank.next != null) {
            Math.min(100, Math.round(totalScore.toFloat() / rank.next * 100))
        } else {
            100
        }
        rankProgress.progress = pct
        rankInfo.text = "$totalScore/${rank.next ?: totalScore}"

        csGames.text = "$totalGames"
        csBestSpeed.text = "$bestSpeed"
        csBestAcc.text = "$bestAcc%"
    }

    private data class RankInfo(
        val name: String,
        val star: String,
        val icon: String,
        val next: Int?
    )

    private fun getRank(score: Int): RankInfo {
        return when {
            score >= 1000 -> RankInfo("大师", "", "🏆", null)
            score >= 600 -> RankInfo("钻石", "", "💎", 1000)
            score >= 300 -> RankInfo("黄金", "", "🥇", 600)
            score >= 100 -> RankInfo("白银", "", "🥈", 300)
            else -> {
                val star = Math.min(5, score / 20 + 1)
                RankInfo("青铜", "${star}星", "🥉", 100)
            }
        }
    }

    private fun startChallenge() {
        practiceMode = "timed"
        isWubiPractice = false
        val contents = appData.optJSONArray("contents")
        if (contents == null || contents.length() == 0) {
            showModal(getString(R.string.title_cannot_empty), getString(R.string.msg_add_content_first))
            return
        }
        currentContentId = resolveNormalContentId()
        showPage("practice")
        initPractice()
    }

    // ===== 蓝牙/物理键盘支持 =====

    // 是否接入了物理键盘（如蓝牙键盘）
    private fun hasHardKeyboard(): Boolean {
        return resources.configuration.hardKeyboardHidden == Configuration.HARDKEYBOARDHIDDEN_NO
    }

    // 物理键盘直输兜底：焦点不在输入框时（如误触其他区域），直接接管按键，
    // 走与软键盘一致的 handleInput 流程；焦点在输入框时交给系统（物理键直接进 EditText / IME）
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // 练习页中允许用左右方向键移动光标（回退修改已输入内容）。
        // 旧逻辑一律 setSelection(末尾)，导致“光标无法向左移动”。
        // 上下方向键不做跨行跳转，保持原地（避免光标移到看不见的位置）。
        if (!isFinished && pagePractice.visibility == View.VISIBLE &&
            event.action == KeyEvent.ACTION_DOWN &&
            (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT ||
             event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ||
             event.keyCode == KeyEvent.KEYCODE_DPAD_UP ||
             event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN ||
             event.keyCode == KeyEvent.KEYCODE_MOVE_END ||
             event.keyCode == KeyEvent.KEYCODE_MOVE_HOME)
        ) {
            val len = hiddenInput.text?.length ?: 0
            val cur = try { hiddenInput.selectionStart } catch (_: Exception) { len }
            val base = if (cur < 0) len else cur
            val target = when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> maxOf(0, base - 1)
                KeyEvent.KEYCODE_DPAD_RIGHT -> minOf(len, base + 1)
                KeyEvent.KEYCODE_MOVE_HOME -> 0
                KeyEvent.KEYCODE_MOVE_END -> len
                else -> base.coerceIn(0, len)
            }
            try { hiddenInput.setSelection(target) } catch (_: Exception) {}
            syncCaretToView()
            return true
        }
        if (!isFinished && event.action == KeyEvent.ACTION_DOWN &&
            pagePractice.visibility == View.VISIBLE && !hiddenInput.hasFocus()
        ) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_FORWARD_DEL -> {
                    if (userInput.isNotEmpty()) {
                        hiddenInput.setText(userInput.substring(0, userInput.length - 1))
                        hiddenInput.setSelection(hiddenInput.text.length)
                        return true
                    }
                }
                else -> {
                    val ch = event.unicodeChar
                    if (ch != 0 && !Character.isISOControl(ch)) {
                        hiddenInput.setText(userInput + ch.toChar())
                        hiddenInput.setSelection(hiddenInput.text.length)
                        return true
                    }
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    // 蓝牙键盘连接/断开时即时响应：收起软键盘、自动聚焦输入框
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // 旋转屏幕后重新套用练习页布局（manifest 配置了 configChanges，旋转不会重建 Activity，
        // values-land 资源不会自动重新生效，必须在此手动应用，否则横屏下顶部过高会挤没练习内容）。
        applyOrientationLayout()
        // 蓝牙键盘连接/断开时同步软键盘模式：连接时禁止软键盘弹出，断开时恢复
        applyKeyboardMode()
        // 仅在已进入输入模式时才响应键盘插拔；阅读态下不聚焦、不弹软键盘
        if (pagePractice.visibility == View.VISIBLE && !isFinished && inputModeActive) {
            if (hasHardKeyboard()) {
                hideKeyboard()
                hiddenInput.requestFocus()
            } else {
                focusInput()
            }
        }
    }

    // 监听软键盘（IME）显隐：横屏下键盘弹出时立刻把顶部区域压到最小，
    // 保证“练习内容 + 输入行 + 横线”不被键盘遮挡。返回未消费的 insets，保持 adjustResize 行为。
    private fun setupImeInsetsListener() {
        val root = findViewById<View>(android.R.id.content) ?: return
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val nav = insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            val visible = ime > nav + 1
            if (visible != imeVisible) {
                imeVisible = visible
                applyOrientationLayout()
            }
            insets
        }
        ViewCompat.requestApplyInsets(root)
    }

    private fun dpToPx(v: Float): Int = (v * resources.displayMetrics.density).toInt()

    // 按屏幕方向调整练习页：横屏空间有限，压缩顶部区域并隐藏底部导航栏。
    // 横屏 + 键盘弹出时（compact）进一步压缩标题/统计/提示/释义框，让练习区不被键盘遮挡；竖屏恢复默认。
    private fun applyOrientationLayout() {
        if (!::pagePractice.isInitialized || !::navChallenge.isInitialized) return
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val practiceVisible = pagePractice.visibility == View.VISIBLE
        val compact = landscape && imeVisible

        // 仅“练习页 + 横屏”时隐藏底部导航栏，为内容腾出高度（加保护：绝不隐藏练习页本身）
        val navBar = navChallenge.parent as? View
        if (navBar != null && navBar !== pagePractice) {
            navBar.visibility = if (landscape && practiceVisible) View.GONE else View.VISIBLE
        }

        // 页面内边距
        val pad = dpToPx(if (compact) 4f else if (landscape) 8f else 16f)
        pagePractice.setPadding(pad, pad, pad, pad)

        // 顶部区块的外边距：标题行 / 统计行 / 提示行
        fun setBottomMargin(view: View, dpVal: Float) {
            (view.layoutParams as? ViewGroup.MarginLayoutParams)?.let {
                it.bottomMargin = dpToPx(dpVal)
                view.layoutParams = it
            }
        }
        if (::practiceHeader.isInitialized) {
            setBottomMargin(practiceHeader, if (compact) 2f else if (landscape) 4f else 16f)
        }
        if (::practiceStats.isInitialized) {
            setBottomMargin(practiceStats, if (compact) 2f else if (landscape) 4f else 16f)
        }
        if (::practiceHintRow.isInitialized) {
            setBottomMargin(practiceHintRow, if (compact) 2f else if (landscape) 4f else 8f)
        }

        // 统计卡片内边距（4 张卡片都是 practiceStats 的子 View）
        if (::practiceStats.isInitialized && practiceStats is ViewGroup) {
            val statPad = dpToPx(if (compact) 1f else if (landscape) 3f else 10f)
            val g = practiceStats as ViewGroup
            for (i in 0 until g.childCount) {
                g.getChildAt(i).setPadding(statPad, statPad, statPad, statPad)
            }
        }

        // 释义框高度
        if (::dictHintScroll.isInitialized) {
            val dictH = dpToPx(if (compact) 20f else if (landscape) 26f else 56f)
            dictHintScroll.layoutParams?.let {
                it.height = dictH
                dictHintScroll.layoutParams = it
            }
        }

        // 统计数字 / 统计标签 / 标题字号
        val statSize = if (compact) 11f else if (landscape) 13f else 18f
        val labelSize = if (compact) 9f else if (landscape) 10f else 11f
        if (::statTime.isInitialized) statTime.setTextSize(TypedValue.COMPLEX_UNIT_SP, statSize)
        if (::statProgress.isInitialized) statProgress.setTextSize(TypedValue.COMPLEX_UNIT_SP, statSize)
        if (::statSpeed.isInitialized) statSpeed.setTextSize(TypedValue.COMPLEX_UNIT_SP, statSize)
        if (::statAcc.isInitialized) statAcc.setTextSize(TypedValue.COMPLEX_UNIT_SP, statSize)
        if (::statTimeLabel.isInitialized) statTimeLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, labelSize)
        if (::statProgressLabel.isInitialized) statProgressLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, labelSize)
        if (::statSpeedLabel.isInitialized) statSpeedLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, labelSize)
        if (::statAccLabel.isInitialized) statAccLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, labelSize)
        if (::practicePageTitle.isInitialized) {
            practicePageTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (compact) 12f else if (landscape) 14f else 17f)
        }

        // 提示行（正在输入… / 五笔拆字）与释义字号
        val hintSize = if (compact) 9f else if (landscape) 11f else 12f
        if (::practiceHint.isInitialized) practiceHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, hintSize)
        if (::wubiHint.isInitialized) wubiHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, hintSize)
        if (::wubiDetail.isInitialized) wubiDetail.setTextSize(TypedValue.COMPLEX_UNIT_SP, hintSize - 0.5f)
        if (::dictHint.isInitialized) dictHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, hintSize)
    }

    // ===== Modal =====

    private fun showModal(title: String, body: String, callback: (() -> Unit)? = null) {
        modalTitle.text = title
        modalBody.text = body
        modalCallback = callback
        modalOverlay.visibility = View.VISIBLE
    }

    private fun hideModal() {
        modalOverlay.visibility = View.GONE
        modalCallback?.invoke()
        modalCallback = null
    }

    override fun onBackPressed() {
        when {
            modalOverlay.visibility == View.VISIBLE -> hideModal()
            pagePractice.visibility == View.VISIBLE -> {
                stopTimer()
                stopCursorBlink()
                if (isWubiPractice) {
                    // 五笔关卡/自定义文章练习：返回对应列表界面
                    showPage(practiceReturnPage)
                    // 返回后重新渲染列表，刷新各关卡"已完成N次"
                    refreshReturnPage()
                } else {
                    showPage("home")
                }
            }
            pageContentList.visibility == View.VISIBLE -> showPage("home")
            pageContentEdit.visibility == View.VISIBLE -> {
                showPage("contentList")
                renderContentList()
            }
            pageContentDetail.visibility == View.VISIBLE -> {
                showPage("contentList")
                renderContentList()
            }
            pageSettings.visibility == View.VISIBLE -> showPage("home")
            // 五笔打字专项：逐级返回上一级界面
            pageEnglishSpecial.visibility == View.VISIBLE -> showPage("home")
            pageWubiSpecial.visibility == View.VISIBLE -> showPage("home")
            pageWubiLevels.visibility == View.VISIBLE -> showPage("wubiSpecial")
            pageCustomArticles.visibility == View.VISIBLE -> showPage("wubiSpecial")
            pageCustomArticleEdit.visibility == View.VISIBLE -> {
                showPage("customArticles")
                renderCustomArticles()
            }
            pageEnglishCustomArticleEdit.visibility == View.VISIBLE -> {
                showPage("englishCustomArticles")
                renderEnglishCustomArticles()
            }
            pageEnglishCustomArticles.visibility == View.VISIBLE -> {
                showPage("englishSpecial")
                renderEnglishList()
            }
            else -> super.onBackPressed()
        }
    }

    // ===== 设置：键盘音效 / 背景音乐 / 词典导入 =====

    companion object {
        private const val REQUEST_PICK_MUSIC = 1001
        private const val REQUEST_IMPORT_HANZI = 1002
        private const val REQUEST_IMPORT_EN = 1003
        private const val REQUEST_CREATE_ZH_TXT = 1004  // deprecated, kept for compat
    }

    private var soundsReady = 0

    private fun initSounds() {
        try {
            // 使用 USAGE_GAME：跟随媒体音量通道。
            // 之前用的 USAGE_ASSISTANCE_SONIFICATION 在部分机型上被映射到
            // "辅助功能"音量（常为 0 或被系统静音），导致听不到键盘音。
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_GAME)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            soundPool?.release()
            soundPool = SoundPool.Builder()
                .setMaxStreams(8)   // 快速连打时不丢音
                .setAudioAttributes(attrs)
                .build()
            soundPool?.setOnLoadCompleteListener { _, _, status ->
                if (status == 0) soundsReady++
            }
            clickSoundId = soundPool?.load(this, R.raw.key_click, 1) ?: 0
            errorSoundId = soundPool?.load(this, R.raw.error, 1) ?: 0
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    // 机械键盘敲击音（对）/ 错误提示音（错）
    private fun playKeySound(correct: Boolean) {
        if (!settingsPrefs.getBoolean("key_sound_enabled", true)) return
        val sp = soundPool ?: run { initSounds(); soundPool } ?: return
        val id = if (correct) clickSoundId else errorSoundId
        if (id == 0) return
        try {
            // 不等待加载完成：未就绪时 play 直接返回 0（静默），
            // 避免因加载回调未触发而永久无声
            if (correct) sp.play(id, 1.0f, 1.0f, 1, 0, 1f)
            else sp.play(id, 1.0f, 1.0f, 1, 0, 1f)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    // 背景音乐：循环播放用户选择的本地音频
    private fun startBgMusic() {
        val uriStr = settingsPrefs.getString("bg_music_uri", null) ?: return
        stopBgMusic()
        try {
            val player = MediaPlayer()
            player.setDataSource(this, Uri.parse(uriStr))
            player.isLooping = true
            player.setVolume(0.5f, 0.5f)
            player.prepare()
            player.start()
            bgPlayer = player
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun stopBgMusic() {
        bgPlayer?.let {
            try {
                it.stop()
            } catch (_: Exception) {
            }
            try {
                it.release()
            } catch (_: Exception) {
            }
        }
        bgPlayer = null
    }

    private fun renderSettings() {
        settingsVersionValue.text = "v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"
        // 回显开关状态时暂时移除监听，避免触发播放逻辑
        switchKeySound.setOnCheckedChangeListener(null)
        switchBgMusic.setOnCheckedChangeListener(null)
        switchKeySound.isChecked = settingsPrefs.getBoolean("key_sound_enabled", true)
        switchBgMusic.isChecked = settingsPrefs.getBoolean("bg_music_enabled", false)
        switchKeySound.setOnCheckedChangeListener { _, checked ->
            settingsPrefs.edit().putBoolean("key_sound_enabled", checked).apply()
            // 打开时立即试听一次，便于确认音效是否正常
            if (checked) playKeySound(true)
        }
        switchBgMusic.setOnCheckedChangeListener { _, checked ->
            settingsPrefs.edit().putBoolean("bg_music_enabled", checked).apply()
            if (checked) startBgMusic() else stopBgMusic()
        }
        renderSettingsImportButtons()
        renderWordbookButtons()
    }

    // 导入按钮文字：已导入时追加"（已导入"）
    private fun renderSettingsImportButtons() {
        val hzImported = settingsPrefs.getBoolean("imported_hanzi", false)
        val enImported = settingsPrefs.getBoolean("imported_en", false)
        btnImportHanzi.text = getString(R.string.settings_import_hanzi) + if (hzImported) getString(R.string.settings_imported_suffix) else ""
        btnImportEn.text = getString(R.string.settings_import_en) + if (enImported) getString(R.string.settings_imported_suffix) else ""
    }

    // 生词本按钮：空时禁用
    private fun renderWordbookButtons() {
        val zhCount = getWordbookLines(true).size
        val enCount = getWordbookLines(false).size
        // 导出按钮始终可点击：点击后弹出系统"保存到文件"选择器，由用户指定保存路径。
        // 即便词本为空也允许打开选择器（导出空文件），避免按钮被禁用后点击毫无反应。
        btnExportZhWordbook.isEnabled = true
        btnExportEnWordbook.isEnabled = true
    }

    private fun pickFile(requestCode: Int, mime: String) {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
        intent.addCategory(Intent.CATEGORY_OPENABLE)
        intent.type = mime
        try {
            startActivityForResult(intent, requestCode)
        } catch (e: Exception) {
            e.printStackTrace()
            Toast.makeText(this, "无法打开文件选择器", Toast.LENGTH_SHORT).show()
        }
    }

    private fun queryFileName(uri: Uri): String {
        try {
            contentResolver.query(uri, null, null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) return c.getString(idx) ?: ""
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return uri.lastPathSegment ?: ""
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data?.data == null) return
        val uri = data.data!!
        when (requestCode) {
            REQUEST_PICK_MUSIC -> {
                try {
                    contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (e: Exception) {
                    e.printStackTrace()
                }
                settingsPrefs.edit().putString("bg_music_uri", uri.toString()).apply()
                Toast.makeText(this, getString(R.string.settings_file_chosen, queryFileName(uri)), Toast.LENGTH_SHORT).show()
                if (settingsPrefs.getBoolean("bg_music_enabled", false)) startBgMusic()
            }
            REQUEST_IMPORT_HANZI -> importHanziJson(uri)
            REQUEST_IMPORT_EN -> importEnCsv(uri)
            // REQUEST_CREATE_* deprecated - use Activity Result API instead
        }
    }

    // 导入中文字典（chinese-xinhua dict.json 格式：word/pinyin/explanation）。
    // **流式解析**：android.util.JsonReader 不把整文件读入内存，可安全处理 26M+ JSON。
    // 26M JSON 之前用 JSONArray(content) 会 OOM 崩溃，故此处改用 JsonReader。
    private fun importHanziJson(uri: Uri) {
        btnImportHanzi.text = getString(R.string.settings_importing)
        btnImportHanzi.isEnabled = false
        importJob = CoroutineScope(Dispatchers.IO).launch {
            var count = 0
            var ok = false
            try {
                val db = getDictDb().writableDatabase
                val stmt = db.compileStatement("INSERT OR REPLACE INTO hanzi(word, pinyin, def) VALUES(?,?,?)")
                db.beginTransaction()
                try {
                    contentResolver.openInputStream(uri)?.use { ins ->
                        InputStreamReader(ins, Charsets.UTF_8).use { isr ->
                            JsonReader(isr).use { jr ->
                                jr.beginArray()
                                while (jr.hasNext()) {
                                    jr.beginObject()
                                    var word = ""
                                    var pinyin = ""
                                    var explanation = ""
                                    while (jr.hasNext()) {
                                        val name = jr.nextName()
                                        when (name) {
                                            "word" -> word = jr.nextString()
                                            "pinyin" -> pinyin = jr.nextString()
                                            "explanation" -> explanation = jr.nextString()
                                            else -> jr.skipValue()
                                        }
                                    }
                                    jr.endObject()
                                    if (word.length == 1) {
                                        stmt.bindString(1, word)
                                        stmt.bindString(2, pinyin)
                                        stmt.bindString(3, explanation)
                                        stmt.executeInsert()
                                        count++
                                        // 每 5000 条提交一次事务，减少 IO 抖动
                                        if (count % 5000 == 0) {
                                            db.setTransactionSuccessful()
                                            db.endTransaction()
                                            db.beginTransaction()
                                        }
                                    }
                                }
                                jr.endArray()
                            }
                        }
                    }
                    db.setTransactionSuccessful()
                    ok = true
                } finally {
                    try { db.endTransaction() } catch (_: Exception) {}
                }
                if (ok) {
                    settingsPrefs.edit().putBoolean("imported_hanzi", true).apply()
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
            val cnt = count
            val success = ok
            withContext(Dispatchers.Main) {
                btnImportHanzi.isEnabled = true
                renderSettingsImportButtons()
                if (success) {
                    Toast.makeText(this@MainActivity, getString(R.string.settings_import_done, cnt), Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this@MainActivity, getString(R.string.settings_import_fail), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    // 导入英文词典（ECDICT CSV 格式：word,phonetic,definition,translation,pos,collins,oxford,tag,bnc,frq,…）
    // 流式解析（支持引号内逗号/换行），仅导入有词频或考试标注的常用词条
    private fun importEnCsv(uri: Uri) {
        btnImportEn.text = getString(R.string.settings_importing)
        btnImportEn.isEnabled = false
        importJob = CoroutineScope(Dispatchers.IO).launch {
            var count = 0
            var ok = false
            try {
                val reader = contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)
                if (reader != null) {
                    val db = getDictDb().writableDatabase
                    val stmt = db.compileStatement("INSERT OR REPLACE INTO enword(word, phonetic, definition, translation) VALUES(?,?,?,?)")
                    val fields = ArrayList<String>(13)
                    val sb = StringBuilder()
                    var inQuotes = false
                    var isHeader = true
                    var txOpen = false
                    var done = false
                    fun processRecord(fs: List<String>) {
                        if (isHeader) {
                            isHeader = false
                            if (fs.isNotEmpty() && fs[0].lowercase() == "word") return
                        }
                        if (fs.size < 4) return
                        val word = fs[0]
                        if (word.isBlank() || word.length > 40) return
                        val collins = fs.getOrNull(5)?.toIntOrNull() ?: 0
                        val oxford = fs.getOrNull(6)?.toIntOrNull() ?: 0
                        val tag = fs.getOrNull(7) ?: ""
                        val bnc = fs.getOrNull(8)?.toIntOrNull() ?: 0
                        val frq = fs.getOrNull(9)?.toIntOrNull() ?: 0
                        val keep = collins > 0 || oxford > 0 || tag.isNotBlank() || bnc > 0 || frq > 0
                        if (!keep) return
                        stmt.bindString(1, word.lowercase())
                        stmt.bindString(2, fs[1])
                        stmt.bindString(3, fs[2])
                        stmt.bindString(4, fs[3])
                        stmt.executeInsert()
                        count++
                        if (count % 5000 == 0 && txOpen) {
                            db.setTransactionSuccessful()
                            db.endTransaction()
                            db.beginTransaction()
                        }
                    }

                    db.beginTransaction()
                    txOpen = true
                    try {
                        val buf = CharArray(65536)
                        while (!done) {
                            val n = reader.read(buf)
                            if (n < 0) break
                            for (k in 0 until n) {
                                val c = buf[k]
                                if (inQuotes) {
                                    if (c == '"') inQuotes = false
                                    else sb.append(c)
                                } else {
                                    when (c) {
                                        '"' -> inQuotes = true
                                        ',' -> {
                                            fields.add(sb.toString()); sb.setLength(0)
                                        }
                                        '\n' -> {
                                            fields.add(sb.toString()); sb.setLength(0)
                                            processRecord(fields)
                                            fields.clear()
                                        }
                                        '\r' -> { /* 跳过 CR */ }
                                        else -> sb.append(c)
                                    }
                                }
                            }
                        }
                        // 文件末尾不足一行的残余记录
                        if (sb.isNotEmpty() || fields.isNotEmpty()) {
                            fields.add(sb.toString())
                            processRecord(fields)
                        }
                        db.setTransactionSuccessful()
                        txOpen = false
                        done = true
                    } finally {
                        if (txOpen) {
                            try {
                                db.endTransaction()
                            } catch (_: Exception) {
                            }
                        }
                    }
                    reader.close()
                    ok = true
                }
                if (ok) {
                    settingsPrefs.edit().putBoolean("imported_en", true).apply()
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
            val cnt = count
            val success = ok
            withContext(Dispatchers.Main) {
                btnImportEn.isEnabled = true
                renderSettingsImportButtons()
                if (success) {
                    Toast.makeText(this@MainActivity, getString(R.string.settings_import_done, cnt), Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this@MainActivity, getString(R.string.settings_import_fail), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    override fun onPause() {
        super.onPause()
        // 统一关闭查词弹窗（含失去引用的历史实例），避免切后台/切页后残留
        dismissWordLookupPopup()
        try {
            bgPlayer?.takeIf { it.isPlaying }?.pause()
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    override fun onResume() {
        super.onResume()
        if (settingsPrefs.getBoolean("bg_music_enabled", false)) {
            if (bgPlayer == null) {
                startBgMusic()
            } else {
                try {
                    if (!bgPlayer!!.isPlaying) bgPlayer!!.start()
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
        }
    }

    override fun onDestroy() {
        stopTimer()
        stopCursorBlink()
        stopBgMusic()
        try {
            soundPool?.release()
        } catch (e: Exception) {
            e.printStackTrace()
        }
        soundPool = null
        super.onDestroy()
    }
}
