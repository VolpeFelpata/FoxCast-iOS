package com.foxcast.app

import android.app.Activity
import android.app.AlertDialog
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSession.PromptDelegate.ChoicePrompt
import org.mozilla.geckoview.GeckoSession.PromptDelegate.PromptResponse

/** Mostra le tendine <select> delle pagine web come menu nativi Android. */
class SelectPrompt(private val activity: Activity) : GeckoSession.PromptDelegate {

    override fun onChoicePrompt(session: GeckoSession, prompt: ChoicePrompt): GeckoResult<PromptResponse> {
        val result = GeckoResult<PromptResponse>()
        var answered = false
        fun answer(response: () -> PromptResponse) {
            if (!answered) {
                answered = true
                result.complete(response())
            }
        }

        // Gli <optgroup> diventano righe non selezionabili seguite dalle loro voci
        val choices = prompt.choices.flatMap { c ->
            val items = c.items
            if (items == null) listOf(c) else listOf(c) + items
        }.filter { !it.separator }
        val labels = choices.map { if (it.items != null) "— ${it.label} —" else it.label }.toTypedArray()
        fun selectable(i: Int) = choices[i].items == null && !choices[i].disabled

        val builder = AlertDialog.Builder(activity)
        prompt.title?.takeIf { it.isNotBlank() }?.let { builder.setTitle(it) }

        if (prompt.type == ChoicePrompt.Type.MULTIPLE) {
            val checked = BooleanArray(choices.size) { choices[it].selected }
            builder.setMultiChoiceItems(labels, checked) { _, i, on -> checked[i] = on && selectable(i) }
            builder.setPositiveButton("OK") { _, _ ->
                val ids = choices.indices.filter { checked[it] }.map { choices[it].id }.toTypedArray()
                answer { prompt.confirm(ids) }
            }
            builder.setNegativeButton("Annulla", null)
        } else {
            builder.setSingleChoiceItems(labels, choices.indexOfFirst { it.selected }) { dialog, i ->
                if (selectable(i)) {
                    answer { prompt.confirm(choices[i].id) }
                    dialog.dismiss()
                }
            }
        }
        builder.setOnDismissListener { answer { prompt.dismiss() } }
        builder.show()
        return result
    }
}
