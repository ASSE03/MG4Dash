package app.mg4dash.pages

import android.provider.CallLog
import android.provider.ContactsContract
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import app.mg4dash.BuildConfig
import app.mg4dash.R
import app.mg4dash.car.VehicleState
import app.mg4dash.pages.PhoneActivity.Entry
import app.mg4dash.system.Apps
import app.mg4dash.ui.PageContent
import app.mg4dash.ui.PageHost
import app.mg4dash.ui.Soft
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Phone page controller shared by [PhoneActivity] and inline [app.mg4dash.ui.PageDeck]. */
class PhonePage(internal val host: PageHost) : PageContent {
    private val activity get() = host.activity
    private val kit get() = host.kit
    private val header get() = host.header
    private val body get() = host.body
    private val simple get() = host.simple

    private lateinit var deviceLabel: TextView
    private lateinit var recentAdapter: EntryAdapter
    private lateinit var contactAdapter: EntryAdapter
    private lateinit var recentEmpty: TextView
    private lateinit var contactEmpty: TextView
    private lateinit var dialed: TextView
    /** What the keypad typed; [dialed] shows it as the country writes it. */
    private var typed = ""
    private fun enter(value: String) { typed = value; dialed.text = app.mg4dash.system.PhoneNumbers.show(activity, value) }
    private var contacts: List<Entry> = emptyList()
    private lateinit var recentCard: View
    private lateinit var padCard: View

    internal var simpleView: SimplePhone? = null

