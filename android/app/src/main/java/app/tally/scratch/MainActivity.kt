package app.tally.scratch

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {

    private lateinit var repo: Repo
    private var snap: Snapshot? = null

    private enum class Tab(val label: String) { LIVE("Top prizes left"), GONE("Top prizes gone"), WATCH("Watching") }
    private enum class Sort(val label: String) {
        VALUE("best value now"), CHANCE("best top prize chance"), TOPLEFT("most top prizes left"),
        PRICE("price, low to high"), NEWEST("newest")
    }

    private var tab = Tab.LIVE
    private var sort = Sort.VALUE
    private var price: Double? = null

    private lateinit var root: FrameLayout
    private lateinit var refresh: SwipeRefreshLayout
    private lateinit var content: LinearLayout
    private lateinit var subtitle: TextView
    private lateinit var bannerBox: LinearLayout
    private lateinit var statsBox: LinearLayout
    private lateinit var tabsBox: LinearLayout
    private lateinit var chipsBox: LinearLayout
    private lateinit var sortText: TextView
    private lateinit var tabNote: TextView
    private lateinit var listBox: LinearLayout
    private lateinit var statusText: TextView
    private var detail: View? = null
    private var sheet: View? = null

    private val askNotify = registerForActivityResult(ActivityResultContracts.RequestPermission()) { Alerts.schedule(this) }
    private val scan = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val num = r.data?.getIntExtra("num", 0) ?: 0
        if (num != 0) snap?.games?.firstOrNull { it.num == num }?.let { openDetail(it) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        repo = Repo(this)
        Alerts.ensureChannel(this)
        buildHome()
        setContentView(root)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    sheet != null -> closeSheet()
                    detail != null -> closeDetail()
                    else -> { isEnabled = false; onBackPressedDispatcher.onBackPressed() }
                }
            }
        })

        repo.cached()?.let { show(it) }
        load()

        if (!repo.askedNotify) {
            repo.askedNotify = true
            if (Build.VERSION.SDK_INT >= 33) askNotify.launch(Manifest.permission.POST_NOTIFICATIONS) else Alerts.schedule(this)
        } else Alerts.schedule(this)
    }

    private fun load() {
        refresh.isRefreshing = true
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    val s = repo.fetch()
                    repo.diffAndRemember(s)
                    Result.success(s)
                } catch (e: Exception) { Result.failure(e) }
            }
            refresh.isRefreshing = false
            result.onSuccess { show(it) }.onFailure { e ->
                if (snap == null) {
                    statusText.text = (e.message ?: "Couldn't load the prize lists.") + "\nPull down to try again."
                    statusText.visibility = View.VISIBLE
                } else subtitle.text = "Showing saved data. " + (e.message ?: "")
            }
        }
    }

    // ---------------------------------------------------------------- home

    private fun buildHome() {
        root = FrameLayout(this).apply { setBackgroundColor(C.BG) }
        refresh = SwipeRefreshLayout(this).apply {
            setColorSchemeColors(C.MINT); setProgressBackgroundColorSchemeColor(C.CARD2)
            setOnRefreshListener { load() }
        }
        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false; isFillViewport = true }
        content = vbox().apply { setPadding(dp(20), dp(18), dp(20), dp(40)) }
        scroll.addView(content)
        refresh.addView(scroll)
        root.addView(refresh, FrameLayout.LayoutParams(MATCH, MATCH))

        // header
        val header = hbox()
        val titles = vbox()
        titles.addView(text("TALLY", 12f, C.MINT, BOLD).apply { letterSpacing = 0.25f })
        titles.addView(text("Scratch-offs", 32f, C.TEXT, BOLD).apply { setPadding(0, dp(6), 0, 0) })
        subtitle = text("Texas", 14f, C.DIM).apply { setPadding(0, dp(6), 0, 0) }
        titles.addView(subtitle)
        header.addView(titles, lp(0, WRAP, 1f))
        header.addView(iconButton(R.drawable.ic_gear) { openSheet() })
        content.addView(header)

        bannerBox = vbox().apply { setPadding(0, dp(18), 0, 0) }
        content.addView(bannerBox)

        // scan card
        val scanCard = hbox().apply {
            background = rounded(C.MINT, 22)
            setPadding(dp(18), dp(16), dp(18), dp(16))
            pressable { scan.launch(Intent(this@MainActivity, ScanActivity::class.java)) }
        }
        val scanIcon = ImageView(this).apply {
            setImageResource(R.drawable.ic_scan); setColorFilter(C.BG)
        }
        scanCard.addView(scanIcon, LinearLayout.LayoutParams(dp(30), dp(30)))
        val scanTexts = vbox().apply { setPadding(dp(14), 0, 0, 0) }
        scanTexts.addView(text("Scan a ticket", 18f, C.BG, BOLD))
        scanTexts.addView(text("See what's still left in its game", 13f, 0xCC000000.toInt()).apply { setPadding(0, dp(4), 0, 0) })
        scanCard.addView(scanTexts, lp(0, WRAP, 1f))
        content.addView(scanCard, lp().apply { topMargin = dp(18) })

        statsBox = hbox()
        content.addView(statsBox, lp().apply { topMargin = dp(14) })

        tabsBox = hbox().apply { background = rounded(C.CARD, 16, C.LINE); setPadding(dp(4), dp(4), dp(4), dp(4)) }
        content.addView(tabsBox, lp().apply { topMargin = dp(22) })

        tabNote = text("", 13f, C.DIM).apply { setLineSpacing(0f, 1.2f) }
        content.addView(tabNote, lp().apply { topMargin = dp(12) })

        chipsBox = hbox()
        val chipScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(chipsBox) }
        content.addView(chipScroll, lp().apply { topMargin = dp(14) })

        sortText = text("", 13f, C.DIM).apply {
            setPadding(0, dp(14), 0, dp(4))
            pressable {
                sort = Sort.values()[(sort.ordinal + 1) % Sort.values().size]
                animate().alpha(0f).setDuration(80).withEndAction { renderList(); animate().alpha(1f).setDuration(160).start() }.start()
            }
        }
        content.addView(sortText)

        statusText = text("Loading Texas prize lists…", 15f, C.DIM).apply {
            gravity = Gravity.CENTER; setPadding(0, dp(40), 0, dp(40))
        }
        content.addView(statusText)

        listBox = vbox()
        content.addView(listBox)

        content.addView(text(
            "Every ticket is a random draw, and no app can tell if a ticket is a winner before it's scratched. " +
                "Prize counts come from the Texas Lottery and are a few days behind. Chances and values are estimates " +
                "that assume prizes get claimed at the same pace tickets sell. You must be 18 or older to buy. " +
                "Need help with gambling? Call 1-800-GAMBLER.",
            12f, C.FAINT
        ).apply { setLineSpacing(0f, 1.25f) }, lp().apply { topMargin = dp(28) })
    }

    private fun show(s: Snapshot) {
        snap = s
        statusText.visibility = View.GONE
        subtitle.text = "Texas · prizes as of " + (if (s.asOf.isNotBlank()) Fmt.date(s.asOf) else "the latest list")
        renderBanner()
        renderStats()
        renderTabs()
        renderList()
    }

    private fun renderBanner() {
        bannerBox.removeAllViews()
        val c = repo.recentChanges() ?: return
        if (c.isEmpty) return
        val card = vbox().apply {
            background = rounded(C.CARD, 20, C.LINE); setPadding(dp(18), dp(16), dp(18), dp(16))
        }
        val (title, body) = Alerts.describe(c)
        val top = hbox()
        top.addView(View(this).apply { background = rounded(C.MINT, 4) }, LinearLayout.LayoutParams(dp(8), dp(8)))
        top.addView(text(title, 15f, C.TEXT, MEDIUM).apply { setPadding(dp(10), 0, 0, 0) }, lp(0, WRAP, 1f))
        card.addView(top)
        card.addView(text(body, 13f, C.DIM).apply { setLineSpacing(0f, 1.25f); setPadding(0, dp(8), 0, 0) })
        card.addView(text("Got it", 13f, C.MINT, MEDIUM).apply {
            setPadding(0, dp(12), 0, 0)
            pressable {
                repo.dismissChanges()
                card.animate().alpha(0f).translationY(-dp(8).toFloat()).setDuration(200).withEndAction { bannerBox.removeAllViews() }.start()
            }
        })
        bannerBox.addView(card)
        card.alpha = 0f; card.translationY = dp(10).toFloat()
        card.animate().alpha(1f).translationY(0f).setDuration(350).start()
    }

    private fun renderStats() {
        val s = snap ?: return
        statsBox.removeAllViews()
        val started = s.games.filter { !it.notStarted }
        val live = started.count { !it.topGone }
        val gone = started.count { it.topGone }
        val topLeft = started.sumOf { it.topLeft }
        fun tile(value: String, label: String, color: Int): View = vbox().apply {
            background = rounded(C.CARD, 18, C.LINE); setPadding(dp(14), dp(14), dp(14), dp(14))
            addView(text(value, 24f, color, BOLD))
            addView(text(label, 12f, C.DIM).apply { setPadding(0, dp(6), 0, 0) })
        }
        statsBox.addView(tile("$live", "games with top prizes", C.MINT), lp(0, WRAP, 1f))
        statsBox.addView(tile("$gone", "top prizes all gone", C.RED), lp(0, WRAP, 1f).apply { leftMargin = dp(10) })
        statsBox.addView(tile(Fmt.count(topLeft), "top prizes left", C.TEXT), lp(0, WRAP, 1f).apply { leftMargin = dp(10) })
    }

    private fun renderTabs() {
        val s = snap ?: return
        tabsBox.removeAllViews()
        val watched = repo.watched()
        for (t in Tab.values()) {
            val n = when (t) {
                Tab.LIVE -> s.games.count { !it.topGone }
                Tab.GONE -> s.games.count { it.topGone }
                Tab.WATCH -> s.games.count { it.num in watched }
            }
            val on = t == tab
            val label = if (t == Tab.WATCH) "Watching" else if (t == Tab.LIVE) "Prizes left" else "Prizes gone"
            val v = vbox().apply {
                gravity = Gravity.CENTER
                background = if (on) rounded(C.CARD2, 12) else null
                setPadding(0, dp(10), 0, dp(10))
                addView(text(label, 13f, if (on) C.TEXT else C.DIM, MEDIUM).apply { gravity = Gravity.CENTER })
                addView(text("$n", 11f, if (on) (if (t == Tab.GONE) C.RED else C.MINT) else C.FAINT).apply {
                    gravity = Gravity.CENTER; setPadding(0, dp(4), 0, 0)
                })
                pressable { if (tab != t) { tab = t; renderTabs(); renderList() } }
            }
            tabsBox.addView(v, lp(0, WRAP, 1f))
        }
        tabNote.text = when (tab) {
            Tab.LIVE -> "Games that still have at least one top prize unclaimed."
            Tab.GONE -> "Every top prize in these games has been claimed, but stores can still sell them. Only smaller prizes are left."
            Tab.WATCH -> "Games you starred. You get an alert when one of their top prizes is claimed."
        }
        // price chips
        chipsBox.removeAllViews()
        val prices = s.games.map { it.price }.distinct().sorted()
        fun chip(label: String, value: Double?) {
            val on = price == value
            chipsBox.addView(text(label, 14f, if (on) C.BG else C.TEXT, MEDIUM).apply {
                background = if (on) rounded(C.TEXT, 18) else rounded(C.CARD, 18, C.LINE)
                setPadding(dp(16), dp(9), dp(16), dp(9))
                pressable { if (price != value) { price = value; renderTabs(); renderList() } }
            }, LinearLayout.LayoutParams(WRAP, WRAP).apply { rightMargin = dp(8) })
        }
        chip("All", null)
        prices.forEach { chip(Fmt.money(it), it) }
    }

    private fun visibleGames(): List<Game> {
        val s = snap ?: return emptyList()
        val watched = repo.watched()
        var list = when (tab) {
            Tab.LIVE -> s.games.filter { !it.topGone }
            Tab.GONE -> s.games.filter { it.topGone }
            Tab.WATCH -> s.games.filter { it.num in watched }
        }
        price?.let { p -> list = list.filter { it.price == p } }
        val sorted = when (sort) {
            Sort.VALUE -> list.sortedByDescending { it.returnNow ?: -1.0 }
            Sort.CHANCE -> list.sortedBy { it.topChance ?: Double.MAX_VALUE }
            Sort.TOPLEFT -> list.sortedByDescending { it.topLeft }
            Sort.PRICE -> list.sortedWith(compareBy<Game> { it.price }.thenByDescending { it.returnNow ?: -1.0 })
            Sort.NEWEST -> list.sortedByDescending { it.num }
        }
        return sorted.sortedBy { it.notStarted }
    }

    private fun renderList() {
        sortText.text = SpannableStringBuilder("Sorted by ").apply {
            val st = length; append(sort.label); setSpan(ForegroundColorSpan(C.TEXT), st, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            append("  ·  tap to change")
        }
        listBox.removeAllViews()
        val games = visibleGames()
        if (snap != null && games.isEmpty()) {
            listBox.addView(text(
                if (tab == Tab.WATCH) "Tap the star on any game to watch it." else "No games here right now.",
                14f, C.DIM
            ).apply { gravity = Gravity.CENTER; setPadding(0, dp(30), 0, dp(30)) })
        }
        games.forEachIndexed { i, g -> listBox.addView(row(g, i), lp().apply { topMargin = dp(10) }) }
    }

    private fun row(g: Game, i: Int): View {
        val card = vbox().apply {
            background = rounded(C.CARD, 20, C.LINE)
            setPadding(dp(14), dp(14), dp(16), dp(14))
            pressable { openDetail(g) }
        }
        val top = hbox()
        val img = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = rounded(C.CARD2, 12); clipToOutline = true
        }
        Images.load(g.image, img, 240)
        top.addView(img, LinearLayout.LayoutParams(dp(54), dp(54)))

        val mid = vbox().apply { setPadding(dp(14), 0, dp(10), 0) }
        mid.addView(text(g.name, 16f, C.TEXT, MEDIUM).apply { maxLines = 2 })
        val sub = buildString {
            append(Fmt.money(g.price)); append("  ·  #"); append(g.num)
            g.top?.value?.let { append("  ·  top "); append(Fmt.shortPrize(it)) }
        }
        mid.addView(text(sub, 13f, C.DIM).apply { setPadding(0, dp(5), 0, 0) })
        top.addView(mid, lp(0, WRAP, 1f))

        val right = vbox().apply { gravity = Gravity.END }
        val color = if (g.topGone) C.RED else C.MINT
        right.addView(text("${g.topLeft}/${g.topTotal}", 20f, color, BOLD).apply { gravity = Gravity.END })
        right.addView(text(if (g.topGone) "top gone" else "top left", 11f, C.DIM).apply { gravity = Gravity.END; setPadding(0, dp(4), 0, 0) })
        top.addView(right)
        card.addView(top)

        val bar = BarView(this).apply {
            fraction = if (g.topTotal > 0) g.topLeft.toFloat() / g.topTotal else 0f
            this.color = color
        }
        card.addView(bar, lp(MATCH, dp(4)).apply { topMargin = dp(12) })
        bar.animateIn(minOf(i, 10) * 40L)

        val facts = hbox().apply { setPadding(0, dp(10), 0, 0) }
        fun fact(s: CharSequence, c: Int = C.DIM) = facts.addView(text(s, 12f, c).apply { setPadding(0, 0, dp(14), 0) })
        when {
            g.notStarted -> fact("Starts " + Fmt.date(g.start ?: ""), C.GOLD)
            else -> {
                g.returnNow?.let { fact("Value ${Fmt.cents(it)} per \$1", C.TEXT) }
                g.topChance?.let { fact("Top prize ${Fmt.oneIn(it)}") }
                if (g.returnNow == null) fact("${Math.round(g.fracLeft * 100)}% of prizes left")
            }
        }
        if (repo.isWatched(g.num)) facts.addView(ImageView(this).apply { setImageResource(R.drawable.ic_star_on) }, LinearLayout.LayoutParams(dp(14), dp(14)))
        card.addView(facts)

        card.alpha = 0f; card.translationY = dp(12).toFloat()
        card.animate().alpha(1f).translationY(0f).setStartDelay(minOf(i, 12) * 30L).setDuration(300)
            .setInterpolator(DecelerateInterpolator()).start()
        return card
    }

    // ---------------------------------------------------------------- detail

    private fun openDetail(g: Game) {
        closeDetail(animated = false)
        val scroll = ScrollView(this).apply {
            setBackgroundColor(C.BG); isVerticalScrollBarEnabled = false; tag = g.num
            isClickable = true
        }
        val box = vbox().apply { setPadding(dp(20), dp(14), dp(20), dp(40)) }
        scroll.addView(box)

        val bar = hbox()
        bar.addView(iconButton(R.drawable.ic_back) { closeDetail() })
        bar.addView(View(this), lp(0, 1, 1f))
        lateinit var star: ImageView
        star = iconButton(if (repo.isWatched(g.num)) R.drawable.ic_star_on else R.drawable.ic_star) {
            val on = repo.toggleWatch(g.num)
            star.setImageResource(if (on) R.drawable.ic_star_on else R.drawable.ic_star)
            star.animate().scaleX(1.2f).scaleY(1.2f).setDuration(120).withEndAction { star.animate().scaleX(1f).scaleY(1f).setDuration(160).start() }.start()
            renderTabs(); renderList()
        }
        bar.addView(star)
        box.addView(bar)

        val img = ImageView(this).apply {
            adjustViewBounds = true; scaleType = ImageView.ScaleType.FIT_CENTER
            background = rounded(C.CARD, 20); clipToOutline = true
            minimumHeight = dp(160)
        }
        Images.load(g.image, img, 1200)
        box.addView(img, lp().apply { topMargin = dp(18) })

        box.addView(text(g.name, 28f, C.TEXT, BOLD), lp().apply { topMargin = dp(20) })
        val sub = buildString {
            append("${Fmt.money(g.price)} ticket  ·  Game #${g.num}")
            g.start?.let { append(if (g.notStarted) "  ·  starts " else "  ·  started "); append(Fmt.date(it)) }
        }
        box.addView(text(sub, 14f, C.DIM), lp().apply { topMargin = dp(8) })

        val status = when {
            g.notStarted -> "Not on sale yet"
            g.topGone -> "All ${g.topTotal} top prizes have been claimed"
            else -> "${g.topLeft} of ${g.topTotal} top prizes still out there"
        }
        val sc = when { g.notStarted -> C.GOLD; g.topGone -> C.RED; else -> C.MINT }
        box.addView(text(status, 14f, sc, MEDIUM).apply {
            background = rounded((sc and 0x00FFFFFF) or 0x22000000, 14)
            setPadding(dp(14), dp(9), dp(14), dp(9))
        }, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(16) })

        // stat grid
        fun stat(label: String, value: String, note: String?, color: Int = C.TEXT): View = vbox().apply {
            background = rounded(C.CARD, 18, C.LINE); setPadding(dp(14), dp(14), dp(14), dp(14))
            addView(text(label, 12f, C.DIM))
            addView(text(value, 20f, color, BOLD).apply { setPadding(0, dp(8), 0, 0) })
            note?.let { addView(text(it, 11f, C.FAINT).apply { setPadding(0, dp(6), 0, 0) }) }
        }
        fun pair(a: View, b: View) {
            val r = hbox().apply { gravity = Gravity.TOP }
            r.addView(a, lp(0, WRAP, 1f)); r.addView(b, lp(0, WRAP, 1f).apply { leftMargin = dp(10) })
            box.addView(r, lp().apply { topMargin = dp(10) })
        }
        box.addView(View(this), lp(MATCH, dp(8)))
        pair(
            stat("Top prize", g.top?.let { Fmt.prizeLabel(it) } ?: "—", null, C.GOLD),
            stat("Top prize chance now", g.topChance?.let { Fmt.oneIn(it) } ?: if (g.topGone) "None left" else "—", "per ticket, estimate")
        )
        pair(
            stat("Chance of any prize", g.odds?.let { Fmt.oneIn(it) } ?: "—", "from the Texas Lottery"),
            stat(
                "Value now", g.returnNow?.let { "${Fmt.cents(it)} per \$1" } ?: "—",
                g.returnStart?.let { "was ${Fmt.cents(it)} at launch, estimate" } ?: "estimate"
            )
        )
        pair(
            stat("Prizes left", "${Math.round(g.fracLeft * 100)}%", "${Fmt.count(g.prizesLeft)} of ${Fmt.count(g.totalPrizes)}"),
            stat("Tickets left", g.ticketsLeft?.let { "~" + Fmt.big(it) } ?: "—", g.tickets?.let { "of ${Fmt.big(it.toDouble())} printed, estimate" })
        )

        // prize table
        box.addView(text("Every prize", 18f, C.TEXT, BOLD), lp().apply { topMargin = dp(26) })
        box.addView(text("Left now out of how many were printed", 13f, C.DIM), lp().apply { topMargin = dp(4) })
        val table = vbox().apply { background = rounded(C.CARD, 20, C.LINE); setPadding(dp(16), dp(6), dp(16), dp(6)) }
        g.prizes.forEachIndexed { i, p ->
            val r = vbox().apply { setPadding(0, dp(12), 0, dp(12)) }
            val line = hbox()
            line.addView(text(Fmt.prizeLabel(p), 15f, C.TEXT, MEDIUM), lp(0, WRAP, 1f))
            val gone = p.left == 0L
            line.addView(text("${Fmt.count(p.left)} / ${Fmt.count(p.total)}", 14f, if (gone) C.RED else C.DIM))
            r.addView(line)
            val b = BarView(this).apply {
                fraction = if (p.total > 0) p.left.toFloat() / p.total else 0f
                color = if (i == 0) (if (gone) C.RED else C.MINT) else if (gone) C.RED else C.TEXT
            }
            r.addView(b, lp(MATCH, dp(3)).apply { topMargin = dp(8) })
            b.animateIn(120L + i * 50L)
            table.addView(r)
            if (i < g.prizes.size - 1) table.addView(View(this).apply { setBackgroundColor(C.LINE) }, lp(MATCH, 1))
        }
        box.addView(table, lp().apply { topMargin = dp(12) })

        box.addView(text(
            "\"Value now\" estimates how much prize money is left for each dollar spent on this game today. " +
                "It's always under \$1, because the lottery keeps part of every sale. Every ticket is still a random draw.",
            12f, C.FAINT
        ).apply { setLineSpacing(0f, 1.25f) }, lp().apply { topMargin = dp(18) })

        val site = g.details ?: Repo.SITE_URL
        box.addView(text("Open this game on the Texas Lottery site", 14f, C.MINT, MEDIUM).apply {
            setPadding(0, dp(18), 0, dp(6))
            pressable { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(site))) }
        })

        root.addView(scroll, FrameLayout.LayoutParams(MATCH, MATCH))
        detail = scroll
        scroll.translationX = resources.displayMetrics.widthPixels.toFloat()
        scroll.animate().translationX(0f).setDuration(280).setInterpolator(DecelerateInterpolator(2f)).start()
    }

    private fun closeDetail(animated: Boolean = true) {
        val d = detail ?: return
        detail = null
        if (!animated) { root.removeView(d); return }
        d.animate().translationX(resources.displayMetrics.widthPixels.toFloat()).setDuration(220)
            .withEndAction { root.removeView(d) }.start()
    }

    // ---------------------------------------------------------------- settings

    private fun openSheet() {
        if (sheet != null) return
        val shade = FrameLayout(this).apply {
            setBackgroundColor(0xAA000000.toInt()); alpha = 0f
            setOnClickListener { closeSheet() }
        }
        val panel = vbox().apply {
            background = rounded(C.CARD, 26, C.LINE)
            setPadding(dp(22), dp(22), dp(22), dp(30))
            isClickable = true
        }
        panel.addView(text("Daily alerts", 22f, C.TEXT, BOLD))
        panel.addView(text(
            "Once a day, Tally checks the Texas prize lists and tells you which games lost their last top prize, " +
                "new games, and claims in games you watch.", 13f, C.DIM
        ).apply { setLineSpacing(0f, 1.25f); setPadding(0, dp(8), 0, 0) })

        fun toggle(label: String, get: () -> Boolean, set: (Boolean) -> Unit): View {
            val r = hbox().apply { setPadding(0, dp(16), 0, dp(4)) }
            r.addView(text(label, 15f, C.TEXT), lp(0, WRAP, 1f))
            val sw = text("", 13f, C.BG, MEDIUM).apply { setPadding(dp(14), dp(7), dp(14), dp(7)) }
            fun paint() {
                val on = get()
                sw.text = if (on) "On" else "Off"
                sw.setTextColor(if (on) C.BG else C.DIM)
                sw.background = if (on) rounded(C.MINT, 16) else rounded(C.CARD2, 16, C.LINE)
            }
            paint()
            sw.pressable { set(!get()); paint(); Alerts.schedule(this) }
            r.addView(sw)
            return r
        }
        panel.addView(toggle("Alerts", { repo.alertsOn }, { repo.alertsOn = it }))
        panel.addView(toggle("Send a summary even on quiet days", { repo.dailySummary }, { repo.dailySummary = it }))

        panel.addView(text("Time", 15f, C.TEXT), lp().apply { topMargin = dp(18) })
        val times = hbox()
        val hours = listOf(8, 10, 12, 18, 21)
        fun paintTimes() {
            for (i in 0 until times.childCount) {
                val h = hours[i]; val tv = times.getChildAt(i) as TextView
                val on = repo.alertHour == h
                tv.setTextColor(if (on) C.BG else C.TEXT)
                tv.background = if (on) rounded(C.TEXT, 16) else rounded(C.CARD2, 16, C.LINE)
            }
        }
        hours.forEach { h ->
            val label = when { h == 12 -> "12 PM"; h > 12 -> "${h - 12} PM"; else -> "$h AM" }
            times.addView(text(label, 13f, C.TEXT, MEDIUM).apply {
                gravity = Gravity.CENTER; setPadding(0, dp(9), 0, dp(9))
                pressable { repo.alertHour = h; paintTimes(); Alerts.schedule(this@MainActivity) }
            }, lp(0, WRAP, 1f).apply { rightMargin = dp(6) })
        }
        paintTimes()
        panel.addView(times, lp().apply { topMargin = dp(10) })

        panel.addView(text("Send a test alert now", 15f, C.MINT, MEDIUM).apply {
            setPadding(0, dp(22), 0, dp(4))
            pressable {
                if (!Alerts.canNotify(this@MainActivity)) {
                    if (Build.VERSION.SDK_INT >= 33) askNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    Alerts.notify(this@MainActivity, "Tally alerts are on", "You'll get your daily scratch-off check around this time you picked.", 2)
                }
            }
        })
        if (!Alerts.canNotify(this)) {
            panel.addView(text("Notifications are off for Tally. Tap the line above to allow them.", 12f, C.RED).apply { setPadding(0, dp(6), 0, 0) })
        }
        panel.addView(text(
            "Data: the Texas Lottery's public scratch-off prize list. Tally isn't made by or connected to the Texas Lottery.",
            12f, C.FAINT
        ).apply { setLineSpacing(0f, 1.25f); setPadding(0, dp(22), 0, 0) })

        shade.addView(panel, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM).apply {
            leftMargin = dp(10); rightMargin = dp(10); bottomMargin = dp(10)
        })
        root.addView(shade, FrameLayout.LayoutParams(MATCH, MATCH))
        sheet = shade
        shade.animate().alpha(1f).setDuration(180).start()
        panel.translationY = dp(300).toFloat()
        panel.animate().translationY(0f).setDuration(300).setInterpolator(DecelerateInterpolator(2f)).start()
    }

    private fun closeSheet() {
        val s = sheet ?: return
        sheet = null
        s.animate().alpha(0f).setDuration(180).withEndAction { root.removeView(s) }.start()
    }

    override fun onResume() {
        super.onResume()
        if (snap != null && System.currentTimeMillis() - repo.fetchedAt > 3 * 3600_000L) load()
    }
}
