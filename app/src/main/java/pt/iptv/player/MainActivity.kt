package pt.iptv.player

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.LruCache
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.*
import java.net.URL

class MainActivity : AppCompatActivity() {
    private lateinit var searchInput: EditText
    private lateinit var status: TextView
    private lateinit var groupList: ListView
    private lateinit var adapter: ChannelAdapter
    private lateinit var groupAdapter: GroupAdapter
    private lateinit var channelList: ListView
    private var favCache: Set<String> = emptySet()

    private var all: List<Channel> = emptyList()
    private var groups: List<String> = emptyList()
    private var currentGroup = ALL

    companion object {
        const val ALL = "Todos"
        var channelsToShow: List<Channel> = emptyList()   // vem do login
        var playlist: List<Channel> = emptyList()         // partilhada com o leitor
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Se o Android fechou a app em segundo plano, repor a sessão e a lista guardadas
        var restored = false
        if (channelsToShow.isEmpty() && Store.restoreSession(this)) {
            channelsToShow = Store.loadChannels(this, Session.providerId, Session.user) ?: emptyList()
            restored = channelsToShow.isNotEmpty()
        }
        all = channelsToShow
        if (all.isEmpty()) { finish(); return }
        setContentView(R.layout.activity_main)
        findViewById<TextView>(R.id.title).text = Session.title.ifBlank { getString(R.string.app_name) }
        findViewById<TextView>(R.id.sub).text = Session.sub
        findViewById<Button>(R.id.backBtn).setOnClickListener { finish() }
        Tabs.setup(this, 0)
        findViewById<Button>(R.id.searchBtn).setOnClickListener { startActivity(Intent(this, SearchActivity::class.java)) }
        findViewById<Button>(R.id.settingsBtn).setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        findViewById<Button>(R.id.guideAllBtn).setOnClickListener {
            NowNextActivity.channels = adapter.items
            NowNextActivity.groupName = currentGroup
            startActivity(Intent(this, NowNextActivity::class.java))
        }
        searchInput = findViewById(R.id.searchInput)
        searchInput.keyboardOnlyOnOk()
        searchInput.isFocusable = false; searchInput.isFocusableInTouchMode = true   // comando nunca passa por aqui
        status = findViewById(R.id.status)
        groupList = findViewById(R.id.groupList)
        val list = findViewById<ListView>(R.id.channelList)
        channelList = list
        groupAdapter = GroupAdapter(this, groupList)

        // ----- Grupos (coluna da esquerda) -----
        groups = computeGroups()
        // abrir no grupo do último canal visto
        val lastGroup = lastPrefs().getString("grp_${Session.providerId}", null)
        if (lastGroup != null && lastGroup in groups && !Parental.locked("live", lastGroup)) currentGroup = lastGroup
        refreshGroupLabels()
        groupList.setOnItemClickListener { _, _, pos, _ ->
            val g = groups[pos]
            groupList.setItemChecked(groups.indexOf(currentGroup), true)   // só muda depois do PIN, se for preciso
            val open = {
                currentGroup = g
                refreshGroupLabels()
                groupList.setItemChecked(pos, true)
                applyFilter()
                list.setSelection(0)
            }
            if (Parental.locked("live", g)) Parental.ask(this) { open() } else open()
        }

        // ----- Canais (coluna da direita) -----
        adapter = ChannelAdapter()
        list.adapter = adapter
        list.setOnItemClickListener { _, _, pos, _ ->
            val items = adapter.items
            val go = {
                playlist = items
                adapter.notifyDataSetChanged()
                startActivity(Intent(this, PlayerActivity::class.java).putExtra("index", pos))
            }
            if (Parental.channelLocked(items[pos])) Parental.ask(this) { go() } else go()
        }
        // No comando da TV: manter OK carregado abre o menu (favorito / guia). O guia completo está no botão 📅 GUIA TV.
        list.setOnItemLongClickListener { _, _, pos, _ -> channelMenu(adapter.items, pos); true }

        searchInput.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) = applyFilter()
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        applyFilter()