    override fun buildBody() {
        if (simple) {
            simpleView = SimplePhone(this).also { it.mount(body) }
            return
        }
        deviceLabel = kit.text("", 18f, R.color.text_sub)
        header.addView(deviceLabel, kit.lp(-2, -2, r = 16))
        header.addView(kit.text(activity.getString(R.string.ph_sync), 19f, R.color.text_value).apply {
            setPadding(kit.dp(16), kit.dp(12), kit.dp(16), kit.dp(12))
            setBackgroundResource(R.drawable.bg_button); Soft.onPage(this, R.drawable.bg_button)
            setOnClickListener { PhoneActivity.sync(activity, manual = true) }
        }, kit.lp(-2, -2, r = 12))
        header.addView(kit.text(activity.getString(R.string.ph_stock), 19f, R.color.text_sub).apply {
            setPadding(kit.dp(16), kit.dp(12), kit.dp(16), kit.dp(12))
            setBackgroundResource(R.drawable.bg_button); Soft.onPage(this, R.drawable.bg_button)
            setOnClickListener { Apps.open(activity, if (Apps.available(activity, Apps.BT_PHONE)) Apps.BT_PHONE else Apps.BT_CALL, "SAIC") }
        })

        // ── Recent ──
        val recent = kit.panel(activity.getString(R.string.ph_recent))
        recentCard = recent
        recentAdapter = EntryAdapter(showType = true)
        recentEmpty = kit.text(activity.getString(R.string.ph_no_phone), 18f, R.color.text_title).apply { maxLines = 3 }
        recent.addView(recentEmpty, kit.lp(-1, -2, t = 14))
        recent.addView(list(recentAdapter), kit.lp(-1, 0, 1f, t = 8))

        // ── Contacts ──
        val book = kit.panel(activity.getString(R.string.ph_contacts))
        val search = EditText(activity).apply {
            hint = activity.getString(R.string.sc_search); setSingleLine()
            setTextColor(kit.color(R.color.text_value)); setHintTextColor(kit.color(R.color.text_title))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
            setBackgroundResource(R.drawable.bg_button)
            setPadding(kit.dp(16), 0, kit.dp(16), 0)
            // Fork ASSE03 (repris du portage SWI68) : « Rechercher » du clavier Android le referme
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            setOnEditorActionListener { v, _, _ -> closeKeyboard(v); true }
        }
        searchField = search
        book.addView(search, kit.lp(-1, kit.dp(52), t = 12))
        contactAdapter = EntryAdapter(showType = false)
        contactEmpty = kit.text("", 18f, R.color.text_title).apply { maxLines = 3 }
        book.addView(contactEmpty, kit.lp(-1, -2, t = 10))
        val contactList = list(contactAdapter).apply { clipToPadding = false }
        book.addView(contactList, kit.lp(-1, 0, 1f, t = 6))
        hideKeyboard = app.mg4dash.ui.CarKeyboard.attach(search, span = {
            if (app.mg4dash.ui.Dock.rightSide(activity)) app.mg4dash.ui.CarKeyboard.spanOf(book, padCard)
            else app.mg4dash.ui.CarKeyboard.spanOf(recentCard, book)
        }) { open ->
            contactList.setPadding(0, 0, 0, if (open) kit.dp(app.mg4dash.ui.CarKeyboard.HEIGHT_DP) else 0)
        }
        search.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(e: android.text.Editable?) { filterContacts(e?.toString() ?: "") }
        })

        // ── Clavier ──
        val pad = kit.panel(activity.getString(R.string.ph_keypad))
        padCard = pad
        dialed = kit.text("", 40f, light = true).apply { gravity = Gravity.CENTER; ellipsize = android.text.TextUtils.TruncateAt.START }
        val dRow = kit.row()
        dRow.addView(dialed, kit.lp(0, kit.dp(64), 1f))
        dRow.addView(kit.roundButton(R.drawable.ic_backspace, 56) { enter(typed.dropLast(1)) }.apply {
            setOnLongClickListener { enter(""); true }
        })
        pad.addView(dRow, kit.lp(-1, -2, t = 4))
        val keys = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "*", "0", "#")
        keys.chunked(3).forEach { rowKeys ->
            val r = kit.row()
            rowKeys.forEachIndexed { i, k ->
                r.addView(kit.toggleTile(k) { enter(typed + k) }.apply {
                    textSize = 28f
                    if (k == "0") setOnLongClickListener { enter("$typed+"); true }
                }, kit.lp(0, -1, 1f, l = if (i > 0) 10 else 0))
            }
            pad.addView(r, kit.lp(-1, 0, 1f, t = 10))
        }
        val cb = kit.text(activity.getString(R.string.ph_call), 22f).apply {
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.bg_call)
            setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_phone, 0, 0, 0)
            compoundDrawablePadding = kit.dp(12)
            setPadding(kit.dp(24), 0, kit.dp(24), 0)
            // Fork ASSE03 (repris du portage SWI68) : pendant un appel, le bouton raccroche
            setOnClickListener { if (inCall) hangUp() else call(typed) }
        }
        callButton = cb
        pad.addView(cb, kit.lp(-1, kit.dp(64), t = 12))

        body.addView(recent, kit.lp(0, -1, 1f, r = 6))
        body.addView(book, kit.lp(0, -1, 1f, l = 6, r = 6))
        body.addView(pad, kit.lp(0, -1, 1f, l = 6))
    }

    private var hideKeyboard: (() -> Unit)? = null
    private var observerRegistered = false

    override fun onResume() {
        if (host.closedForMaintenance) return
        if (!BuildConfig.MOCK) app.mg4dash.system.SaicPhone.onHome(activity)
        load()
        callButton?.let { it.removeCallbacks(callWatch); it.post(callWatch) }   // Fork ASSE03 : Appeler / Raccrocher (pas en épuré)
        if (!observerRegistered) {
            activity.contentResolver.registerContentObserver(ContactsContract.AUTHORITY_URI, true, observer)
            activity.contentResolver.registerContentObserver(CallLog.Calls.CONTENT_URI, true, observer)
            observerRegistered = true
        }
    }

    override fun onPause() {
        if (host.closedForMaintenance) return
        hideKeyboard?.invoke()
        simpleView?.hideKeyboard()
        callButton?.removeCallbacks(callWatch)
        body.removeCallbacks(reload)
        if (observerRegistered) {
            try { activity.contentResolver.unregisterContentObserver(observer) } catch (_: Exception) {}
            observerRegistered = false
        }
    }

    override fun onDestroy() {
        if (host.closedForMaintenance) return
        hideKeyboard?.invoke()
        simpleView?.hideKeyboard()
        loading?.cancel()
        body.removeCallbacks(reload)
        if (observerRegistered) {
            try { activity.contentResolver.unregisterContentObserver(observer) } catch (_: Exception) {}
            observerRegistered = false
        }
    }

    /** The phone book or log changes (sync running): grouped reload. */
    private val reload = Runnable { load() }
    private val observer = object : android.database.ContentObserver(android.os.Handler(android.os.Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            if (!observerRegistered) return
            body.removeCallbacks(reload); body.postDelayed(reload, 1500)
        }
    }

    private var autoSyncDone = false

    override fun render(s: VehicleState) {}

    private fun list(adapter: EntryAdapter) = ListView(activity).apply {
        this.adapter = adapter
        divider = null; dividerHeight = kit.dp(6)
        selector = android.graphics.drawable.ColorDrawable(0)
        // Fork ASSE03 (repris du portage SWI68) : toucher un contact ou faire défiler la liste referme le clavier
        setOnItemClickListener { v, _, pos, _ -> closeKeyboard(v); call(adapter.items[pos].number) }
        setOnScrollListener(object : android.widget.AbsListView.OnScrollListener {
            override fun onScrollStateChanged(v: android.widget.AbsListView, state: Int) {
                if (state == android.widget.AbsListView.OnScrollListener.SCROLL_STATE_TOUCH_SCROLL) closeKeyboard(v)
            }
            override fun onScroll(v: android.widget.AbsListView, a: Int, b: Int, c: Int) {}
        })
    }

    // ── Fork ASSE03 : clavier refermé, bouton Raccrocher (page complète seulement) ──
    private var searchField: EditText? = null

    /** Referme le clavier, celui de MG4Dash comme celui d'Android, et retire le curseur de la recherche. */
    private fun closeKeyboard(v: android.view.View) {
        try {
            hideKeyboard?.invoke()
            searchField?.clearFocus()
            (activity.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                .hideSoftInputFromWindow(v.windowToken, 0)
        } catch (_: Exception) {}
    }

    private var callButton: android.widget.TextView? = null
    private var inCall = false
    private val callWatch = object : Runnable {
        override fun run() {
            val now = try { (activity.getSystemService(android.content.Context.TELECOM_SERVICE) as android.telecom.TelecomManager).isInCall } catch (_: Exception) { false }
            val b = callButton ?: return
            if (now != inCall) {
                inCall = now
                b.text = activity.getString(if (now) R.string.ph_hangup else R.string.ph_call)
                b.setBackgroundResource(if (now) R.drawable.bg_hangup else R.drawable.bg_call)
            }
            b.postDelayed(this, 1_000)
        }
    }
    private fun hangUp() {
        try {
            @Suppress("DEPRECATION")
            val ok = (activity.getSystemService(android.content.Context.TELECOM_SERVICE) as android.telecom.TelecomManager).endCall()
            app.mg4dash.system.Log.i("Phone", "hang up → $ok")
        } catch (e: Exception) {
            app.mg4dash.system.Log.w("Phone", "hang up: ${e.message}")
            app.mg4dash.ui.Toasts.show(activity, R.string.ph_call_failed, long = true)
        }
    }

    // ── Data ──

    private var loading: kotlinx.coroutines.Job? = null
    internal fun load() {
        loading?.cancel()
        loading = host.pageLifecycle.lifecycleScope.launch {
            val (device, calls, book) = withContext(Dispatchers.IO) {
                val d = PhoneActivity.connectedPhone()
                val c = PhoneActivity.recentCalls(activity)
                val b = PhoneActivity.contacts(activity)
                app.mg4dash.shortcuts.PhoneFavorites.remember(app.mg4dash.system.Prefs(activity), b, activity)
                Triple(d, c, b)
            }
            if (simple) {
                simpleView?.bind(device, calls, book)
            } else {
                deviceLabel.text = device ?: activity.getString(R.string.ph_not_connected)
                contacts = book
                recentAdapter.items = calls
                recentEmpty.visibility = if (calls.isEmpty()) View.VISIBLE else View.GONE
                recentEmpty.text = activity.getString(if (device == null) R.string.ph_no_phone else R.string.ph_no_calls)
                contactEmpty.text = activity.getString(if (device == null) R.string.ph_no_phone else R.string.ph_no_contacts)
                filterContacts("")
            }
            if (device == null) autoSyncDone = false
            else if (book.isEmpty() && calls.isEmpty() && !autoSyncDone) { autoSyncDone = true; PhoneActivity.sync(activity, manual = false) }
        }
    }

    private fun filterContacts(q: String) {
        contactAdapter.items = PhoneActivity.search(contacts, q)
        contactEmpty.visibility = if (contactAdapter.items.isEmpty()) View.VISIBLE else View.GONE
    }

    // ── Appel ──

    private fun call(number: String) = PhoneActivity.placeCall(activity, number)

    // ── Liste ──

    private inner class EntryAdapter(val showType: Boolean) : BaseAdapter() {
        var items: List<Entry> = emptyList()
            set(v) { field = v; notifyDataSetChanged() }
        override fun getCount() = items.size
        override fun getItem(p: Int) = items[p]
        override fun getItemId(p: Int) = p.toLong()
        override fun getView(p: Int, convert: View?, parent: ViewGroup?): View {
            val e = items[p]
            val row = kit.row().apply {
                setBackgroundResource(R.drawable.bg_button)
                setPadding(kit.dp(16), kit.dp(10), kit.dp(16), kit.dp(10))
                minimumHeight = kit.dp(72)
            }
            if (showType) {
                val (icon, color) = when (e.type) {
                    CallLog.Calls.INCOMING_TYPE -> R.drawable.ic_call_in to R.color.accent_cold
                    CallLog.Calls.OUTGOING_TYPE -> R.drawable.ic_call_out to R.color.accent_energy
                    CallLog.Calls.MISSED_TYPE, CallLog.Calls.REJECTED_TYPE -> R.drawable.ic_call_missed to R.color.accent_danger
                    else -> R.drawable.ic_phone to R.color.text_sub
                }
                row.addView(ImageView(activity).apply { setImageResource(icon); setColorFilter(kit.color(color)) },
                    LinearLayout.LayoutParams(kit.dp(28), kit.dp(28)))
            }
            val col = kit.column()
            col.addView(kit.text(e.name, 20f).apply {
                if (showType && (e.type == CallLog.Calls.MISSED_TYPE || e.type == CallLog.Calls.REJECTED_TYPE)) setTextColor(kit.color(R.color.accent_danger))
            })
            col.addView(kit.text(e.detail, 16f, R.color.text_sub), kit.lp(-1, -2, t = 4))
            row.addView(col, kit.lp(0, -2, 1f, l = if (showType) 16 else 0))
            row.addView(ImageView(activity).apply { setImageResource(R.drawable.ic_phone); setColorFilter(kit.color(R.color.accent_energy)) },
                LinearLayout.LayoutParams(kit.dp(26), kit.dp(26)))
            return row
        }
    }
}
