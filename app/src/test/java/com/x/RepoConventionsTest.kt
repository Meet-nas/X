package com.x

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 仓库结构约定：能由源码或构建脚本验证的规则不依赖说明文字。 */
class RepoConventionsTest {

    /** 总开关关闭只置灰子开关，不改写子开关自身的功能描述。 */
    @Test
    fun subSwitchSummariesStayIndependentOfMasterToggle() {
        val hits = File(root(), "app/src/main/java/com/x/ui").walkTopDown()
                .filter { it.isFile && it.extension == "kt" }
                .filter { it.readText().contains("先打开上方") }
                .map { it.name }
                .toList()
        assertEquals("子开关文案不应随总开关改写: $hits", emptyList<String>(), hits)
    }

    /** 功能详情页保存方式：页面直接含文本输入框的用保存底栏统一提交，纯开关/下拉/弹窗选择的即时生效。 */
    @Test
    fun featureDetailScreensMatchSavePolicy() {
        val uiDir = File(root(), "app/src/main/java/com/x/ui")
        val files = listOf(
                "XSettingsScreensChat.kt", "XSettingsScreensMoments.kt",
                "XSettingsScreensOther.kt", "RealNameTailScreen.kt"
        )
        val missingSave = mutableListOf<String>()
        val straySave = mutableListOf<String>()
        for (name in files) {
            for (chunk in File(uiDir, name).readText().split(Regex("\n(?=@Composable\n)"))) {
                val funName = Regex("fun (\\w+)\\(").find(chunk)?.groupValues?.get(1) ?: continue
                val hasInput = chunk.contains("XTextFieldRow(") || chunk.contains("XVariableTextFieldRow(")
                val hasSave = chunk.contains("FeatureSettingsPage(")
                if (hasInput && !hasSave) missingSave.add("$name:$funName")
                if (!hasInput && hasSave) straySave.add("$name:$funName")
            }
        }
        assertEquals("带输入框的详情页应保留保存底栏: $missingSave", emptyList<String>(), missingSave)
        assertEquals("无页面内输入框的详情页应即时生效: $straySave", emptyList<String>(), straySave)
        assertFalse(File(uiDir, "AiScreens.kt").readText().contains("XBottomBar"))
        assertTrue(File(uiDir, "GroupActivityScreen.kt").readText().contains("XBottomBar(\"保存设置\""))
        assertTrue(File(uiDir, "XSettingsScreensPayment.kt").readText().contains("XBottomBar(\"保存设置\""))
    }

    @Test
    fun mainSourcesAreKotlinOnly() {
        val javaFiles = File(root(), "app/src/main").walkTopDown()
                .filter { it.isFile && it.extension == "java" }
                .map { it.relativeTo(root()).invariantSeparatorsPath }
                .toList()
        assertTrue("主源码只写 Kotlin: $javaFiles", javaFiles.isEmpty())
    }

    @Test
    fun uiStackHasNoMaterial3OrXmlLayouts() {
        val material3 = File(root(), "app/src/main").walkTopDown()
                .filter { it.isFile && it.extension == "kt" }
                .filter { it.readText().contains("androidx.compose.material3") }
                .map { it.relativeTo(root()).invariantSeparatorsPath }
                .toList()
        assertTrue("不引 Material3: $material3", material3.isEmpty())

        val build = File(root(), "app/build.gradle.kts").readText()
        assertFalse("不引 Material3 依赖", build.contains("material3"))
        assertFalse("不写 XML 布局", File(root(), "app/src/main/res/layout").exists())
    }

    @Test
    fun xposedEntriesAreHandWritten() {
        val entries = File(root(), "app/src/main/resources/META-INF/xposed")
        for (name in listOf("java_init.list", "module.prop", "scope.list")) {
            val file = File(entries, name)
            assertTrue("缺少 $name", file.isFile)
            assertTrue("$name 为空", file.readText().isNotBlank())
        }
    }

    @Test
    fun buildScriptsDoNotUseKsp() {
        val scripts = listOf("build.gradle.kts", "settings.gradle.kts", "app/build.gradle.kts")
                .map { File(root(), it) }
        val ksp = Regex("\\bksp\\b", RegexOption.IGNORE_CASE)
        for (script in scripts) {
            assertFalse("${script.name} 用了 KSP", ksp.containsMatchIn(script.readText()))
        }
    }

