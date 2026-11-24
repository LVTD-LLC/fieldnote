package dev.fieldnote

import android.Manifest
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.media.MediaPlayer
import android.os.*
import android.view.*
import android.view.inputmethod.*
import android.widget.*
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.Executors

open class MainActivity : Activity() {
    private val book get() = application as Notebook
    private lateinit var root: LinearLayout
    private lateinit var body: LinearLayout
    private var page = "Library"
    private var detail: Long? = null
    private var filter = ""
    private var question = ""
    private var hits: List<Match>? = null
    private var answer: Answer? = null
    private var searching = false
    private var issue = ""
    private var generation = 0
    private val worker = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private var wave: Wave? = null
    private var timer: TextView? = null
    private var recordSince = 0L
    private var player: MediaPlayer? = null
    private var quick = false
    private var pendingPlan: RecordingPlan? = null
    private var shownNotes = 40
    private val changed: () -> Unit = {
        book.captureError?.let { toast(it); book.captureError = null }
        render()
    }
    private val tick = object : Runnable {
        override fun run() {
            if (book.active != null) {
                wave?.sample(book.peak)
                val elapsed = duration(System.currentTimeMillis()-recordSince)
                if (timer?.text != elapsed) timer?.text = elapsed
            }
            handler.postDelayed(this, 110)
        }
    }
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.setDecorFitsSystemWindows(false)
        pendingPlan = state?.getBundle("pendingPlan")?.let(RecordingPlan::from)
        page = state?.getString("page") ?: "Library"
        filter = state?.getString("filter") ?: ""
        question = state?.getString("question") ?: ""
        detail = state?.getLong("detail")?.takeIf { it > 0 }
        quick = this is QuickCaptureActivity && intent.action == "dev.fieldnote.RECORD" && state == null
        render()
    }
    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        pendingPlan?.let { out.putBundle("pendingPlan",it.bundle()) }
        out.putString("page",page); out.putString("filter",filter); out.putString("question",question)
        out.putLong("detail",detail ?: 0)
    }
    override fun onNewIntent(value: Intent) {
        super.onNewIntent(value); setIntent(value)
        quick = this is QuickCaptureActivity && value.action == "dev.fieldnote.RECORD"
        if (hasWindowFocus()) handleQuick()
    }
    override fun onWindowFocusChanged(focus: Boolean) { super.onWindowFocusChanged(focus); if (focus) handleQuick() }
    private fun handleQuick() {
        if (!quick) return
        quick = false; detail = null; page = "Library"
        if (book.active == null && !book.starting) record() else render()
    }
    override fun onStart() { super.onStart(); book.listeners += changed; render(); tick.run() }
    override fun onStop() { book.listeners -= changed; handler.removeCallbacks(tick); releasePlayer(); super.onStop() }
    override fun onDestroy() { generation++; worker.shutdownNow(); super.onDestroy() }
    @Deprecated("Android back navigation")
    override fun onBackPressed() {
        if (detail != null || page != "Library" || filter.isNotEmpty()) {
            if (detail != null) detail = null else { page="Library"; filter="" }
            releasePlayer(); render()
        } else super.onBackPressed()
    }
    private fun record() {
        releasePlayer()
        if (book.active != null) { CaptureService.stop(this); return }
        if (book.starting) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            val permissions = mutableListOf(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= 33) permissions += Manifest.permission.POST_NOTIFICATIONS
            requestPermissions(permissions.toTypedArray(), 11); return
        }
        book.starting = true
        try { CaptureService.start(this) }
        catch (e: RuntimeException) { book.starting=false; toast("Could not start recording. Open Fieldnote and try again.") }
    }
    override fun onRequestPermissionsResult(code: Int, names: Array<String>, grants: IntArray) {
        super.onRequestPermissionsResult(code,names,grants)
        if (code == 12) {
            val plan = pendingPlan ?: return
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) applyPlan(plan)
            else { pendingPlan=null; toast("Allow microphone access to enable automatic recording.") }
            return
        }
        if (code == 11 && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) record()
        else if (code == 11) toast("Allow microphone access to record a thought.")
    }
    private fun applyPlan(plan: RecordingPlan) {
        pendingPlan = plan
        if (plan.mode != RecordingMode.MANUAL && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            val permissions = mutableListOf(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= 33) permissions += Manifest.permission.POST_NOTIFICATIONS
            requestPermissions(permissions.toTypedArray(),12)
            return
        }
        if (plan.mode == RecordingMode.DAILY && !CaptureService.canSchedule(this)) {
            try {
                val intent = Intent(android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                    android.net.Uri.parse("package:$packageName"))
                startActivityForResult(intent,13)
            } catch (e: ActivityNotFoundException) {
                pendingPlan = null
                toast("Allow alarms and reminders for Fieldnote in Android settings, then apply your schedule.")
            }
            return
        }
        pendingPlan = null
        releasePlayer()
        try { CaptureService.configure(this, plan) }
        catch (e: RuntimeException) { toast("Could not apply recording mode. Open Fieldnote and try again.") }
    }

    @Deprecated("Android activity result")
    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        super.onActivityResult(code,result,data)
        if (code == 13) {
            val plan = pendingPlan ?: return
            if (CaptureService.canSchedule(this)) applyPlan(plan)
            else { pendingPlan=null; toast("Daily recording needs alarms and reminders access.") }
        }
    }
    private fun toast(s: String) = Toast.makeText(this,s,Toast.LENGTH_LONG).show()
    private fun releasePlayer() { player?.release(); player=null }
    private val fill = -1
    private val wrap = -2
    private fun col() = LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
    private fun row() = LinearLayout(this).apply { gravity=Gravity.CENTER_VERTICAL }
    private fun LinearLayout.put(v: View, w: Int=fill, h: Int=wrap, weight: Float=0f) {
        addView(v,LinearLayout.LayoutParams(if(w<0) w else dp(w),if(h<0) h else dp(h),weight))
    }
    private fun LinearLayout.gap(n: Int) = put(Space(this@MainActivity),1,n)
    private fun LinearLayout.line() = put(View(this@MainActivity).apply { setBackgroundColor(rule) },fill,1)
    private fun View.pad(x:Int,y:Int) = setPadding(dp(x),dp(y),dp(x),dp(y))
    private fun label(s:String, size:Int, color:Int=ink, face:String="sans-serif", bold:Boolean=false) = TextView(this).apply {
        text=s; textSize=size.toFloat(); setTextColor(color)
        typeface=Typeface.create(if (face=="serif") resources.getFont(R.font.spectral) else Typeface.create(face,Typeface.NORMAL),if(bold) Typeface.BOLD else Typeface.NORMAL); includeFontPadding=false
    }
    private fun small(s:String) = label(s.uppercase(Locale.getDefault()),11,mute,"sans-serif-medium").apply { letterSpacing=.12f }
    private fun action(kind:String, name:String, click:(View)->Unit) = FrameLayout(this).apply {
        contentDescription=name; isFocusable=true
        addView(Symbol(this@MainActivity,kind,ink),FrameLayout.LayoutParams(dp(22),dp(22),Gravity.CENTER))
        setOnClickListener(click)
    }
    private fun day(t:Long,pattern:String) = Instant.ofEpochMilli(t).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern(pattern))
    private fun duration(ms:Long) = String.format(Locale.ROOT,"%d:%02d",ms.coerceAtLeast(0)/60000,ms.coerceAtLeast(0)/1000%60)
    private fun render() {
        wave=null; timer=null
        root=col().apply { setBackgroundColor(paper); isFocusableInTouchMode=true }
        setContentView(root)
        root.setOnApplyWindowInsetsListener { v, insets ->
            val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
            v.setPadding(safe.left,safe.top,safe.right,safe.bottom); insets
        }
        root.requestApplyInsets()
        val bar=row().apply { pad(20,0) }
        if (detail!=null) bar.put(action("back","Back") { detail=null; releasePlayer(); render() },44,48)
        else bar.put(Symbol(this,"wave",forest),27,30)
        bar.put(label("  Fieldnote",24,ink,"serif",true),0,wrap,1f)
        val options=action("more","Fieldnote settings",::showMenu)
        bar.put(options,44,48)
        root.put(bar,fill,60); root.line()
        val scroller=ScrollView(this).apply { isFillViewport=true; isVerticalScrollBarEnabled=false }
        body=col().apply { pad(23,23) }; scroller.addView(body)
        root.put(scroller,fill,0,1f)
        val current=detail?.let { book.library.get(it) }
        if (current!=null) showNote(current) else if (page=="Recall") recall() else library()
        root.line()
        val nav=row()
        for ((name,icon) in listOf("Library" to "library","Recall" to "search")) {
            val selected=name==page
            val item=row().apply {
                gravity=Gravity.CENTER; contentDescription=name; isFocusable=true
                if(selected) setBackgroundColor(0xffe8eddf.toInt())
                setOnClickListener { detail=null; page=name; releasePlayer(); render() }
            }
            item.put(Symbol(this,icon,if(selected) forest else mute),20,20)
            item.put(label("  $name",15,if(selected) forest else mute,"sans-serif-medium"),wrap)
            nav.put(item,0,52,1f)
        }
        root.put(nav)
    }
    private fun library() {
        body.put(small(day(System.currentTimeMillis(),"EEEE, MMMM d")))
        body.gap(7); body.put(label("Thought library",39,ink,"serif")); body.gap(21)
        val active=book.active
        val card=col().apply {
            pad(19,17); background=shape(forest,20,null,this@MainActivity)
            contentDescription=if(active==null) "Record a thought" else if (book.automaticSession) "Turn off automatic recording" else "Stop and save recording"
            isFocusable=true; setOnClickListener { record() }
        }
        val head=row()
        val circle=FrameLayout(this).apply {
            background=shape(lime,23,null,this@MainActivity)
            addView(Symbol(this@MainActivity,if(active==null) "mic" else "stop",forest),
                FrameLayout.LayoutParams(dp(23),dp(23),Gravity.CENTER))
        }
        head.put(circle,42,42)
        head.put(label(if(active==null) "  Record a thought" else if (book.automaticSession) "  Turn off" else "  Stop & save",21,paper,"serif"),0,wrap,1f)
        if (active!=null) {
            recordSince=book.sessionStartedAt
            timer=label(duration(System.currentTimeMillis()-recordSince),15,lime,"monospace"); head.put(timer!!,wrap)
        }
        card.put(head); card.gap(12)
        wave=Wave(this,active!=null); card.put(wave!!,fill,47)
        body.put(card)
        val plan = RecordingPlan.load(book.planPrefs)
        if (plan.mode != RecordingMode.MANUAL) {
            val status = when {
                !book.armed -> "Resume automatic recording"
                plan.mode == RecordingMode.CONTINUOUS -> "24/7 recording enabled"
                else -> "Daily · ${RecordingPlan.clock(plan.start)}–${RecordingPlan.clock(plan.end)}"
            }
            body.gap(8); body.put(button(status) { showRecordingPlan(plan, ::applyPlan) })
        }
        body.gap(28)
        val notes=book.library.index()
        val visible = notes.filter { filter.isBlank() || filter in it.tags }
        val tags = notes.flatMap { it.tags }.groupingBy { it }.eachCount()
        val header=row()
        val heading = if (filter.isBlank()) "Recent thoughts" else "#$filter"
        header.put(label("$heading  ·  ${visible.size}",23,ink,"serif"),0,wrap,1f)
        if (tags.isNotEmpty()) header.put(button("Browse tags") {
            val choices = tags.keys.sortedWith(String.CASE_INSENSITIVE_ORDER)
            AlertDialog.Builder(this).setTitle("Browse tags")
                .setItems(choices.map { "$it  ·  ${tags.getValue(it)}" }.toTypedArray()) { _, index ->
                    filter = choices[index]; render()
                }.setNegativeButton("Close",null).show()
        },wrap,44)
        body.put(header); body.gap(11); body.line()
        if (notes.isEmpty()) {
            body.gap(22)
            body.put(label("Your first thought goes here.",19,ink,"serif"))
            body.gap(7); body.put(label("Tap the microphone. Fieldnote transcribes and tags your words on this phone.",15,mute))
        } else {
            if(filter.isNotEmpty()) body.put(button("Clear filter  ·  $filter") { filter=""; render() })
            book.library.page(visible.take(shownNotes).map { it.id }).forEach { noteRow(it,null) }
            if (visible.size > shownNotes) body.put(button("Show more thoughts") { shownNotes += 40; render() })
        }
    }
    private fun stateTitle(n:Note) = when(n.state) {
        "ready" -> n.title
        "failed" -> "Transcription interrupted"
        "silent" -> "No speech detected"
        "capturing" -> "Recording…"
        else -> "Processing on device…"
    }
    private fun noteRow(n:Note,excerpt:String?) {
        val block=col().apply { pad(0,14); setOnClickListener { detail=n.id; render() }; isFocusable=true }
        block.put(small(day(n.created,"MMM d  ·  HH:mm")+"  ·  "+duration(n.duration)))
        block.gap(6); block.put(label(stateTitle(n),21,ink,"serif"))
        if (!excerpt.isNullOrBlank()) { block.gap(6); block.put(label(excerpt,14,mute)) }
        if (n.tags.isNotEmpty()) { block.gap(8); block.put(tagButtons(n.tags)) }
        body.put(block); body.line()
    }
    private fun button(s:String,click:()->Unit) = Button(this).apply {
        text=s; isAllCaps=false; setTextColor(forest); textSize=15f
        background=shape(0xffe8eddf.toInt(),12,null,this@MainActivity); setOnClickListener { click() }
    }
    private fun tagButtons(tags: List<String>): View {
        val chips = row()
        for (tag in tags) {
            val chip = label("#$tag",14,forest,"sans-serif-medium").apply {
                pad(10,6)
                background = shape(0xffe8eddf.toInt(),12,null,this@MainActivity)
                isFocusable = true
                contentDescription = "Filter by $tag"
                setOnClickListener { detail=null; page="Library"; filter=tag; releasePlayer(); render() }
            }
            chips.put(chip,wrap,wrap)
            chips.put(Space(this),6,1)
        }
        return HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled=false; addView(chips) }
    }

    private fun showNote(n:Note) {
        body.put(small(day(n.created,"MMM d, yyyy  ·  HH:mm")+"  ·  "+duration(n.duration)))
        body.gap(10); body.put(label(stateTitle(n),32,ink,"serif")); body.gap(16)
        if (book.audio(n.id).isFile) body.put(button(if(player==null) "Play recording" else "Stop playback") {
            if(player!=null) releasePlayer() else {
                try {
                    val p=MediaPlayer(); player=p; p.setDataSource(book.audio(n.id).path)
                    p.prepare(); p.setOnCompletionListener { releasePlayer(); render() }; p.start()
                } catch(e:Exception) { releasePlayer(); toast("Could not play this recording.") }
            }
            render()
        },fill,48) else body.put(label("Transcript only",14,mute))
        if (n.tags.isNotEmpty()) {
            body.gap(18); body.put(small("Tags")); body.gap(7); body.put(tagButtons(n.tags))
        }
        body.gap(23); body.line(); body.gap(18); body.put(small("Transcript")); body.gap(9)
        body.put(label(n.transcript.ifBlank { stateTitle(n) },18).apply {
            setLineSpacing(dp(3).toFloat(),1f); setTextIsSelectable(true)
        })
        if(n.dates.isNotEmpty()) { body.gap(18); body.put(small("Dates mentioned")); body.gap(7); body.put(label(n.dates.joinToString("  ·  "),17)) }
        if(n.state=="failed" || n.state=="silent") {
            body.gap(18); body.put(button("Retry transcription") {
                book.library.change(n.id,"pending"); book.process(n.id); render()
            })
        }
        if(n.state!="pending" && n.state!="capturing") {
            body.gap(26); body.put(button("Delete thought") {
                AlertDialog.Builder(this).setMessage("Delete this thought from this phone?")
                    .setNegativeButton("Cancel",null).setPositiveButton("Delete") { _,_ ->
                        releasePlayer(); book.library.remove(n.id); book.audio(n.id).delete()
                        hits=hits?.filter { it.note.id!=n.id }; if (answer?.source?.id == n.id) answer=null; detail=null; render()
                    }.show()
            })
        }
    }
    private fun recall() {
        body.put(label("Recall",40,ink,"serif")); body.gap(8)
        body.put(label("Ask about something you recorded.",16,mute)); body.gap(21)
        val box=row().apply { pad(10,0); background=shape(0xfffffff9.toInt(),15,rule,this@MainActivity) }
        val input=EditText(this).apply {
            setSingleLine(); setText(question); setSelection(text.length); hint="What did I say about…"
            setTextColor(ink); setHintTextColor(mute); textSize=16f; background=null
            imeOptions=EditorInfo.IME_ACTION_SEARCH
            addTextChangedListener(object:android.text.TextWatcher {
                override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int) {}
                override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int) { question=s.toString() }
                override fun afterTextChanged(s:android.text.Editable?) {}
            })
        }
        val submit = {
            question=input.text.toString().trim()
            if(question.isNotEmpty()) {
                getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(input.windowToken,0)
                search(question)
            }
        }
        input.setOnEditorActionListener { _,_,_ -> submit(); true }
        box.put(input,0,54,1f); box.put(action("arrow","Search thoughts") { submit() },44,48)
        body.put(box); body.gap(24)
        when {
            searching -> body.put(label("Searching your thoughts…",16,mute))
            issue.isNotEmpty() -> body.put(label(issue,16,mute))
            hits==null -> Unit
            hits!!.isEmpty() -> body.put(label("No matching passages. Try another question.",17,mute))
            else -> {
                answer?.let { a ->
                    val card=col().apply {
                        pad(16,16); background=shape(0xffe8eddf.toInt(),14,null,this@MainActivity)
                        setOnClickListener { detail=a.source.id; render() }; isFocusable=true
                    }
                    card.put(small("Answer from your recording")); card.gap(8)
                    card.put(label("“${a.quote}”",24,forest,"serif")); card.gap(9)
                    card.put(label(day(a.source.created,"MMM d · HH:mm")+"  ↗",13,mute))
                    body.put(card); body.gap(18)
                }
                body.put(small("From your recordings")); body.gap(7); hits!!.forEach { noteRow(it.note,it.excerpt) } }
        }
    }
    private fun search(q:String) {
        val token=++generation; searching=true; issue=""; render()
        worker.execute {
            val result=runCatching {
                val encoder=book.intelligence.encoder
                val matches=book.library.search(q,encoder)
                matches to encoder.answer(q,matches)
            }
            runOnUiThread {
                if(token!=generation || isDestroyed) return@runOnUiThread
                hits=result.getOrNull()?.first; answer=result.getOrNull()?.second; searching=false
                if(result.isFailure) issue="Search was interrupted. Please try again."
                if(page=="Recall" && detail==null) render()
            }
        }
    }
    private fun showMenu(anchor: View) {
        val menu = PopupMenu(this, anchor)
        menu.menu.add("Recording mode").setOnMenuItemClickListener {
            showRecordingPlan(RecordingPlan.load(book.planPrefs), ::applyPlan)
            true
        }
        menu.menu.add("Spoken language").setOnMenuItemClickListener {
            val choices = Speech.languages.map { code ->
                val localeCode = if (code == "jw") "jv" else code
                code to java.util.Locale.forLanguageTag(localeCode).displayLanguage
            }.sortedBy { it.second }
            val options = listOf("auto" to "Detect automatically") + choices
            val selected = Speech.language(this)
            AlertDialog.Builder(this).setTitle("Spoken language")
                .setSingleChoiceItems(options.map { it.second }.toTypedArray(), options.indexOfFirst { it.first == selected }) { dialog, index ->
                    Speech.setLanguage(this, options[index].first)
                    dialog.dismiss()
                }.setNegativeButton("Close", null).show()
            true
        }
        menu.menu.add("Audio retention").setOnMenuItemClickListener {
            val options = arrayOf("Delete audio after transcription", "Keep audio for playback")
            val explanation = label("Applies to manual recordings. Audio is kept for retry if transcription fails or detects no speech.",15,mute)
            explanation.pad(24,12)
            AlertDialog.Builder(this).setTitle("Audio retention").setView(explanation)
                .setSingleChoiceItems(options, if (book.autoDeleteAudio) 0 else 1) { dialog, index ->
                    book.autoDeleteAudio = index == 0
                    dialog.dismiss()
                }.setNegativeButton("Close",null).show()
            true
        }
        menu.menu.add("Add recording widget").setOnMenuItemClickListener {
            val manager = android.appwidget.AppWidgetManager.getInstance(this)
            val widget = ComponentName(this, CaptureWidget::class.java)
            if (!manager.isRequestPinAppWidgetSupported || !manager.requestPinAppWidget(widget, null, null)) {
                toast("Long-press your home screen, open Widgets, and choose Fieldnote.")
            }
            true
        }
        menu.menu.add("Agent access").setOnMenuItemClickListener { settings(); true }
        menu.show()
    }
    private fun settings() {
        val prefs=getSharedPreferences("access",MODE_PRIVATE)
        AlertDialog.Builder(this).setTitle("Agent access")
            .setMessage("Allow agents on an authorized Android debugging computer to search transcripts through the Fieldnote MCP bridge. Audio stays on the phone. Access is currently "+if(prefs.getBoolean("agent",false)) "on." else "off.")
            .setNegativeButton("Close",null).setPositiveButton(if(prefs.getBoolean("agent",false)) "Turn off" else "Allow access") { _,_ ->
                prefs.edit().putBoolean("agent",!prefs.getBoolean("agent",false)).commit()
            }.show()
    }
}

// Private recording screen used by the launcher shortcut.
class QuickCaptureActivity : MainActivity()
