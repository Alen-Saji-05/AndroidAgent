package com.group17.agent

import android.app.Activity
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** API keys, models, and the PC-harness switch. */
class SettingsActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val s = Settings(this)
        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad * 2, pad, pad)
        }
        root.addView(TextView(this).apply { text = "Settings"; textSize = 26f; typeface = Typeface.DEFAULT_BOLD })

        fun field(label: String, value: String, secret: Boolean): EditText {
            root.addView(TextView(this).apply { text = label; setPadding(0, pad, 0, 0) })
            return EditText(this).apply {
                setText(value)
                inputType = if (secret) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                            else InputType.TYPE_CLASS_TEXT
                root.addView(this, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }
        }
        val gemini = field("Gemini API key (planner)", s.geminiKey, true)
        val groq = field("Groq API key (grounder + verifier)", s.groqKey, true)
        val geminiModel = field("Gemini model", s.geminiModel, false)
        val groqModel = field("Groq model", s.groqModel, false)
        val llmVerifier = CheckBox(this).apply {
            text = "Model-based verifier (off = rules only, fewer calls)"; isChecked = s.llmVerifier
            root.addView(this)
        }
        val pc = CheckBox(this).apply {
            text = "PC mode: send commands to the PC agent (dev harness)"; isChecked = s.pcMode
            root.addView(this)
        }
        root.addView(TextView(this).apply {
            text = "Keys are stored only in this app's private storage. Screen text from the " +
                "app being controlled is sent to these model providers to decide each step."
            setPadding(0, pad, 0, pad)
        })
        root.addView(Button(this).apply {
            text = "Save"
            setOnClickListener {
                s.geminiKey = gemini.text.toString(); s.groqKey = groq.text.toString()
                s.geminiModel = geminiModel.text.toString(); s.groqModel = groqModel.text.toString()
                s.llmVerifier = llmVerifier.isChecked; s.pcMode = pc.isChecked
                finish()
            }
        })
        setContentView(ScrollView(this).apply { addView(root) })
    }
}