    @Test
    fun changelogsTrackCurrentVersion() {
        val buildVersion = version(
                "app/build.gradle.kts",
                Regex("val\\s+moduleVersionName\\s*=\\s*\"([^\"]+)\"")
        )
        val uiVersion = version(
                "app/src/main/java/com/x/ui/Changelog.kt",
                Regex("ChangelogEntry\\(\\s*version\\s*=\\s*\"([^\"]+)\"")
        )
        val siteVersion = version(
                "site/docs/changelog.md",
                Regex("(?m)^##\\s+(\\d+\\.\\d+\\.\\d+)")
        )
        assertEquals("构建版本不等于界面更新日志", buildVersion, uiVersion)
        assertEquals("站点更新日志缺少当前版本", buildVersion, siteVersion)
    }

    /** 更新日志条目说明保持在 30-40 字。 */
    @Test
    fun changelogItemsStayConcise() {
        val items = changelogItems(root())
        assertTrue("没有读到更新日志条目", items.isNotEmpty())
        val invalid = items.filter { (_, summary) -> summary.length !in CHANGELOG_ITEM_MIN..CHANGELOG_ITEM_MAX }
                .map { (title, summary) -> "$title(${summary.length})" }
        assertEquals("更新日志条目字数超出范围: $invalid", emptyList<String>(), invalid)
    }

    /** 站点更新日志与界面更新日志逐条同步。 */
    @Test
    fun siteChangelogMatchesUiChangelog() {
        val expected = changelogItems(root())
        val text = File(root(), "site/docs/changelog.md").readText()
        val actual = Regex("(?m)^-\\s+\\*\\*([^*]+)\\*\\*[： ]?(.*)$").findAll(text)
                .map { it.groupValues[1].trim() to it.groupValues[2].trim() }
                .toList()
        assertEquals("站点更新日志与 Changelog.kt 不同步", expected, actual)
    }

    /** 功能列表摘要保持单行宽度。 */
    @Test
    fun featureSummariesFitOneLine() {
        val summaries = listOf(
                "app/src/main/java/com/x/feature/wechat/WeChatFeatures.kt",
                "app/src/main/java/com/x/feature/qq/QqFeatures.kt"
        ).flatMap { path ->
            Regex("summary\\s*=\\s*\"([^\"]*)\"").findAll(File(root(), path).readText())
                    .map { it.groupValues[1] }
                    .toList()
        }
        assertTrue("没有读到功能摘要", summaries.isNotEmpty())
        val wide = summaries.filter { displayWidth(it) > SUMMARY_WIDTH_LIMIT }
        assertEquals("功能摘要超出一行: $wide", emptyList<String>(), wide)
    }

    /** 详情页开关行副标题保持单行宽度，且不写操作路径长句。 */
    @Test
    fun switchRowSummariesFitSingleLine() {
        val wide = ArrayList<String>()
        val files = File(root(), "app/src/main/java/com/x/ui").walkTopDown()
                .filter { it.isFile && it.extension == "kt" }
                .toList()
        for (file in files) {
            val text = file.readText()
            for (match in SWITCH_CALL.findAll(text)) {
                val block = callBlock(text, match.range.last) ?: continue
                val summary = NAMED_SUMMARY.find(block)?.groupValues?.get(1)
                        ?: positionalSummary(block)
                        ?: continue
                if (displayWidth(summary) > SWITCH_SUMMARY_WIDTH_LIMIT) {
                    wide.add("${file.name}:$summary")
                }
            }
        }
        assertEquals("开关行副标题超出一行: $wide", emptyList<String>(), wide)
    }

    @Test
    fun changelogSummariesFitOneLine() {
        val text = File(root(), "app/src/main/java/com/x/ui/Changelog.kt").readText()
        val summaries = Regex("summary\\s*=\\s*\"([^\"]*)\"").findAll(text)
                .map { it.groupValues[1] }
                .toList()
        assertTrue("没有读到更新日志摘要", summaries.isNotEmpty())
        val wide = summaries.filter { displayWidth(it) > SUMMARY_WIDTH_LIMIT }
        assertEquals("摘要超出一行: $wide", emptyList<String>(), wide)
    }

