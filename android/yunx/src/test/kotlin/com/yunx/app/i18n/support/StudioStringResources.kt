/*
 * YunX (云析) - A network drive share-link parser and downloader for Android.
 * Copyright (C) 2026 CYQawa and contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */

package com.yunx.app.i18n.support

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertTrue
import org.w3c.dom.Element

/** Reads string resources from the module under test, before Android merges locales. */
internal object StudioStringResources {
    private val formatter = Regex("""%(?:(\d+)\$)?([-#+ 0,(<]*)\d*(?:\.\d+)?([tT][a-zA-Z]|[a-zA-Z%])""")

    fun assertParity(moduleResources: File, vararg locales: String) {
        val defaults = read(File(moduleResources, "values"))
        val problems = locales.flatMap { locale ->
            compare(locale, defaults, read(File(moduleResources, locale)))
        }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    fun compare(locale: String, defaults: Map<String, String>, translations: Map<String, String>): List<String> =
        buildList {
            val missing = defaults.keys - translations.keys
            val extra = translations.keys - defaults.keys
            if (missing.isNotEmpty()) add("$locale missing: ${missing.sorted().joinToString()}")
            if (extra.isNotEmpty()) add("$locale unexpected: ${extra.sorted().joinToString()}")
            for (key in (defaults.keys intersect translations.keys).sorted()) {
                val expected = placeholders(defaults.getValue(key))
                val actual = placeholders(translations.getValue(key))
                if (expected != actual) add("$locale $key placeholders: expected $expected, found $actual")
            }
        }

    private fun read(directory: File): Map<String, String> {
        val files = directory.listFiles { file -> file.isFile && file.extension == "xml" }
        check(!files.isNullOrEmpty()) { "No resource XML files in ${directory.absolutePath}" }
        val parser = DocumentBuilderFactory.newInstance().apply {
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        }.newDocumentBuilder()
        return buildMap {
            for (file in files.sortedBy { it.name }) {
                val resources = parser.parse(file).documentElement.childNodes
                for (i in 0 until resources.length) {
                    val element = resources.item(i) as? Element ?: continue
                    val key = element.getAttribute("name")
                    if (element.tagName != "string" || !key.startsWith("studio_") ||
                        element.getAttribute("translatable") == "false") continue
                    check(put(key, element.textContent) == null) { "Duplicate $key in ${file.path}" }
                }
            }
        }
    }

    private fun placeholders(text: String): Map<String, Int> {
        var nextImplicitIndex = 1
        var lastIndex = 0
        return formatter.findAll(text).mapNotNull { match ->
            val (_, explicit, flags, conversion) = match.groupValues
            if (conversion == "%" || conversion == "n") return@mapNotNull null
            lastIndex = when {
                '<' in flags -> lastIndex
                explicit.isNotEmpty() -> explicit.toInt()
                else -> nextImplicitIndex++
            }
            "%$lastIndex\$$conversion"
        }.groupingBy { it }.eachCount().toSortedMap()
    }
}
