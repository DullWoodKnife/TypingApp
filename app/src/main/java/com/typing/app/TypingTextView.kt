package com.typing.app

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.text.TextPaint
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.ceil

class TypingTextView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    companion object {
        const val CHARS_PER_ROW = 17
        // 英文排版左右留白
        private const val EN_SIDE_PAD = 8f
    }

    init {
        // 必须显式启用长按，否则系统不会调度 performLongClick()，导致长按选词失效
        isLongClickable = true
    }

    private val colorCorrect = Color.parseColor("#40B43E")
    private val colorWrong = Color.parseColor("#E65C53")
    private val colorCurrent = Color.parseColor("#CC000000")
    private val colorPending = Color.parseColor("#59000000")
    private val colorCursor = Color.parseColor("#2196F3")
    private val colorSeparator = Color.parseColor("#80000000")
    private val colorInputText = Color.parseColor("#CC000000")

    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 42f
        typeface = android.graphics.Typeface.create("serif", android.graphics.Typeface.NORMAL)
    }

    private val cursorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = colorCursor
        strokeWidth = 3f
        style = Paint.Style.STROKE
    }

    private val separatorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = colorSeparator
        strokeWidth = 2f
    }

    // 空格位打错的红色标记：空格字形本身不可见，若仍按普通字符着色，
    // 红色会被画在“看不见的空白”上，用户完全收不到错误反馈。
    // 因此在该槽位画一个可见的红色短横条，表示“这里本应是空格”。
    private val spaceErrorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = colorWrong
        style = Paint.Style.FILL
    }

    var originalText: String = ""
    var userInput: String = ""
    var cursorVisible: Boolean = true
    var rowHeight: Float = 0f
    var charWidth: Float = 0f
    var topPadding: Float = 0f

    // 单字最大字号（sp）：横屏下控件宽度很大，据此限制每行高度，避免行高过高
    private val MAX_TEXT_SIZE_SP = 20f

    // 长按触点坐标（ACTION_DOWN 时记录，供宿主在长按回调里查询字符下标）
    private var downX = 0f
    private var downY = 0f

    // 外部设置的长按回调（参数：触点最近的字符下标；返回 true 表示消费）
    var onCharLongPress: ((index: Int) -> Boolean)? = null

    // ===== 选中/高亮/前后拖动选择 =====
    // 选择范围（字符下标，右开区间），-1 表示未选择
    private var selStart = -1
    private var selEnd = -1
    // 拖动手柄状态：0=无, 1=起点手柄, 2=终点手柄
    private var draggingHandle = 0
    private val handleRadius = 18f
    private val handleHitRadius = 46f
    private var startHandleX = 0f
    private var startHandleY = 0f
    private var endHandleX = 0f
    private var endHandleY = 0f

    // 选择变化回调：拖动前后手柄时通知宿主刷新查词
    var onSelectionChanged: ((start: Int, end: Int) -> Unit)? = null
    var onSelectionDismissed: (() -> Unit)? = null

    // 选区是否因“高亮/取消高亮”而被清除。
    // 宿主据此避免把高亮操作误当成一次普通的结束选区事件（否则会重新聚焦输入框、
    // 弹起软键盘并把视图滚回首行）。
    var selectionDismissedByHighlight = false

    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#40C4FF")
        style = Paint.Style.FILL
    }

    // 黄色高亮（长按弹窗"高亮"按钮写入的持久高亮区域）
    private val yellowHighlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FFF176")
        style = Paint.Style.FILL
    }
    // 已高亮区域（字符下标，右开区间），按内容切换清空
    private val highlightedRanges = ArrayList<IntArray>()
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#00BCD4")
        style = Paint.Style.FILL
    }

    // 排版模式：true=英文（按字符自然宽度紧排、按单词换行），false=中文（17字固定网格）
    var isEnglishContent: Boolean = false
        private set

    private var needsLayout = true
    private var lastWidth = 0

    // 每个字符的绘制 x 坐标与所在行号（中文模式下与固定网格等价）
    private var charXs = FloatArray(0)
    private var charRows = IntArray(0)
    // 每行的起始字符下标 / 文本右边界
    private var rowStarts = IntArray(0)
    private var rowRights = FloatArray(0)
    private var layoutRows = 1
    private var gridPadding = 0f
    // originalText 中非空白字符的下标，用于 userInput 与 originalText 对齐
    private var visibleIndices = IntArray(0)
    // originalText 中每个下标对应的“非空白字符序号”（空白为 -1），用于绘制/着色/光标按非空白对齐
    private var visibleRank = IntArray(0)
    // userInput 去掉空白后的字符序列（正文分隔空格用户不输入）
    private var inputVisible = ""

    // 字符宽度缓存：英文排版对同一字符重复测量（整词宽度 + 逐字落位），
    // 10000 字符文本会放大成数万次 measureText，直接导致输入卡顿。
    // 字号变化时清空缓存即可（见 onMeasure）。
    private val charWidthCache = HashMap<Char, Float>()

    // 增量维护“去换行后的输入串”：英文 1 万字文本下，每键全量 filter 会分配
    // 10KB 级字符串并触发频繁 GC，输入表现为卡顿。这里只处理追加/删除的尾部。
    private fun syncInputVisible(input: String) {
        val cur = inputVisible
        if (input === cur) return
        // 等长：只需判断内容是否一致（避免无意义复制）
        if (cur.length == input.length) {
            var same = true
            for (i in input.indices) {
                if (input[i] != cur[i]) { same = false; break }
            }
            if (same) return
        }
        // 尾部追加（最常见的逐键输入）：只处理新增部分
        if (input.length > cur.length && input.startsWith(cur)) {
            val add = input.substring(cur.length)
            var hasSkip = false
            for (c in add) {
                if (isSkippableChar(c)) { hasSkip = true; break }
            }
            inputVisible = if (!hasSkip) cur + add else (cur + add.filter { !isSkippableChar(it) })
            return
        }
        // 尾部删除（退格）：旧串以新串为前缀时，直接截取
        if (cur.length > input.length && cur.startsWith(input)) {
            var hasSkip = false
            for (c in input) {
                if (isSkippableChar(c)) { hasSkip = true; break }
            }
            if (!hasSkip) {
                inputVisible = input
                return
            }
        }
        // 其它情况（中间编辑/整体替换）：回退到全量过滤
        inputVisible = if (input.none { isSkippableChar(it) }) input else input.filter { !isSkippableChar(it) }
    }

    // onDraw 中记录“已输入文本”最后落笔的位置（行号 + 笔后 x）。
    // 打字行改为按已输入字符自身字宽推进后，光标必须跟随这条“笔”，
    // 否则打错字母（字宽变宽）时光标会落在被压住的目标字符槽位上。

    // 光标所在的“已输入可见字符下标”（0 = 行首，inputVisible.length = 末尾）。
    // -1 表示跟随末尾。输入模式下由宿主用隐藏输入框的 selectionStart 同步，
    // 这样按左/右方向键时光标能真正移动，而不是被钉在末尾。
    private var caretVisibleIndex = -1

    fun setCaretVisibleIndex(index: Int) {
        val v = if (index < 0) -1 else index
        if (caretVisibleIndex != v) {
            caretVisibleIndex = v
            invalidate()
        }
    }

    // 只切换光标闪烁状态并重绘，不触碰文本/布局。
    // 光标每 500ms 闪一次，若每次都走宿主的完整刷新链（重算提示、字数、统计），
    // 会在持续输入时与按键处理抢主线程，表现为“上屏卡顿”。这里只做一次 invalidate。
    fun setCursorVisibleOnly(show: Boolean) {
        if (cursorVisible != show) {
            cursorVisible = show
            invalidate()
        }
    }

    private fun charW(c: Char): Float {
        val cached = charWidthCache[c]
        if (cached != null) return cached
        val w = textPaint.measureText(c.toString())
        charWidthCache[c] = w
        return w
    }

    // 供宿主判断当前内容是否按英文排版（决定隐藏输入框的 inputType）
    fun isEnglishMode(): Boolean = isEnglishContent

    fun setTextData(original: String, input: String, showCursor: Boolean) {
        // 先做引用比较：宿主传入的是缓存实例，大文本（1 万字符）时逐字符 equals 本身就是开销
        val sameOriginal = original === originalText || original == originalText
        val sameInput = input === userInput || input == userInput
        // 文本/输入无变化时（如光标闪烁刷新），只重绘光标，不做布局重算，
        // 避免 requestLayout 干扰父 ScrollView 的滚动位置
        if (sameOriginal && sameInput) {
            cursorVisible = showCursor
            invalidate()
            return
        }
        val originalChanged = !sameOriginal
        originalText = original
        userInput = input
        // 正文未变时不重复做全文模式判定：1 万字符每次按键都重扫一遍代价很高
        if (originalChanged) isEnglishContent = detectEnglishContent(original)
        // 输入未变时复用上次的可见字符数组，避免每次按键再分配一份 10KB 级字符串
        if (!sameInput) syncInputVisible(input)
        cursorVisible = showCursor
        // 切换内容/输入变化时只清除长按选中状态；
        // 已高亮区域不再在此清空——高亮需要跨输入、跨页面切换持久保留，
        // 由宿主在内容切换时通过 setHighlightRanges() 按当前文章恢复。
        clearSelectionInternal()
        // 只有正文变化才需要重新排版；单纯输入变化只影响着色，重绘即可。
        // 否则每次按键都会让父级 ScrollView 全量重新测量/布局，大文本下严重卡顿。
        if (originalChanged || needsLayout) {
            needsLayout = true
            requestLayout()
        }
        invalidate()
    }

    // 内容判定：按汉字占比决定排版模式。
    // 有效字符（非空白）中汉字/中文标点/全角字符占比 >= 30% 时走中文固定网格，否则按英文自然排版。
    // 这样混合文本（少量英文术语+大量中文）仍走中文网格；英文占主体的文本则按英文排版，避免单词被拆开。
    private fun isSkippableChar(c: Char): Boolean {
        // 仅换行无法由键盘输入，自动跳过；空格类字符（普通空格/全角空格/薄空格）
        // 必须由用户手动输入，输入后对应素材字符才会判定为正确并变绿。
        return c == 10.toChar() || c == 13.toChar()
    }

    private fun detectEnglishContent(s: String): Boolean {
        if (s.isEmpty()) return false
        var cjkCount = 0
        var totalCount = 0
        for (c in s) {
            if (c.isWhitespace()) continue
            totalCount++
            val code = c.code
            if (code in 0x4E00..0x9FA5 || code in 0x3000..0x303F || code in 0xFF00..0xFFEF) {
                cjkCount++
            }
        }
        return if (totalCount == 0) false else cjkCount.toFloat() / totalCount < 0.30f
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)

        if (needsLayout || lastWidth != width || charWidth == 0f) {
            // 横屏时控件宽度很大，若 textSize 完全按宽度计算，会导致每行字符过大、行高过高。
            // 对字号设上限，使每行高度在横竖屏下都保持合理（竖屏通常已小于该上限，不受影响）。
            val maxTextSize = MAX_TEXT_SIZE_SP * resources.displayMetrics.scaledDensity
            textPaint.textSize = minOf(width / (CHARS_PER_ROW + 1f), maxTextSize)
            charWidthCache.clear()
            charWidth = textPaint.measureText("测")
            val fm = textPaint.fontMetrics

            // Each row needs enough height for:
            // - Original text (with ascent/descent)
            // - Gap
            // - Input text (with ascent/descent)
            // - Gap
            // - Separator line area
            val textH = fm.descent - fm.ascent
            rowHeight = textH * 3.5f
            topPadding = -fm.ascent
            // 竖屏：整行水平居中；横屏：左对齐（左侧留半个字宽），避免内容被推到屏幕中间
            gridPadding = if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
                charWidth * 0.5f
            } else {
                (width - charWidth * CHARS_PER_ROW) / 2f
            }
            lastWidth = width
            computeLayout(width.toFloat())
            needsLayout = false
        }

        val height = (totalRows() * rowHeight + topPadding).toInt()
        setMeasuredDimension(width, height)
    }

    // 供外部（自动滚动）查询内容总行数。
    // 必须返回实际排版行数 layoutRows：中文因空格按 0.3 宽度排版，一行的字符数可能大于 17，
    // 若仍用 ceil(n/17) 会高估总行数，导致内容高度偏大、底部留白，且最后一行滚不到可视区。
    fun totalRows(): Int {
        if (originalText.isEmpty()) return 1
        return layoutRows.coerceAtLeast(1)
    }

    // 计算每个字符的 x 坐标与行号，并汇总每行的起止下标与右边界
    private fun computeLayout(width: Float) {
        val n = originalText.length
        if (n == 0) {
            charXs = FloatArray(0)
            charRows = IntArray(0)
            rowStarts = IntArray(0)
            rowRights = FloatArray(0)
            visibleIndices = IntArray(0)
            visibleRank = IntArray(0)
            layoutRows = 1
            return
        }

        charXs = FloatArray(n)
        charRows = IntArray(n)
        if (isEnglishContent) computeEnglishLayout(width, n) else computeChineseLayout(n)

        val starts = ArrayList<Int>()
        val rights = ArrayList<Float>()
        val vis = ArrayList<Int>()
        val rank = IntArray(n) { -1 }
        var curRow = 0
        var curRight = 0f
        starts.add(0)
        for (i in 0 until n) {
            if (charRows[i] != curRow) {
                rights.add(curRight)
                starts.add(i)
                curRow = charRows[i]
                curRight = 0f
            }
            val w = if (isEnglishContent) charW(originalText[i]) else charWidth
            curRight = maxOf(curRight, charXs[i] + w)
            if (!isSkippableChar(originalText[i])) {
                rank[i] = vis.size
                vis.add(i)
            }
        }
        rights.add(curRight)
        rowStarts = starts.toIntArray()
        rowRights = rights.toFloatArray()
        visibleIndices = vis.toIntArray()
        visibleRank = rank
        layoutRows = starts.size
    }

    // 中文：固定网格，但空格/窄空格宽度缩小，避免成语/歇后语间隔过大
    private fun computeChineseLayout(n: Int) {
        val spaceW = charWidth * 0.3f
        var row = 0
        var x = gridPadding
        var count = 0
        for (i in 0 until n) {
            val c = originalText[i]
            val w = if (c.isWhitespace()) spaceW else charWidth
            if (x + w > gridPadding + charWidth * CHARS_PER_ROW && count > 0) {
                row++
                x = gridPadding
                count = 0
            }
            charRows[i] = row
            charXs[i] = x
            x += w
            count++
        }
    }

    // 英文：字母按自然字宽紧挨排列，整词换行（超长词才强制断行）
    private fun computeEnglishLayout(width: Float, n: Int) {
        val left = EN_SIDE_PAD
        val right = width - EN_SIDE_PAD
        val spaceW = charW(' ')
        var x = left
        var row = 0
        var i = 0
        while (i < n) {
            if (originalText[i] == ' ') {
                charXs[i] = x
                charRows[i] = row
                x += spaceW
                i++
                continue
            }
            // 取一个“词”：到下一个空格为止（含尾随标点）
            var j = i
            while (j < n && originalText[j] != ' ') j++

            var tokenW = 0f
            for (k in i until j) tokenW += charW(originalText[k])
            // 当前行放不下这个词就整体换行，避免单词被切断
            if (x + tokenW > right && x > left) {
                row++
                x = left
            }
            for (k in i until j) {
                val cw = charW(originalText[k])
                if (x + cw > right && x > left) {   // 单个词仍然超宽时按字符断行
                    row++
                    x = left
                }
                charXs[k] = x
                charRows[k] = row
                x += cw
            }
            i = j
        }
    }

    // 供外部（自动滚动）查询某个字符下标所在的行。
    // 统一返回真实排版行 charRows[i]（与光标绘制所用行号一致），
    // 否则中文（空格使每行字符数不等）用 i/17 会与实际行不符，导致自动滚动定位到错误的行。
    fun rowOfIndex(index: Int): Int {
        if (index <= 0) return 0
        val n = originalText.length
        if (n == 0) return 0
        val i = index.coerceIn(0, n - 1)
        return if (i < charRows.size) charRows[i] else i / CHARS_PER_ROW
    }

    // 暴露触点 x/y
    fun lastTouchX(): Float = downX
    fun lastTouchY(): Float = downY

    // 查找 (x, y) 最近的字符下标（必须在有效绘制区域内）。返回 -1 表示空文本。
    fun indexNear(x: Float, y: Float): Int {
        val n = originalText.length
        if (n == 0 || rowHeight <= 0f) return -1
        val rows = totalRows()
        val row = ((y - topPadding) / rowHeight).toInt().coerceIn(0, rows - 1)
        val rowStart = if (row < rowStarts.size) rowStarts[row] else n
        if (rowStart >= n) return n - 1
        val rowEnd = if (row + 1 < rowStarts.size) rowStarts[row + 1] else n
        var best = rowStart
        var bestDist = Float.MAX_VALUE
        for (i in rowStart until rowEnd) {
            val d = Math.abs(charXs[i] - x)
            if (d < bestDist) {
                bestDist = d
                best = i
            }
        }
        return best
    }

    // 给定下标，选中最近的"词"：汉字→返回该字；英文/数字→左右扩展到连续字母/数字串；
    // 标点/空格→向两侧找最近的汉字或英文词；空 → 返回 -1。
    fun selectWordAt(index: Int): IntArray {
        val n = originalText.length
        if (n == 0 || index < 0 || index >= n) return intArrayOf()
        val ch = originalText[index]
        if (isHanziChar(ch)) {
            return intArrayOf(index, index + 1)
        }
        if (ch.isLetterOrDigit()) {
            var s = index
            while (s > 0 && originalText[s - 1].isLetterOrDigit()) s--
            var e = index
            while (e < n && originalText[e].isLetterOrDigit()) e++
            // 如果全是 ASCII 字母/数字，归为"英文/数字词"
            return intArrayOf(s, e)
        }
        // 标点/空格：左右找最近的汉字或字母串
        var left = index - 1
        while (left >= 0 && !isHanziChar(originalText[left]) && !originalText[left].isLetterOrDigit()) left--
        var right = index + 1
        while (right < n && !isHanziChar(originalText[right]) && !originalText[right].isLetterOrDigit()) right++
        val leftDist = if (left >= 0) index - left else Int.MAX_VALUE
        val rightDist = if (right < n) right - index else Int.MAX_VALUE
        val pick = if (leftDist <= rightDist) left else right
        if (pick < 0 || pick >= n) return intArrayOf()
        return selectWordAt(pick)
    }

    private fun isHanziChar(c: Char): Boolean = c.code in 0x4E00..0x9FA5

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                // 若已有选择，判断是否点在某个手柄上，进入拖动手柄状态（前后扩展选择）
                if (selStart in 0 until n_() && selEnd in 0..n_()) {
                    val ds = dist(startHandleX, startHandleY, event.x, event.y)
                    val de = dist(endHandleX, endHandleY, event.x, event.y)
                    if (ds <= handleHitRadius && ds <= de) {
                        draggingHandle = 1
                        parent?.requestDisallowInterceptTouchEvent(true)
                        return true
                    } else if (de <= handleHitRadius) {
                        draggingHandle = 2
                        parent?.requestDisallowInterceptTouchEvent(true)
                        return true
                    } else {
                        // 点击选中区域以外的地方 → 取消选中并通知宿主关闭弹窗
                        clearSelection()
                    }
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (draggingHandle != 0) {
                    val idx = indexNear(event.x, event.y)
                    if (idx >= 0) {
                        if (draggingHandle == 1) {
                            val newStart = if (idx <= selEnd) idx else selEnd
                            if (newStart != selStart) {
                                selStart = newStart
                                updateHandlePositions()
                                onSelectionChanged?.invoke(selStart, selEnd)
                                invalidate()
                            }
                        } else {
                            val newEnd = if (idx >= selStart) idx + 1 else selStart + 1
                            val capped = newEnd.coerceAtMost(n_())
                            if (capped != selEnd) {
                                selEnd = capped
                                updateHandlePositions()
                                onSelectionChanged?.invoke(selStart, selEnd)
                                invalidate()
                            }
                        }
                    }
                    return true
                }
            }
            MotionEvent.ACTION_UP -> {
                if (draggingHandle != 0) {
                    draggingHandle = 0
                    parent?.requestDisallowInterceptTouchEvent(false)
                    return true
                }
            }
        }
        return super.onTouchEvent(event)
    }

    private fun n_(): Int = originalText.length

    // 清除长按选中状态（高亮+手柄），并通知宿主（用于关闭查词弹窗）
    fun clearSelection() {
        if (selStart == -1 && selEnd == -1) return
        clearSelectionInternal()
        invalidate()
        onSelectionDismissed?.invoke()
    }

    // 静默清除选中状态（不回调），供内容切换等内部场景使用
    private fun clearSelectionInternal() {
        selStart = -1
        selEnd = -1
        draggingHandle = 0
    }

    // 当前是否处于选中状态
    fun hasSelection(): Boolean = selStart in 0 until n_() && selEnd in 0..n_() && selEnd > selStart

    // 当前选中文本
    fun selectedText(): String {
        if (!hasSelection()) return ""
        return originalText.substring(selStart, selEnd)
    }

    // 将当前选中区域加入黄色高亮
    fun addHighlightFromSelection() {
        if (!hasSelection()) return
        highlightedRanges.add(intArrayOf(selStart, selEnd))
        clearSelectionInternal()
        invalidate()
        onSelectionDismissed?.invoke()
    }

    fun clearHighlights() {
        highlightedRanges.clear()
        invalidate()
    }

    // 导出当前所有高亮区间（按 "start,end" 形式），供宿主持久化
    fun exportHighlightRanges(): List<IntArray> {
        return highlightedRanges.map { intArrayOf(it[0], it[1]) }
    }

    // 由宿主在进入/切换文章时恢复该文章的高亮区间。
    // 传入的区间会按当前正文长度裁剪，避免下标越界。
    fun setHighlightRanges(ranges: List<IntArray>) {
        val n = originalText.length
        highlightedRanges.clear()
        for (r in ranges) {
            if (r.size < 2) continue
            val s = r[0].coerceIn(0, n)
            val e = r[1].coerceIn(0, n)
            if (e > s) highlightedRanges.add(intArrayOf(s, e))
        }
        invalidate()
    }

    // 当前是否已存在任意高亮（宿主据此决定是否需要清除持久化数据）
    fun hasHighlights(): Boolean = highlightedRanges.isNotEmpty()

    // 当前选中区域是否已经处于黄色高亮状态（供长按弹窗决定按钮文案与行为）
    fun isSelectionHighlighted(): Boolean {
        if (!hasSelection()) return false
        return highlightedRanges.any { it[0] < selEnd && it[1] > selStart }
    }

    // 切换当前选中区域的高亮状态，返回切换后是否处于高亮状态。
    // 已高亮 -> 取消：移除与选区相交的部分，并保留选区左右两侧未选中的残余高亮；
    // 未高亮 -> 追加一段高亮。随后清除选中并通知宿主关闭查词弹窗。
    fun toggleHighlightFromSelection(): Boolean {
        if (!hasSelection()) return false
        val nowHighlighted: Boolean
        if (isSelectionHighlighted()) {
            val remain = ArrayList<IntArray>()
            for (r in highlightedRanges) {
                if (r[1] <= selStart || r[0] >= selEnd) {
                    remain.add(r)
                } else {
                    if (r[0] < selStart) remain.add(intArrayOf(r[0], selStart))
                    if (r[1] > selEnd) remain.add(intArrayOf(selEnd, r[1]))
                }
            }
            highlightedRanges.clear()
            highlightedRanges.addAll(remain)
            nowHighlighted = false
        } else {
            highlightedRanges.add(intArrayOf(selStart, selEnd))
            nowHighlighted = true
        }
        clearSelectionInternal()
        invalidate()
        // 标记本次选区清除由高亮操作引起，宿主不会因此重新聚焦输入框
        selectionDismissedByHighlight = true
        onSelectionDismissed?.invoke()
        selectionDismissedByHighlight = false
        return nowHighlighted
    }

    // 静默清除选中（不触发回调），供弹窗因外部点击消失时同步清除高亮，避免回调递归
    fun clearSelectionSilently() {
        if (selStart == -1 && selEnd == -1) return
        clearSelectionInternal()
        invalidate()
    }

    private fun dist(x1: Float, y1: Float, x2: Float, y2: Float): Float {
        val dx = x1 - x2; val dy = y1 - y2
        return Math.sqrt((dx * dx + dy * dy).toDouble()).toFloat()
    }

    // 依据当前选择边界，在屏幕上定位起止手柄的坐标（并缓存供触摸检测与绘制使用）
    private fun updateHandlePositions() {
        if (selStart in 0 until n_()) {
            val r1 = charRows[selStart]
            startHandleX = charXs[selStart]
            startHandleY = topPadding + r1 * rowHeight + rowHeight * 0.25f
        }
        if (selEnd in 1..n_()) {
            val last = selEnd - 1
            val r2 = charRows[last]
            var xx = charXs[last]
            if (isEnglishContent) xx += textPaint.measureText(originalText[last].toString())
            else xx += charWidth
            endHandleX = xx
            endHandleY = topPadding + r2 * rowHeight + rowHeight * 0.25f
        }
    }

    override fun performLongClick(): Boolean {
        val cb = onCharLongPress ?: return super.performLongClick()
        val idx = indexNear(downX, downY)
        if (idx >= 0 && cb(idx)) {
            // 长按成功：记录选择范围并绘制高亮与手柄
            val range = selectWordAt(idx)
            if (range.size == 2) {
                selStart = range[0]
                selEnd = range[1]
                updateHandlePositions()
                // 说明：这里不再回调 onSelectionChanged。长按回调 onCharLongPress 已经弹出了查词弹窗，
                // 若再次触发会重复弹出第二个弹窗，而第二个弹窗 show 前会 dismiss 第一个弹窗，
                // 触发其 OnDismissListener 清空刚刚建立的选中（selStart/selEnd），导致蓝色选区和手柄立即消失。
                invalidate()
            }
            return true
        }
        return super.performLongClick()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val n = originalText.length
        if (n == 0) return

        val totalRows = totalRows()
        val fm = textPaint.fontMetrics

        // 只绘制与当前可见区域相交的行：
        // 10000 字符约 300+ 行，逐行逐字绘制会让每帧产生上万个 drawText 调用，
        // 主线程被占满后输入法事件排队、连切换输入法都会卡住。
        val clipBounds = canvas.clipBounds
        val rowIndexSpan = if (rowHeight > 0f) rowHeight else 1f
        val firstVisibleRow: Int
        val lastVisibleRow: Int
        if (clipBounds.isEmpty || rowHeight <= 0f) {
            firstVisibleRow = 0
            lastVisibleRow = totalRows - 1
        } else {
            firstVisibleRow = (((clipBounds.top - topPadding) / rowIndexSpan).toInt() - 1)
                .coerceIn(0, maxOf(0, totalRows - 1))
            lastVisibleRow = (((clipBounds.bottom - topPadding) / rowIndexSpan).toInt() + 1)
                .coerceIn(0, maxOf(0, totalRows - 1))
        }

        // === 输入行光标位置预计算 ===
        // 光标行由目标字符决定；光标 x 在下面绘制输入行时用“同一套笔位规则”算出，
        // 保证光标永远紧贴最后一个已输入字形（错字变宽时也能跟着走）。
        val typedVisible = inputVisible.length
        val caretPos = if (caretVisibleIndex < 0) typedVisible
                        else minOf(caretVisibleIndex, typedVisible)
        val caretShown = cursorVisible && originalText.isNotEmpty() && visibleIndices.isNotEmpty()
        val caretAtEnd = caretShown && caretPos >= visibleIndices.size
        val caretTargetIdx = if (!caretShown) -1
                             else if (caretAtEnd) visibleIndices[visibleIndices.size - 1]
                             else visibleIndices[caretPos]
        var caretX = 0f
        var caretCaptured = false

        for (row in firstVisibleRow..lastVisibleRow) {
            val rowStart = if (row < rowStarts.size) rowStarts[row] else n
            val rowEnd = if (row + 1 < rowStarts.size) rowStarts[row + 1] else n
            if (rowStart >= rowEnd) continue

            val rowTop = topPadding + row * rowHeight
            // 本行输入行光标 x；NaN 表示光标不在本行。
            // 先给一个“槽位对齐”的默认值（尚未输入任何字符时就是这个位置），
            // 下面绘制输入行时若光标落在本行，会用实际笔位覆盖它。
            var rowCaretX = if (caretTargetIdx in rowStart until rowEnd) charXs[caretTargetIdx]
                            else Float.NaN

            // Row layout using percentages of rowHeight:
            // 0%    - 25%:  Original text area
            // 25%   - 55%:  Gap
            // 55%   - 75%:  Input text area
            // 75%   - 80%:  Small gap
            // 80%   - 82%:  Separator line
            // 82%   - 100%: Gap to next row

            // === Original text at 25% of row ===
            val originalBaseline = rowTop + rowHeight * 0.25f

            // === 已"高亮"的黄色背景块（长按弹窗"高亮"按钮写入）===
            for (hr in highlightedRanges) {
                val hs2 = maxOf(hr[0], rowStart)
                val he2 = minOf(hr[1], rowEnd)
                if (he2 > hs2) {
                    var hLeft2 = charXs[hs2]
                    var hRight2 = charXs[he2 - 1]
                    if (isEnglishContent) hRight2 += charW(originalText[he2 - 1])
                    else hRight2 += charWidth
                    val yTop = originalBaseline + fm.ascent - 2f
                    val yBottom = originalBaseline + fm.descent + 2f
                    canvas.drawRect(hLeft2, yTop, hRight2, yBottom, yellowHighlightPaint)
                }
            }

            // === 选中词高亮背景（与字形实际高度一致的矩形色块）===
            if (selStart in 0..n && selEnd in selStart..n && selEnd > selStart) {
                val hs = maxOf(selStart, rowStart)
                val he = minOf(selEnd, rowEnd)
                if (he > hs) {
                    var hLeft = charXs[hs]
                    var hRight = charXs[he - 1]
                    if (isEnglishContent) hRight += charW(originalText[he - 1])
                    else hRight += charWidth
                    // 依据字体的 ascent/descent 计算与字形实际高度匹配的矩形上下边界
                    val glyphTop = originalBaseline + fm.ascent - 2f
                    val glyphBottom = originalBaseline + fm.descent + 2f
                    canvas.drawRect(hLeft, glyphTop, hRight, glyphBottom, highlightPaint)
                }
            }

            for (i in rowStart until rowEnd) {
                val c = originalText[i]
                val color = getCharColor(i)
                // 目标字符是空格（含全角/薄空格）时，空格字形本身不可见：
                // 如果这里只上色，红色会被画在看不见的空白上，用户完全收不到“打错了”的反馈。
                // 改为在该槽位画一条红色短横标记，明确提示“这里本应输入空格”。
                if (color == colorWrong && c.isWhitespace()) {
                    val slotW = if (isEnglishContent) charW(c) else charWidth * 0.3f
                    val markW = maxOf(slotW, charW(' ') * 0.8f)
                    val markH = maxOf(3f, (fm.descent - fm.ascent) * 0.12f)
                    val markTop = originalBaseline + fm.descent - markH
                    canvas.drawRect(charXs[i], markTop, charXs[i] + markW, markTop + markH, spaceErrorPaint)
                    continue
                }
                textPaint.color = color
                canvas.drawText(c.toString(), charXs[i], originalBaseline, textPaint)
            }

            // === User input at 55% of row ===
            // 绘制规则（两条硬约束，必须同时满足）：
            //  A. 绝不做横向压缩：一律用字体自身的真实字宽绘制。早先版本用 textPaint.textScaleX
            //     把较宽的字形压进槽位（最多压到 60%），打错字母时该字会被挤成窄条，
            //     笔画粗细与同行其它字符明显不同，看起来“显示的不是正常字体”。
            //  B. 对齐不能全行累加：错误不得沿着整行向后传递（否则输入会相对原文逐步右移）。
            //     因此只允许在“一个词之内”累积笔位，每个词首字符必须回到 charXs[k]，
            //     见下面 1) 2) 3) 三条。
            val inputBaseline = rowTop + rowHeight * 0.55f
            if (inputVisible.isNotEmpty()) {
                textPaint.color = colorInputText
                // 笔位规则（三条硬约束）：
                //  1) 不压缩：字形永远用自身真实宽度绘制（不用 textScaleX 挤压）。
                //  2) 对齐以“词”为单位：每个词的首字符一定落在目标槽位 charXs[k] 上，
                //     因此错字最多影响它所在的那个词，绝不会像全行累加笔位那样越错越右移。
                //  3) 词内不压叠：若上一个字形比它的槽位更宽（打错字母时经常如此），
                //     后面的字只做“刚好够用”的右移（penX = max(penX, charXs[k])），
                //     保证任何两个字形都不会互相叠印。旧实现把每个字直接钉在 charXs[k]，
                //     宽字形会盖到右邻字上，看起来就是“两个字母糊成一团”。
                var penX = 0f
                var penRight = 0f
                for (k in rowStart until rowEnd) {
                    val r = if (k < visibleRank.size) visibleRank[k] else -1
                    if (r < 0) continue
                    if (r >= inputVisible.length) {
                        // 该槽位尚未输入：光标就停在这里（但要让开左边已经画出的字形）
                        if (k == caretTargetIdx) rowCaretX = maxOf(charXs[k], penRight)
                        break
                    }
                    val ch = inputVisible[r]
                    // 逐字对错着色：打错的字（包括“本该是空格却打了字母”）用错误色绘制，
                    // 用户能立刻在输入行看到红色反馈；正确字符仍用深灰，保持可读性。
                    textPaint.color =
                        if (charsMatch(ch, originalText[k])) colorInputText else colorWrong
                    val wordStart = k == rowStart || (k > 0 && originalText[k - 1].isWhitespace())
                    penX = if (wordStart) maxOf(charXs[k], penRight) else maxOf(penX, charXs[k])
                    if (k == caretTargetIdx && !caretAtEnd) rowCaretX = penX
                    // 空格类字符不绘制字形，但要占掉自己的宽度，后面的字不会骑到它上面
                    if (isBlankInputChar(ch)) {
                        penX += charW(' ')
                        penRight = penX
                        continue
                    }
                    canvas.drawText(ch.toString(), penX, inputBaseline, textPaint)
                    penX += charW(ch)
                    penRight = penX
                }
                if (caretAtEnd && caretTargetIdx in rowStart until rowEnd) {
                    rowCaretX = if (penRight > 0f) penRight else charXs[caretTargetIdx]
                }
            }
            if (!rowCaretX.isNaN()) {
                caretX = rowCaretX
                caretCaptured = true
            }

            // === Separator line (right below input text descent) ===
            val lineY = inputBaseline + fm.descent + 4f
            val lineStart: Float
            val lineEnd: Float
            if (isEnglishContent) {
                // 英文：分隔线占满整个可用宽度，各行长度一致
                lineStart = 8f
                lineEnd = width - 8f
            } else {
                lineStart = gridPadding - 4f
                lineEnd = gridPadding + charWidth * CHARS_PER_ROW + 4f
            }
            canvas.drawLine(lineStart, lineY, lineEnd, lineY, separatorPaint)
        }

        // === Blue cursor on user input line ===
        if (caretShown) {
            // 光标列取自上面输入行的同一次笔位计算（caretX / caretCaptured）：
            // 错字比槽位宽时，光标跟着被推后的字形走，不会停在字形中间或压在字上。
            val row = charRows[caretTargetIdx]
            val cursorX = if (caretCaptured) caretX
                          else {
                              val w = if (isEnglishContent) charW(originalText[caretTargetIdx])
                                      else charWidth
                              charXs[caretTargetIdx] + w
                          }
            val rowTop = topPadding + row * rowHeight
            val inputBaseline = rowTop + rowHeight * 0.55f
            val cursorTop = inputBaseline + fm.ascent - 4f
            val cursorBottom = inputBaseline + fm.descent + 2f

            canvas.drawLine(cursorX, cursorTop, cursorX, cursorBottom, cursorPaint)
        }

        // === 选中词两侧的拖动手柄（前后扩展选择）===
        if (selStart in 0 until n && selEnd in (selStart + 1)..n) {
            canvas.drawCircle(startHandleX, startHandleY, handleRadius, handlePaint)
            canvas.drawCircle(endHandleX, endHandleY, handleRadius, handlePaint)
        }
    }

    // 字符等价匹配：普通空格、全角空格(U+3000)、薄空格(U+2009)等空格类字符互相等价，
    // 用户在手机上按一次空格键即可匹配素材中的各类空格。
    private fun charsMatch(a: Char, b: Char): Boolean {
        if (a == b) return true
        return a.isWhitespace() && b.isWhitespace()
    }

    // 输入行不绘制字形、只推进笔位的字符（各类空格）。
    private fun isBlankInputChar(c: Char): Boolean =
        c == ' ' || c == '\u00A0' || c == '\u3000' || c == '\u2009' || c.isWhitespace()

    private fun getCharColor(index: Int): Int {
        if (index >= originalText.length) return colorPending
        val c = originalText[index]
        if (isSkippableChar(c)) return colorPending
        // 输入与正文逐字符对齐：仅换行自动跳过；空格需用户输入，空格类字符等价匹配。
        val r = if (index < visibleRank.size) visibleRank[index] else -1
        if (r < 0 || r >= inputVisible.length) return colorPending
        val got = inputVisible[r]
        return if (charsMatch(got, c)) colorCorrect else colorWrong
    }
}
