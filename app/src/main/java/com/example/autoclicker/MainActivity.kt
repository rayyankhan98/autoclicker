package com.example.autoclicker

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val prefs = getSharedPreferences("settings", MODE_PRIVATE)

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 96, 48, 48)
        }

        val info = TextView(this).apply {
            text = "1. Turn on the service in Accessibility settings\n" +
                    "2. Paste your Gemini API key and type a command below\n" +
                    "3. Press 'Save', then 'Run command'\n" +
                    "Stop any time with the floating AI STOP button."
        }

        val settingsButton = Button(this).apply {
            text = "Open Accessibility settings"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }

        // ----- AI agent settings -----

        val aiTitle = TextView(this).apply {
            text = "\nAI command"
            textSize = 18f
        }

        val apiKeyInput = EditText(this).apply {
            hint = "Your Gemini API key"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(prefs.getString("api_key", ""))
        }

        val modelInput = EditText(this).apply {
            hint = "Model name (leave empty for ${AiHelper.DEFAULT_MODEL})"
            setText(prefs.getString("model", ""))
        }

        val taskInput = EditText(this).apply {
            hint = "Command, e.g. Open YouTube and search for lo-fi music"
            minLines = 2
            setText(prefs.getString("task", ""))
        }

        fun saveSettings() {
            prefs.edit()
                .putString("api_key", apiKeyInput.text.toString().trim())
                .putString("model", modelInput.text.toString().trim())
                .putString("task", taskInput.text.toString().trim())
                .apply()
        }

        val saveButton = Button(this).apply {
            text = "Save"
            setOnClickListener {
                saveSettings()
                Toast.makeText(context, "Saved", Toast.LENGTH_SHORT).show()
            }
        }

        val runButton = Button(this).apply {
            text = "Run command"
            setOnClickListener {
                saveSettings()
                val service = ClickService.instance
                if (service == null) {
                    Toast.makeText(context, "Turn on the service first", Toast.LENGTH_SHORT).show()
                } else {
                    service.runTask()
                }
            }
        }

        // ----- manual clicker (red circle) -----

        val manualTitle = TextView(this).apply {
            text = "\nManual clicker"
            textSize = 18f
        }

        val showButton = Button(this).apply {
            text = "Show floating controls"
            setOnClickListener {
                val service = ClickService.instance
                if (service == null) {
                    Toast.makeText(context, "Turn on the service first", Toast.LENGTH_SHORT).show()
                } else {
                    service.showOverlay()
                }
            }
        }

        val hideButton = Button(this).apply {
            text = "Hide floating controls"
            setOnClickListener { ClickService.instance?.hideOverlay() }
        }

        val speedInput = EditText(this).apply {
            hint = "Delay between taps in milliseconds (1000 = 1 second)"
            inputType = InputType.TYPE_CLASS_NUMBER
            setText("1000")
        }

        val speedButton = Button(this).apply {
            text = "Set speed"
            setOnClickListener {
                val ms = speedInput.text.toString().toLongOrNull()
                val service = ClickService.instance
                if (service == null) {
                    Toast.makeText(context, "Turn on the service first", Toast.LENGTH_SHORT).show()
                } else if (ms == null || ms < 100) {
                    Toast.makeText(context, "Enter 100 or more", Toast.LENGTH_SHORT).show()
                } else {
                    service.intervalMs = ms
                    Toast.makeText(context, "Tapping every $ms ms", Toast.LENGTH_SHORT).show()
                }
            }
        }

        layout.addView(info)
        layout.addView(settingsButton)
        layout.addView(aiTitle)
        layout.addView(apiKeyInput)
        layout.addView(modelInput)
        layout.addView(taskInput)
        layout.addView(saveButton)
        layout.addView(runButton)
        layout.addView(manualTitle)
        layout.addView(showButton)
        layout.addView(hideButton)
        layout.addView(speedInput)
        layout.addView(speedButton)

        setContentView(ScrollView(this).apply { addView(layout) })
    }
}