        // a lista veio da cópia guardada: atualizar por trás
        if (restored || intent.getBooleanExtra("refresh", false)) refreshInBackground()
        openAssistChannel(intent)
        Expired.warnIfEnding(this)           // aviso 2 dias antes de a subscrição terminar
        CloudSync.pull(this)                 // favoritos e continuar a ver seguem a conta
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        openAssistChannel(intent)
    }

    /** Abre o canal pedido pela assistência, com a lista de canais por baixo. */
    private fun openAssistChannel(i: Intent) {
        val key = i.getStringExtra("assistPlayKey") ?: return
        i.removeExtra("assistPlayKey")
        val ch = all.firstOrNull { Api.channelKey(it) == key } ?: return
        val list = all.filter { it.group == ch.group }
        playlist = list
        startActivity(Intent(this, PlayerActivity::class.java).putExtra("index", list.indexOf(ch)))
    }

    /** Vai buscar a lista atualizada ao servidor sem bloquear o ecrã. */
    private fun refreshInBackground() {
        val pid = Session.providerId; val u = Session.user; val pw = Session.pass
        lifecycleScope.launch {
            try {
                val r = withContext(Dispatchers.IO) {
                    Sync.fetch(this@MainActivity, pid, u, pw).also { Sync.apply(this@MainActivity, it, u, pw) }
                }
                findViewById<TextView>(R.id.title).text = Session.title
                findViewById<TextView>(R.id.sub).text = Session.sub
                val selKey = adapter.items.getOrNull(channelList.selectedItemPosition)?.let { Api.channelKey(it) }
                val changed = r.channels.size != all.size || r.channels.map { it.url + it.name + it.group } != all.map { it.url + it.name + it.group }
                if (changed) {
                    all = r.channels; channelsToShow = r.channels
                    groups = computeGroups()
                    if (currentGroup !in groups) currentGroup = ALL
                }
                refreshGroupLabels(); applyFilter()            // os cadeados podem ter mudado
                val idx = selKey?.let { k -> adapter.items.indexOfFirst { Api.channelKey(it) == k } } ?: -1
                if (idx >= 0) channelList.setSelection(idx)
                Presence.ping()
            } catch (e: Sync.AccountExpiredException) {
                Expired.pending = true                       // o ecrã aparece nos perfis
                Store.clearChannels(this@MainActivity, pid, u)
                Tabs.goProfiles(this@MainActivity)
            } catch (e: Sync.AuthException) {
                Toast.makeText(this@MainActivity, e.message, Toast.LENGTH_LONG).show()
                Store.clearChannels(this@MainActivity, pid, u)
                Tabs.goProfiles(this@MainActivity)
            } catch (e: CancellationException) {
            } catch (e: Exception) {
                status.text = "${adapter.items.size} canais · sem ligação ao servidor (a mostrar a última lista)"
            }
        }
    }

    private fun guarded(items: List<Channel>, pos: Int) {
        if (Parental.channelLocked(items[pos])) Parental.ask(this) { openGuide(items, pos) } else openGuide(items, pos)
    }

    private fun openGuide(items: List<Channel>, pos: Int) {
        val ch = items[pos]
        if (ch.streamId == null) { Toast.makeText(this, "Este canal não tem guia", Toast.LENGTH_SHORT).show(); return }
        playlist = items
        EpgActivity.channel = ch
        EpgActivity.channelIndex = pos
        startActivity(Intent(this, EpgActivity::class.java))
    }

    private fun lastPrefs() = getSharedPreferences("last", MODE_PRIVATE)

    override fun onResume() {
        super.onResume()
        if (!::adapter.isInitialized) return
        Updater.offerIfAvailable(this)      // avisa se houver versão nova da app
        Presence.set("Lista de canais")
        Announce.showNew(this)                 // mensagens do painel
        Presence.report()                      // código de assistência
        getSharedPreferences("assist", MODE_PRIVATE).let { sp ->
            val day = System.currentTimeMillis() / 86_400_000
            if (sp.getLong("speedDay", 0) != day) { sp.edit().putLong("speedDay", day).apply(); Assist.speedTest(silent = true) }
        }
        refreshGroupLabels(); applyFilter()
        // cursor no último canal visto
        val key = lastPrefs().getString("ch_${Session.providerId}", null)
        val idx = if (key != null) adapter.items.indexOfFirst { Api.channelKey(it) == key && !Parental.isAdultContent(it) } else -1
        channelList.post {
            channelList.requestFocus()
            channelList.setSelection(if (idx >= 0) idx else 0)
        }
        groupList.setSelection(groups.indexOf(currentGroup).coerceAtLeast(0))
    }

    private fun favKeys() = Favs.all(this, "live")

    private fun computeGroups(): List<String> =
        listOf(ALL) + (if (favKeys().isNotEmpty()) listOf(Favs.GROUP) else emptyList()) + all.map { it.group }.distinct()

    /** Liga/desliga favorito e atualiza a lista. */
    private fun toggleFav(ch: Channel) {
        val on = Favs.toggle(this, "live", Api.channelKey(ch))
        Toast.makeText(this, if (on) "⭐ ${ch.name} adicionado aos favoritos" else "${ch.name} removido dos favoritos", Toast.LENGTH_SHORT).show()
        val pos = channelList.selectedItemPosition
        groups = computeGroups()
        if (currentGroup !in groups) currentGroup = ALL
        refreshGroupLabels(); applyFilter()
        if (pos >= 0) channelList.setSelection(pos.coerceAtMost(adapter.count - 1))
    }

    /** Menu do canal (manter OK carregado): favorito ou guia. */
    private fun channelMenu(items: List<Channel>, pos: Int) {
        val ch = items[pos]
        val fav = Favs.has(this, "live", Api.channelKey(ch))
        android.app.AlertDialog.Builder(this).setTitle(ch.name)
            .setItems(arrayOf(if (fav) "☆  Remover dos favoritos" else "⭐  Adicionar aos favoritos", "📅  Ver guia do canal")) { _, w ->
                if (w == 0) toggleFav(ch) else guarded(items, pos)
            }.show()
    }

    private fun refreshGroupLabels() {
        val counts = all.groupingBy { it.group }.eachCount()
        val visibleAll = all.count { !it.custom && !Parental.locked("live", it.group) }
        val favs = favKeys()
        val favCount = all.count { !it.custom && Api.channelKey(it) in favs && !Parental.locked("live", it.group) }
        val labels = groups.map { g ->
            when (g) {
                ALL -> "$ALL ($visibleAll)"
                Favs.GROUP -> "${Favs.GROUP} ($favCount)"
                else -> "${Parental.label("live", g)} (${counts[g] ?: 0})"
            }
        }
        groupAdapter.labels = labels
        groupList.setItemChecked(groups.indexOf(currentGroup).coerceAtLeast(0), true)
    }

    private fun applyFilter() {
        val q = searchInput.text.toString().trim()
        val favs = if (currentGroup == Favs.GROUP) favKeys() else emptySet()
        val filtered = all.filter {
            (if (it.custom) it.group == currentGroup
             else currentGroup == ALL || it.group == currentGroup || (currentGroup == Favs.GROUP && Api.channelKey(it) in favs)) &&
                !Parental.locked("live", it.group) &&
                (q.isEmpty() || it.name.contains(q, ignoreCase = true))
        }
        favCache = favKeys()
        adapter.items = filtered
        adapter.notifyDataSetChanged()
        status.text = "${filtered.size} canais" + if (currentGroup != ALL) " · $currentGroup" else ""
    }

    // ---------- Lista com logótipos ----------
    private val logoCache = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    inner class ChannelAdapter : BaseAdapter() {
        var items: List<Channel> = emptyList()
        override fun getCount() = items.size
        override fun getItem(p: Int) = items[p]
        override fun getItemId(p: Int) = p.toLong()
        override fun getView(p: Int, convert: View?, parent: ViewGroup): View {
            val v = convert ?: layoutInflater.inflate(R.layout.item_channel, parent, false)
            val ch = items[p]
            v.findViewById<TextView>(R.id.num).text = "${p + 1}"
            v.findViewById<TextView>(R.id.name).text =
                if (!Parental.unlocked && Parental.channelHasOwnLock(ch)) "🔒 ${ch.name}" else ch.name
            val isFav = Api.channelKey(ch) in favCache
            val favBtn = v.findViewById<TextView>(R.id.favBtn)
            favBtn.text = if (isFav) "★" else "☆"
            favBtn.setOnClickListener { toggleFav(ch) }
            v.findViewById<View>(R.id.rec).visibility = if (ch.archive) View.VISIBLE else View.GONE
            val guide = v.findViewById<View>(R.id.guideBtn)
            guide.visibility = View.GONE        // guia: botão 📅 GUIA TV em cima, ➡ no comando ou manter carregado
            guide.setOnClickListener { guarded(items, p) }
            val img = v.findViewById<ImageView>(R.id.logo)
            img.tag = ch.logo
            img.setImageBitmap(ch.logo?.let { logoCache.get(it) })
            val logo = ch.logo
            if (logo != null && logoCache.get(logo) == null) lifecycleScope.launch {
                val bmp = withContext(Dispatchers.IO) {
                    try {
                        val c = URL(logo).openConnection().apply { connectTimeout = 8000; readTimeout = 8000 }
                        c.getInputStream().use { BitmapFactory.decodeStream(it) }
                            ?.let { Bitmap.createScaledBitmap(it, 88, (88f * it.height / it.width).toInt().coerceAtLeast(1), true) }
                    } catch (e: Exception) { null }
                }
                if (bmp != null) { logoCache.put(logo, bmp); if (img.tag == logo) img.setImageBitmap(bmp) }
            }
            return v
        }
    }

    // ---------- Números do comando: escrever o número do canal na lista ----------
    private var numBuf = ""
    private val numRun = Runnable {
        val n = numBuf.toIntOrNull() ?: 0; numBuf = ""
        if (n in 1..adapter.count) { channelList.requestFocus(); channelList.setSelection(n - 1) }
        else Toast.makeText(this, "Não existe o canal $n nesta lista", Toast.LENGTH_SHORT).show()
    }

    override fun dispatchKeyEvent(e: android.view.KeyEvent): Boolean {
        val code = e.keyCode
        val digit = when (code) {
            in android.view.KeyEvent.KEYCODE_0..android.view.KeyEvent.KEYCODE_9 -> code - android.view.KeyEvent.KEYCODE_0
            in android.view.KeyEvent.KEYCODE_NUMPAD_0..android.view.KeyEvent.KEYCODE_NUMPAD_9 -> code - android.view.KeyEvent.KEYCODE_NUMPAD_0
            else -> -1
        }
        if (digit >= 0 && currentFocus !is EditText && ::adapter.isInitialized) {
            if (e.action == android.view.KeyEvent.ACTION_DOWN && e.repeatCount == 0 && numBuf.length < 4) {
                numBuf += digit
                Toast.makeText(this, "Canal $numBuf…", Toast.LENGTH_SHORT).show()
                channelList.removeCallbacks(numRun); channelList.postDelayed(numRun, 1200)
            }
            return true
        }
        return super.dispatchKeyEvent(e)
    }
}
