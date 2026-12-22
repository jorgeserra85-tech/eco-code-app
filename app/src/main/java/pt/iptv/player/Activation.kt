package pt.iptv.player

import android.content.Context

/** Guarda o código de ativação deste aparelho. */
object Activation {
    private fun prefs(c: Context) = c.getSharedPreferences("activation", Context.MODE_PRIVATE)
    fun savedCode(c: Context): String? = prefs(c).getString("code", null)
    fun setCode(c: Context, code: String?) {
        prefs(c).edit().apply { if (code.isNullOrBlank()) remove("code") else putString("code", code) }.apply()
    }
    /** true se este aparelho já foi ativado (tem código e perfis). */
    fun isActivated(c: Context) = savedCode(c) != null && Profiles.all(c).isNotEmpty()

    /** Guarda as linhas recebidas como perfis (substitui as anteriores). */
    fun applyLines(c: Context, lines: List<Api.ActLine>) {
        val profs = lines.map { Profile(it.name, it.pid, it.name, it.user, it.pass) }
        Profiles.save(c, profs)
    }
}
