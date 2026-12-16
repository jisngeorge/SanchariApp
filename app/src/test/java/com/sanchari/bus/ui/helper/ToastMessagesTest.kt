package com.sanchari.bus.ui.helper

import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertTrue
import org.junit.Test

class ToastMessagesTest {
    private val main = listOf(File(File("src"), "main"), File(File(File("app"), "src"), "main"))
        .first { File(it, "java").isDirectory }
    private val resources = buildMap {
        File(File(main, "res"), "values").listFiles()!!.filter { it.extension == "xml" }.forEach { file ->
            val strings = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(file).getElementsByTagName("string")
            for (index in 0 until strings.length) {
                val node = strings.item(index)
                put(node.attributes.getNamedItem("name").nodeValue, node.textContent)
            }
        }
    }
    private val resourceReference = Regex("""R\.string\.(\w+)""")
    private val literal = Regex(""""([^"\\]*(?:\\.[^"\\]*)*)"""")
    private val toastCall = Regex("""Toast\.makeText\((.*?)\)\.show\(\)""", RegexOption.DOT_MATCHES_ALL)

    @Test
    fun everyToastUsesShortTextWithoutUnboundedNames() {
        var reviewed = 0
        File(main, "java").walkTopDown().filter { it.extension == "kt" }.forEach { file ->
            val source = file.readText()
            toastCall.findAll(source).forEach { call ->
                val body = call.groupValues[1]
                if (resourceReference.containsMatchIn(body) || literal.containsMatchIn(body)) {
                    checkText(body, file.name)
                } else {
                    val expected = when (file.name) {
                        "ApkDownloadManager.kt" -> "activity, text, Toast.LENGTH_LONG"
                        "AppUpdateManager.kt" -> "activity, message, Toast.LENGTH_SHORT"
                        "ConfirmationActivity.kt" -> "this, msg, Toast.LENGTH_LONG"
                        else -> error("Review indirect toast text in ${file.name}: $body")
                    }
                    assertTrue("Review indirect toast text in ${file.name}", body.trim() == expected)
                }
                reviewed++
            }
            if (file.name == "ApkDownloadManager.kt") {
                Regex("""message\((R\.string\.\w+)\)""").findAll(source).forEach {
                    checkText(it.groupValues[1], file.name)
                }
            }
            if (file.name == "AppUpdateManager.kt") {
                val message = Regex("""val message = when \(scope\) \{(.*?)\n\s*}""",
                    RegexOption.DOT_MATCHES_ALL).find(source)
                checkText(requireNotNull(message).groupValues[1], file.name)
            }
            if (file.name == "ConfirmationActivity.kt") {
                Regex("""showErrorDialog\(("[^"]*")\)""").findAll(source).forEach {
                    checkText(it.groupValues[1], file.name)
                }
            }
        }
        assertTrue("The audit must cover all app toast calls", reviewed >= 80)
    }

    private fun checkText(source: String, location: String) {
        resourceReference.findAll(source).forEach {
            val name = it.groupValues[1]
            val value = requireNotNull(resources[name]) { "Missing resource: $name" }
            assertTrue("$name must not include unbounded text",
                !Regex("""%(?:\d+\${'$'})?s""").containsMatchIn(value))
            val formatted = if ('%' in value) String.format(Locale.ROOT, value, Int.MAX_VALUE) else value
            checkLength(formatted, "$location: $name")
        }
        literal.findAll(source).forEach { checkLength(it.groupValues[1], location) }
    }

    private fun checkLength(text: String, location: String) {
        assertTrue("$location (${text.length} characters): $text", text.length <= 48)
        assertTrue("Toast must be a single line: $location", '\n' !in text && "\\n" !in text)
    }
}
