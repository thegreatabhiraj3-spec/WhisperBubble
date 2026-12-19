package com.whisperbubble.app

import android.app.AlertDialog
import android.os.Bundle
import android.view.LayoutInflater
import android.widget.CompoundButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import java.text.DateFormat
import java.text.NumberFormat
import java.util.Date

/** Word counts (today / last 7 days / all time) and the most recent dictations. */
class HistoryActivity : AppCompatActivity() {

    private lateinit var statToday: TextView
    private lateinit var statWeek: TextView
    private lateinit var statTotal: TextView
    private lateinit var emptyText: TextView
    private lateinit var entriesContainer: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_history)

        statToday = findViewById(R.id.statToday)
        statWeek = findViewById(R.id.statWeek)
        statTotal = findViewById(R.id.statTotal)
        emptyText = findViewById(R.id.emptyText)
        entriesContainer = findViewById(R.id.entriesContainer)

        val saveSwitch = findViewById<CompoundButton>(R.id.switchSave)
        saveSwitch.isChecked = Prefs.historyEnabled(this)
        saveSwitch.setOnCheckedChangeListener { _, checked ->
            Prefs.setHistoryEnabled(this, checked)
        }

        findViewById<MaterialButton>(R.id.btnClear).setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Clear saved text?")
                .setMessage("This deletes your saved dictations from this phone. Word counts are kept.")
                .setPositiveButton("Clear") { _, _ ->
                    History.clearEntries(this)
                    refresh()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        val numbers = NumberFormat.getIntegerInstance()
        statToday.text = numbers.format(History.wordsToday(this))
        statWeek.text = numbers.format(History.wordsLast7Days(this))
        statTotal.text = numbers.format(History.wordsAllTime(this))

        val entries = History.entries(this)
        entriesContainer.removeAllViews()
        emptyText.text = if (Prefs.historyEnabled(this)) {
            "Nothing saved yet. Tap an entry later to copy it."
        } else {
            "Saving is turned off. Switch it on to keep your recent dictations."
        }
        emptyText.visibility = if (entries.isEmpty()) android.view.View.VISIBLE else android.view.View.GONE

        val inflater = LayoutInflater.from(this)
        val timeFormat = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
        for (entry in entries) {
            val row = inflater.inflate(R.layout.item_history, entriesContainer, false)
            row.findViewById<TextView>(R.id.itemText).text = entry.text
            row.findViewById<TextView>(R.id.itemTime).text = timeFormat.format(Date(entry.time))
            row.setOnClickListener {
                copyToClipboard(this, entry.text)
                Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
            }
            entriesContainer.addView(row)
        }
    }
}
