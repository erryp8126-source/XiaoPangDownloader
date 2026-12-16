/*
 * YunX (云析) - A network drive share-link parser and high-speed downloader for Android.
 * Copyright (C) 2026 CYQawa
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.yunx.app.util

import java.io.File
import java.security.MessageDigest
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Test

class IntegrityResourcesTest {
    @Test
    fun allOriginalIntegrityValuesAndNoticeTextArePreserved() {
        val main = File("src/main")
        val xml = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(main.resolve("res/values/yunx_integrity.xml"))
        val entries = xml.getElementsByTagName("string")
        val values = (0 until entries.length).associate { index ->
            val node = entries.item(index)
            assertEquals("false", node.attributes.getNamedItem("translatable").nodeValue)
            node.attributes.getNamedItem("name").nodeValue to node.textContent
        }
        val source = main.resolve("kotlin/com/yunx/app/util/TextCipher.kt").readText()
        val accessors = Regex("""val\s+(\w+)\s+get\(\)\s*=\s*resources\.getString\(R\.string\.(\w+)\)""")
            .findAll(source).associate { it.groupValues[1] to it.groupValues[2] }
        assertEquals(37, accessors.size)
        assertEquals(values.keys, accessors.values.toSet())
        val snapshot = accessors.toSortedMap().entries.joinToString("\n") { (key, id) ->
            "$key=${values.getValue(id)}"
        }
        // SHA-256 of sorted getter=value pairs from the original 1.9.1.29 source.
        val hash = MessageDigest.getInstance("SHA-256").digest(snapshot.toByteArray())
        assertEquals("c7be32da12bb24a1fd311977c53993dc74e701242ece4dee2b291427d6207146",
            hash.joinToString("") { "%02x".format(it) })
    }
}
