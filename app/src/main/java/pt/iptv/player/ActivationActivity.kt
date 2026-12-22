package pt.iptv.player

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Ecrã de ativação por código (app para telemóvel/box). */
class ActivationActivity : AppCompatActivity() {

    private val dens get() = resources.displayMetrics.density
    private fun dp(v: Int) = (v * dens).toInt()
    private lateinit var codeField: EditText
    private lateinit var status: TextView
    private lateinit var btn: Button
    private lateinit var root: LinearLayout

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        buildUi()
        if (Activation.isActivated(this)) {
            // já ativado: confirmar no painel e entrar
            status.text = "A ligar…"
            setBusy(true)
            recheckAndEnter(Activation.savedCode(this)!!)
        }
    }

    private fun buildUi() {
        val scroll = ScrollView(this).apply { setBackgroundResource(R.drawable.bg_gradient); isFillViewport = true }
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(28), dp(48), dp(28), dp(28))
        }
        scroll.addView(root); setContentView(scroll)

        root.addView(TextView(this).apply {
            text = "eco_player"; setTextColor(0xFF3DDC97.toInt()); textSize = 30f
            setTypeface(typeface, android.graphics.Typeface.BOLD); gravity = Gravity.CENTER
        })
        root.addView(TextView(this).apply {
            text = "Introduza o código de ativação"
            setTextColor(0xFFEAFFF4.toInt()); textSize = 17f; gravity = Gravity.CENTER
            setPadding(0, dp(26), 0, dp(14))
        })
        codeField = EditText(this).apply {
            hint = "Código"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
            textSize = 24f; gravity = Gravity.CENTER; letterSpacing = 0.2f
            setTextColor(0xFFEAFFF4.toInt())
            imeOptions = EditorInfo.IME_ACTION_DONE
            setOnEditorActionListener { _, _, _ -> activate(); true }
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
        }
        root.addView(codeField)
        btn = Button(this).apply {
            text = "ATIVAR"; setBackgroundResource(R.drawable.button_bg); setTextColor(0xFF08150F.toInt())
            setTypeface(typeface, android.graphics.Typeface.BOLD); textSize = 17f; stateListAnimator = null
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(52)).apply { topMargin = dp(16) }
            setOnClickListener { activate() }
        }
        root.addView(btn)
        status = TextView(this).apply {
            setTextColor(0xFFFFB4B4.toInt()); textSize = 14f; gravity = Gravity.CENTER
            setPadding(0, dp(16), 0, 0)
        }
        root.addView(status)
        root.addView(TextView(this).apply {
            text = "Peça o código ao seu fornecedor."
            setTextColor(0xFF9FB3AA.toInt()); textSize = 13f; gravity = Gravity.CENTER
            setPadding(0, dp(24), 0, 0)
        })
    }

    private fun setBusy(b: Boolean) { btn.isEnabled = !b; codeField.isEnabled = !b }

    private fun activate() {
        val code = codeField.text.toString().trim().uppercase()
        if (code.isEmpty()) { status.setTextColor(0xFFFFB4B4.toInt()); status.text = "Escreva o código."; return }
        setBusy(true); status.setTextColor(0xFF9FB3AA.toInt()); status.text = "A ativar…"
        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) { Api.claimActivation(code, Presence.deviceId(), model()) }
            when (res) {
                is Api.ActResult.Ok -> {
                    Activation.setCode(this@ActivationActivity, code)
                    Activation.applyLines(this@ActivationActivity, res.lines)
                    goMain(res.lines.size == 1)
                }
                is Api.ActResult.Err -> { setBusy(false); showError(res.code) }
            }
        }
    }

    /** Já estava ativado: reconfirma no painel (apanha bloqueio/alteração de linhas) e entra. */
    private fun recheckAndEnter(code: String) {
        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) { Api.claimActivation(code, Presence.deviceId(), model()) }
            when (res) {
                is Api.ActResult.Ok -> {
                    Activation.applyLines(this@ActivationActivity, res.lines)
                    goMain(res.lines.size == 1)
                }
                is Api.ActResult.Err -> {
                    if (res.code == "net") { goMain(Profiles.all(this@ActivationActivity).size == 1) }  // offline: entra na mesma
                    else {
                        Activation.setCode(this@ActivationActivity, null)
                        Profiles.save(this@ActivationActivity, emptyList())
                        setBusy(false); showError(res.code)
                    }
                }
            }
        }
    }

    private fun showError(code: String) {
        status.setTextColor(0xFFFFB4B4.toInt())
        status.text = when (code) {
            "invalid" -> "Código inválido."
            "blocked" -> "Este código está bloqueado. Contacte o fornecedor."
            "limit"   -> "Limite de aparelhos atingido para este código."
            else      -> "Sem ligação. Tente outra vez."
        }
    }

    private fun goMain(auto: Boolean) {
        startActivity(Intent(this, LoginActivity::class.java).putExtra("forceAuto", auto))
        finish()
    }

    private fun model() = (Build.MANUFACTURER + " " + Build.MODEL).trim()
}