    /** 从 Changelog.kt 读取全部条目标题与说明。 */
    private fun changelogItems(root: File): List<Pair<String, String>> {
        val text = File(root, "app/src/main/java/com/x/ui/Changelog.kt").readText()
        return Regex("ChangelogItem\\(\"([^\"]+)\",\\s*\"((?:[^\"\\\\]|\\\\.)*)\"\\)").findAll(text)
                .map { match ->
                    val summary = match.groupValues[2]
                            .replace("\\\"", "\"")
                            .replace("\\\\", "\\")
                    match.groupValues[1] to summary
                }
                .toList()
    }

    /** 按全角 1、半角 0.55 计算展示宽度。 */
    private fun displayWidth(text: String): Double = text.sumOf {
        if (it.code < 0x2E80) 0.55 else 1.0
    }

    /** 截取从 openIndex 左括号到配对右括号之间的参数文本。 */
    private fun callBlock(text: String, openIndex: Int): String? {
        var depth = 0
        var i = openIndex
        while (i < text.length) {
            val c = text[i]
            when {
                c == '"' -> {
                    i++
                    while (i < text.length && text[i] != '"') {
                        if (text[i] == '\\') i++
                        i++
                    }
                }
                c == '/' && i + 1 < text.length && text[i + 1] == '/' -> {
                    while (i < text.length && text[i] != '\n') i++
                }
                c == '(' -> depth++
                c == ')' -> {
                    depth--
                    if (depth == 0) return text.substring(openIndex + 1, i)
                }
            }
            i++
        }
        return null
    }

    /** 位置参数形式的第二个参数为纯字符串字面量时取出它。 */
    private fun positionalSummary(block: String): String? {
        val args = topLevelArgs(block)
        if (args.size < 2) return null
        val match = STRING_LITERAL.matchEntire(args[1].trim()) ?: return null
        return match.groupValues[1].replace("\\\"", "\"").replace("\\\\", "\\")
    }

    /** 按顶层逗号拆分参数列表。 */
    private fun topLevelArgs(block: String): List<String> {
        val args = ArrayList<String>()
        val current = StringBuilder()
        var depth = 0
        var i = 0
        while (i < block.length) {
            val c = block[i]
            when {
                c == '"' -> {
                    current.append(c)
                    i++
                    while (i < block.length && block[i] != '"') {
                        if (block[i] == '\\') {
                            current.append(block[i])
                            i++
                        }
                        if (i < block.length) current.append(block[i])
                        i++
                    }
                    if (i < block.length) current.append('"')
                }
                c == '(' || c == '[' || c == '{' -> {
                    depth++
                    current.append(c)
                }
                c == ')' || c == ']' || c == '}' -> {
                    depth--
                    current.append(c)
                }
                c == ',' && depth == 0 -> {
                    args.add(current.toString())
                    current.setLength(0)
                }
                else -> current.append(c)
            }
            i++
        }
        if (current.isNotBlank()) args.add(current.toString())
        return args
    }

    /** 读取首个匹配的版本号。 */
    private fun version(path: String, pattern: Regex): String {
        val file = File(root(), path)
        assertTrue("缺少 $path", file.isFile)
        val value = pattern.find(file.readText())?.groupValues?.get(1)
        assertTrue("$path 里没有版本号", value != null)
        return value!!
    }

    /** 从当前目录向上找到仓库根目录。 */
    private fun root(): File {
        var dir: File? = File(".").absoluteFile
        while (dir != null && !File(dir, "settings.gradle.kts").isFile) {
            dir = dir.parentFile
        }
        return requireNotNull(dir) { "找不到仓库根目录" }
    }

    private companion object {
        /** 副标题单行宽度上限，按全角字符计。 */
        const val SUMMARY_WIDTH_LIMIT = 18.0

        /** 详情页开关行副标题单行宽度上限。 */
        const val SWITCH_SUMMARY_WIDTH_LIMIT = 15.0

        val SWITCH_CALL = Regex("\\bXSwitchRow\\s*\\(")
        val NAMED_SUMMARY = Regex("summary\\s*=\\s*\"((?:[^\"\\\\]|\\\\.)*)\"")
        val STRING_LITERAL = Regex("\"((?:[^\"\\\\]|\\\\.)*)\"")

        /** 更新日志条目完整说明的字数范围。 */
        const val CHANGELOG_ITEM_MIN = 30
        const val CHANGELOG_ITEM_MAX = 40
    }
}
