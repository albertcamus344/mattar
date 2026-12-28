package com.mattar.app.model

enum class PageTemplate(val key: String, val label: String) {
    BLANK("blank", "Blank"),
    LINED("lined", "Lined"),
    GRID("grid", "Grid"),
    CORNELL("cornell", "Cornell"),
    DOTTED("dotted", "Dotted"),
    CHECKLIST("checklist", "Checklist"),
    ;

    companion object {
        fun fromKey(key: String?): PageTemplate =
            entries.firstOrNull { it.key.equals(key, ignoreCase = true) } ?: BLANK
    }
}
