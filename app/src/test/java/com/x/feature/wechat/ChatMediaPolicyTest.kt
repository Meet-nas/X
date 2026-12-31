package com.x.feature.wechat

import com.x.feature.wechat.ChatForwardTrace.Detail
import org.junit.Assert.*
import org.junit.Test

class ChatMediaPolicyTest {
    @Test fun `媒体记录必须对应原消息与文件标识`() {
        assertTrue(ChatMediaPolicy.sameMessage(12L, 12L, "video", "video"))
        assertFalse(ChatMediaPolicy.sameMessage(12L, 13L, "video", "video"))
        assertFalse(ChatMediaPolicy.sameMessage(12L, 12L, "video", "other"))
        assertFalse(ChatMediaPolicy.sameMessage(0L, 0L, "video", "video"))
        assertFalse(ChatMediaPolicy.sameMessage(12L, 12L, "", ""))
    }

    @Test fun `普通图片需有可解析的图片节点`() {
        assertTrue((ChatMediaPolicy.imageMetadataRejection("<msg><img length=\"100\" /></msg>", null) == null))
        assertTrue((ChatMediaPolicy.imageMetadataRejection("<?xml version=\"1.0\"?><msg><img /></msg>", "") == null))
        assertFalse((ChatMediaPolicy.imageMetadataRejection("", null) == null))
        assertFalse((ChatMediaPolicy.imageMetadataRejection("<msg><img>", null) == null))
        assertFalse((ChatMediaPolicy.imageMetadataRejection("<msg><appmsg /></msg>", null) == null))
    }

    @Test fun `实况或运动照片标记不作为普通静态图放行`() {
        for (xml in listOf("<msg><img><live size=\"100\" /></img></msg>",
                "<msg><img live=\"1\" /></msg>", "<msg><img MotionPhoto=\"1\" /></msg>")) {
            assertFalse((ChatMediaPolicy.imageMetadataRejection(xml, null) == null))
        }
        assertFalse((ChatMediaPolicy.imageMetadataRejection("<msg><img /></msg>",
                "<msg><img><live size=\"100\"/></img></msg>") == null))
    }

    @Test fun `视频字段未知值与非法值不回填零冒充已知`() {
        assertEquals(100L, ChatMediaPolicy.recordLong(100))
        assertEquals(100L, ChatMediaPolicy.recordLong(100L))
        assertEquals(100L, ChatMediaPolicy.recordLong("100"))
        assertEquals(0L, ChatMediaPolicy.recordLong(0L))
        for (value in listOf(null, "", "bad", "9223372036854775808", "1.5", 1.5, true)) {
            assertNull(ChatMediaPolicy.recordLong(value))
        }
    }

    @Test fun `物化图片长度或已下载进度达标即可继续且拒绝空文件`() {
        assertTrue(ChatMediaPolicy.materializedImageComplete(100L, 100L, 20L))
        assertTrue(ChatMediaPolicy.materializedImageComplete(150L, 100L, 0L))
        assertTrue(ChatMediaPolicy.materializedImageComplete(36L, 100L, 100L))
        assertFalse(ChatMediaPolicy.materializedImageComplete(0L, 100L, 100L))
        assertFalse(ChatMediaPolicy.materializedImageComplete(200L, 0L, 200L))
    }

    @Test fun `视频记录完整性只看总长与已下载上传进度`() {
        assertTrue(ChatMediaPolicy.videoRecordComplete(100L, 100L, 0L))
        assertTrue(ChatMediaPolicy.videoRecordComplete(100L, 20L, 100L))
        assertFalse(ChatMediaPolicy.videoRecordComplete(100L, 99L, 99L))
        assertFalse(ChatMediaPolicy.videoRecordComplete(0L, 0L, 0L))
    }

    @Test fun `图片原记录身份不能用媒体本地id代替聊天消息id`() {
        assertTrue(ChatMediaPolicy.sameImageMessage(12L, 12L, "friend", "friend"))
        assertTrue(ChatMediaPolicy.sameImageMessage(12L, 12L, "", ""))
        assertTrue(ChatMediaPolicy.sameImageMessage(12L, 12L, "friend", ""))
        assertFalse(ChatMediaPolicy.sameImageMessage(12L, 27L, "friend", "friend"))
        assertFalse(ChatMediaPolicy.sameImageMessage(12L, 12L, "friend", "other"))
        assertFalse(ChatMediaPolicy.sameImageMessage(0L, 0L, "friend", "friend"))
    }

    @Test fun `图片原记录可用msgSvrId兜底但仍拒绝错会话与无效本地id`() {
        assertTrue(ChatMediaPolicy.imageRecordMatches(12L, 555L, "friend", 27L, 12L, 555L, "friend"))
        assertTrue(ChatMediaPolicy.imageRecordMatches(12L, 555L, "friend", 27L, 0L, 555L, "friend"))
        assertTrue(ChatMediaPolicy.imageRecordMatches(0L, 555L, "friend", 27L, 0L, 555L, "friend"))
        assertFalse(ChatMediaPolicy.imageRecordMatches(12L, 555L, "friend", 27L, 99L, 555L, "other"))
        assertFalse(ChatMediaPolicy.imageRecordMatches(12L, 555L, "friend", 27L, 0L, 556L, "friend"))
        assertFalse(ChatMediaPolicy.imageRecordMatches(12L, 0L, "friend", 27L, 0L, 0L, "friend"))
        assertFalse(ChatMediaPolicy.imageRecordMatches(12L, 555L, "friend", 0L, 12L, 555L, "friend"))
        assertTrue(ChatMediaPolicy.imageRecordMatches(12L, 555L, "friend", 27L, 12L, 556L, ""))
    }

    @Test fun `只接受已确认普通图片类型而非所有low16复合类型`() {
        assertTrue(ChatMediaPolicy.plainImageType(3))
        for (type in listOf(0x10003, 0x20003, -65533, 43, 49)) assertFalse(ChatMediaPolicy.plainImageType(type))
    }

    @Test fun `宿主默认零值live节点不是实况配对`() {
        for (live in listOf("<live />", "<live size=\"0\" hdsize=\"0\" duration=\"0\" stillimagetimems=\"0\" md5=\"\" fileid=\"\" hdmd5=\"\" hdfileid=\"\" />")) {
            assertTrue((ChatMediaPolicy.imageMetadataRejection("<msg><img>$live</img></msg>", null) == null))
            assertFalse((ChatMediaPolicy.imagePlanRejection("<msg><img>$live</img></msg>") != null))
        }
    }

    @Test fun `实况正值负值未知语义与非空配对标识不能按零大小放行`() {
        for (live in listOf("<live size=\"1\"/>", "<live hdsize=\"1\"/>", "<live size=\"-1\"/>",
                "<live size=\"bad\"/>", "<live duration=\"1\"/>", "<live fileid=\"pair\"/>",
                "<live unknown=\"0\"/>", "<live><size>1</size></live>", "<live>pair</live>")) {
            assertFalse(live, (ChatMediaPolicy.imageMetadataRejection("<msg><img>$live</img></msg>", null) == null))
        }
        assertFalse((ChatMediaPolicy.imageMetadataRejection("<msg><img live=\"0\" /></msg>", null) == null))
        assertFalse((ChatMediaPolicy.imageMetadataRejection("<msg><img /></msg>", "<msg><img><live size=\"1\"/></img></msg>") == null))
    }

    @Test fun `图片菜单未知元数据与已确认危险信息分开但严格媒体校验不放宽`() {
        for (content in listOf("", "正文", "<msg><img", "<msg/>")) {
            assertTrue(content, ChatMediaPolicy.imageMenuCandidate(content))
            assertFalse(content, (ChatMediaPolicy.imageMetadataRejection(content, null) == null))
        }
        for (content in listOf("<msg><img livePhoto=\"1\"/></msg>",
                "<msg><img><live unknown=\"0\"/></img></msg>",
                "<msg><img><live fileid=\"pair\"/></img></msg>",
                "<msg><img livePhoto=\"1\"/>",
                "<!DOCTYPE msg><msg><img/></msg>",
                "<msg><img/>${" ".repeat(1_048_576)}</msg>")) {
            assertFalse(content.take(80), ChatMediaPolicy.imageMenuCandidate(content))
            assertFalse(content.take(80), (ChatMediaPolicy.imageMetadataRejection(content, null) == null))
        }
        val liveXml = "<msg><img><live size=\"1\"/></img></msg>"
        assertTrue(ChatMediaPolicy.imageMenuCandidate(liveXml))
        assertFalse((ChatMediaPolicy.imageMetadataRejection(liveXml, null) == null))
        assertNull(ChatMediaPolicy.imagePlanRejection(liveXml))
        val ordinary = "<msg><img><live size=\"0\" hdsize=\"0\" duration=\"0\" stillimagetimems=\"0\" " +
                "md5=\"\" fileid=\"\" hdmd5=\"\" hdfileid=\"\" /></img></msg>"
        assertTrue(ChatMediaPolicy.imageMenuCandidate(ordinary))
        assertTrue((ChatMediaPolicy.imageMetadataRejection(ordinary, null) == null))
        assertTrue((ChatMediaPolicy.imageMetadataRejection(ordinary, "<live size=\"1\"/>") == null))
        assertFalse((ChatMediaPolicy.imageMetadataRejection(ordinary, "<msg><img><live size=\"1\"/></img></msg>") == null))
    }

    @Test fun `XML预检和未知结构细分枚举但不改变原三态门禁`() {
        val cases = listOf(
                Triple("<msg><img/></msg>", null, true),
                Triple("<msg><img/>${" ".repeat(1_048_576)}</msg>", Detail.IMAGE_XML_LIMIT, false),
                Triple("<!DOCTYPE msg><msg><img/></msg>", Detail.IMAGE_XML_DECLARATION, false),
                Triple("<!ENTITY x 'v'><msg><img/></msg>", Detail.IMAGE_XML_DECLARATION, false),
                Triple("<msg><img", Detail.IMAGE_XML_PARSE, true),
                Triple("<msg/>", Detail.IMAGE_XML_MISSING_IMG, true))
        for ((content, detail, menu) in cases) {
            assertEquals(detail, ChatMediaPolicy.imagePlanRejection(content))
            assertEquals(detail != null, (ChatMediaPolicy.imagePlanRejection(content) != null))
            assertEquals(menu, ChatMediaPolicy.imageMenuCandidate(content))
            assertEquals(detail == null, (ChatMediaPolicy.imageMetadataRejection(content, null) == null))
        }
    }

    @Test fun `非XML仍不被计划预拒绝且实际媒体校验不接受未知`() {
        for (content in listOf("", "正文", " \n正文", "x<!DOCTYPE msg>", "x".repeat(1_048_577))) {
            var parserCalls = 0
            assertNull(ChatMediaPolicy.imagePlanRejection(content) {
                parserCalls++
                error("不应创建解析器")
            })
            assertEquals(0, parserCalls)
            assertFalse((ChatMediaPolicy.imagePlanRejection(content) != null))
            assertFalse((ChatMediaPolicy.imageMetadataRejection(content, null) == null))
        }
        assertFalse(ChatMediaPolicy.imageMenuCandidate("x<!DOCTYPE msg>"))
        assertFalse(ChatMediaPolicy.imageMenuCandidate("x".repeat(1_048_577)))
    }

    @Test fun `实况数值零值放行有效size正值记为实况其余非法或非零配对统一固定枚举`() {
        for (key in listOf("size", "hdsize", "duration", "stillimagetimems")) {
            for (value in listOf("0", "00", "+0", "-0", " 0 ")) {
                val xml = "<msg><img><live $key=\"$value\"/></img></msg>"
                assertNull(ChatMediaPolicy.imagePlanRejection(xml))
                assertTrue((ChatMediaPolicy.imageMetadataRejection(xml, null) == null))
            }
            for (value in listOf("-1", "", "bad", "0.0", "9223372036854775808") + if (key == "size") emptyList() else listOf("1")) {
                val xml = "<msg><img><live $key=\"$value\"/></img></msg>"
                assertEquals(Detail.IMAGE_LIVE_NUMBER, ChatMediaPolicy.imagePlanRejection(xml))
                assertFalse(ChatMediaPolicy.imageMenuCandidate(xml))
                assertFalse((ChatMediaPolicy.imageMetadataRejection(xml, null) == null))
            }
        }
        val positive = "<msg><img><live size=\"1\"/></img></msg>"
        assertNull(ChatMediaPolicy.imagePlanRejection(positive))
        assertEquals(1L, ChatMediaPolicy.livePhotoSpec(positive, null)?.size)
        assertFalse((ChatMediaPolicy.imageMetadataRejection(positive, null) == null))
        assertNull(ChatMediaPolicy.imageMetadataRejection(positive, null, allowLive = true))
        assertEquals(Detail.IMAGE_LIVE_NUMBER, ChatMediaPolicy.imageMetadataRejection(positive, null))
    }

    @Test fun `实况配对未知属性标记嵌套与文本分别固定分类`() {
        for (key in listOf("md5", "fileid", "hdmd5", "hdfileid")) {
            assertNull(ChatMediaPolicy.imagePlanRejection("<msg><img><live $key=\" \"/></img></msg>"))
            assertEquals(Detail.IMAGE_LIVE_NUMBER,
                    ChatMediaPolicy.imagePlanRejection("<msg><img><live $key=\"private\"/></img></msg>"))
        }
        val cases = listOf(
                "<msg><img><live unknown=\"0\"/></img></msg>" to Detail.IMAGE_LIVE_UNKNOWN_ATTRIBUTE,
                "<msg><img livePhoto=\"0\"/></msg>" to Detail.IMAGE_LIVE_MARKER,
                "<msg><img><live><live/></live></img></msg>" to Detail.IMAGE_LIVE_UNKNOWN_ATTRIBUTE,
                "<msg><img><live>private</live></img></msg>" to Detail.IMAGE_LIVE_TEXT)
        for ((xml, detail) in cases) {
            assertEquals(detail, ChatMediaPolicy.imagePlanRejection(xml))
            assertTrue((ChatMediaPolicy.imagePlanRejection(xml) != null))
            assertFalse(ChatMediaPolicy.imageMenuCandidate(xml))
            assertFalse((ChatMediaPolicy.imageMetadataRejection(xml, null) == null))
        }
        for (nonDirect in listOf("<msg><img/><motionphoto/></msg>", "<msg><img/><live/></msg>",
                "<msg><img/><msgsource live=\"1\"/></msg>")) {
            assertNull(ChatMediaPolicy.imagePlanRejection(nonDirect))
            assertTrue((ChatMediaPolicy.imageMetadataRejection(nonDirect, null) == null))
        }
    }

    @Test fun `保留扫描首拒绝且明确危险不被后续解析失败覆盖`() {
        val cases = listOf(
                "<msg><img><live fileid=\"pair\"/><live size=\"1\"/></img></msg>" to Detail.IMAGE_LIVE_NUMBER,
                "<msg><img><live size=\"1\"/><live unknown=\"0\"/></img></msg>" to null,
                "<msg><img><live>text<size>1</size></live></img></msg>" to Detail.IMAGE_LIVE_TEXT,
                "<msg><img><live><size>-1</size></live></img></msg>" to Detail.IMAGE_LIVE_NUMBER,
                "<msg><img livePhoto=\"1\"/>" to Detail.IMAGE_LIVE_MARKER,
                "<msg><img><live unknown=\"0\"/>" to Detail.IMAGE_LIVE_UNKNOWN_ATTRIBUTE)
        for ((xml, detail) in cases) {
            assertEquals(detail, ChatMediaPolicy.imagePlanRejection(xml))
            if (detail != null) assertFalse(ChatMediaPolicy.imageMenuCandidate(xml))
        }
        assertNotNull(ChatMediaPolicy.livePhotoSpec("<msg><img><live size=\"1\"/><live unknown=\"0\"/></img></msg>", null))
        assertEquals(Detail.IMAGE_XML_PARSE, ChatMediaPolicy.imagePlanRejection("<msg><img/>"))
        assertTrue(ChatMediaPolicy.imageMenuCandidate("<msg><img/>"))
        val oversized = "<!DOCTYPE msg><msg><img livePhoto=\"1\"/>${" ".repeat(1_048_576)}</msg>"
        assertEquals(Detail.IMAGE_XML_LIMIT, ChatMediaPolicy.imagePlanRejection(oversized))
    }

    @Test fun `解析器建立失败与解析失败区分且单次诊断仅建一个解析器`() {
        var calls = 0
        for (failure in listOf(IllegalStateException("私密异常 /storage/private wxid_private"),
                javax.xml.parsers.ParserConfigurationException("私密配置"),
                javax.xml.parsers.FactoryConfigurationError("私密工厂"))) {
            calls = 0
            assertEquals(Detail.IMAGE_XML_PARSER, ChatMediaPolicy.imagePlanRejection("<msg><img/></msg>") {
                calls++
                throw failure
            })
            assertEquals(1, calls)
        }
        for ((content, detail) in listOf("<msg><img/>" to Detail.IMAGE_XML_PARSE,
                "<msg/>" to Detail.IMAGE_XML_MISSING_IMG)) {
            calls = 0
            assertEquals(detail, ChatMediaPolicy.imagePlanRejection(content) {
                calls++
                javax.xml.parsers.SAXParserFactory.newInstance().apply { isNamespaceAware = true }.newSAXParser()
            })
            assertEquals(1, calls)
        }
        calls = 0
        assertEquals(Detail.IMAGE_XML_DECLARATION, ChatMediaPolicy.imagePlanRejection("<!DOCTYPE msg><msg/>") {
            calls++
            error("预检应先拒绝")
        })
        assertEquals(0, calls)
    }

    @Test fun `记录附加XML仍严格校验且非XML或非img直属live附加字段不误杀普通图`() {
        val ordinary = "<msg><img><live size=\"0\" fileid=\"\"/></img></msg>"
        assertNull(ChatMediaPolicy.imagePlanRejection(ordinary))
        assertTrue((ChatMediaPolicy.imageMetadataRejection(ordinary, "<metadata/>") == null))
        for (extra in listOf("<metadata", "<msg><img><live size=\"1\"/></img></msg>")) {
            assertFalse((ChatMediaPolicy.imageMetadataRejection(ordinary, extra) == null))
        }
        for (extra in listOf("<live size=\"0\"/>", "<live size=\"1\"/>", "livePhoto", "live motionphoto flag",
                "<msgsource live=\"1\"/>", "<msg><msgsource><live>1</live></msgsource></msg>")) {
            assertTrue(extra, (ChatMediaPolicy.imageMetadataRejection(ordinary, extra) == null))
            assertNull(ChatMediaPolicy.imageMetadataRejection(ordinary, extra))
        }
        assertEquals(Detail.IMAGE_XML_MISSING_IMG, ChatMediaPolicy.imagePlanRejection("<metadata/>"))
        assertFalse((ChatMediaPolicy.imageMetadataRejection("<metadata/>", null) == null))
    }

    @Test fun `图片记录拒绝明细与原严格布尔门禁逐项等价且附加字段不误杀`() {
        val contents = listOf("<msg><img/></msg>", "", "正文", "<msg><img/>", "<metadata/>",
                "<msg><img><live size=\"1\"/></img></msg>", "<!DOCTYPE msg><msg><img/></msg>")
        val extras = listOf(null, "", " \n", "opaque", "x<!ENTITY ignored>", "livePhoto", "motionphoto",
                "<metadata/>", "<metadata", "<live size=\"0\"/>",
                "<msg><img><live size=\"0\" fileid=\"\"/></img></msg>",
                "<msg><img><live size=\"1\"/></img></msg>")
        for (content in contents) {
            for (extra in extras) {
                assertEquals((ChatMediaPolicy.imageMetadataRejection(content, extra) == null),
                        ChatMediaPolicy.imageMetadataRejection(content, extra) == null)
            }
        }
        val ordinary = "<msg><img/></msg>"
        assertEquals(Detail.IMAGE_XML_NOT_XML, ChatMediaPolicy.imageMetadataRejection("正文", null))
        assertEquals(Detail.IMAGE_XML_PARSE, ChatMediaPolicy.imageMetadataRejection(ordinary, "<metadata"))
        assertNull(ChatMediaPolicy.imageMetadataRejection(ordinary, "livePhoto"))
        assertEquals(Detail.IMAGE_LIVE_NUMBER,
                ChatMediaPolicy.imageMetadataRejection(ordinary, "<msg><img><live size=\"1\"/></img></msg>"))
        assertEquals(Detail.IMAGE_XML_MISSING_IMG,
                ChatMediaPolicy.imageMetadataRejection("<metadata/>", "<msg><img><live size=\"1\"/></img></msg>"))
    }

    @Test fun `记录主XML或附加XML建立解析器失败均固定分类且不改变主附校验顺序`() {
        var calls = 0
        assertEquals(Detail.IMAGE_XML_PARSER,
                ChatMediaPolicy.imageMetadataRejection("<msg><img/></msg>", "<metadata/>") {
                    calls++
                    throw javax.xml.parsers.FactoryConfigurationError("/storage/private")
                })
        assertEquals(1, calls)
        calls = 0
        assertEquals(Detail.IMAGE_XML_PARSER,
                ChatMediaPolicy.imageMetadataRejection("<msg><img/></msg>", "<metadata/>") {
                    calls++
                    if (calls == 2) throw javax.xml.parsers.ParserConfigurationException("wxid_private")
                    javax.xml.parsers.SAXParserFactory.newInstance().apply { isNamespaceAware = true }.newSAXParser()
                })
        assertEquals(2, calls)
    }

    @Test fun `XML建立解析和缺少节点使用独立固定文案而非实况拒绝文案`() {
        val messages = listOf(
                Detail.IMAGE_XML_PARSER to "无法建立图片XML解析器，未转发任何消息",
                Detail.IMAGE_XML_PARSE to "图片XML解析失败，未转发任何消息",
                Detail.IMAGE_XML_MISSING_IMG to "图片XML缺少img节点，未转发任何消息")
        val liveMessage = "聊天实况或未知图片类型暂不能确认，不会降为静态图片"
        for ((detail, expected) in messages) {
            assertEquals(expected, ChatMediaPolicy.imageRejectionMessage(detail))
            assertNotEquals(liveMessage, ChatMediaPolicy.imageRejectionMessage(detail))
        }
        for (detail in listOf(Detail.IMAGE_EXTENDED_TYPE, Detail.IMAGE_LIVE_NESTED, Detail.IMAGE_LIVE_MARKER,
                Detail.IMAGE_LIVE_NUMBER, Detail.IMAGE_LIVE_PAIR, Detail.IMAGE_LIVE_UNKNOWN_ATTRIBUTE,
                Detail.IMAGE_LIVE_TEXT)) {
            assertEquals(liveMessage, ChatMediaPolicy.imageRejectionMessage(detail))
        }
    }

    @Test fun `普通图片格式详情不误用XML或实况拒绝文案`() {
        val details = listOf(Detail.IMAGE_INPUT_EMPTY, Detail.IMAGE_INPUT_LIMIT,
                Detail.IMAGE_HOST_CONVERT_FAILED,
                Detail.IMAGE_OUTPUT_EMPTY, Detail.IMAGE_OUTPUT_LIMIT, Detail.IMAGE_OUTPUT_BOUNDS)
        for (detail in details) {
            val message = ChatMediaPolicy.imageRejectionMessage(detail)
            assertEquals("完整图片格式无法读取或超出64MiB转换上限", message)
            assertNotEquals(ChatMediaPolicy.imageRejectionMessage(Detail.IMAGE_LIVE_NESTED), message)
            assertNotEquals(ChatMediaPolicy.imageRejectionMessage(Detail.IMAGE_XML_PARSE), message)
        }
    }

    @Test fun `图片XML不接受实体声明与超大内容`() {
        assertFalse((ChatMediaPolicy.imageMetadataRejection("<!DOCTYPE msg SYSTEM 'file:///not-read'><msg><img /></msg>", null) == null))
        assertFalse((ChatMediaPolicy.imageMetadataRejection("<!ENTITY x SYSTEM 'file:///not-read'><msg><img /></msg>", null) == null))
        assertFalse((ChatMediaPolicy.imageMetadataRejection("<msg><img />${" ".repeat(1_048_576)}</msg>", null) == null))
    }
    @Test fun `实况size正值按宿主口径返回动态片段信息且零值或非正数值不配对`() {
        val xml = "<msg><img><live size=\"900\" hdsize=\"1800\" duration=\"1500\" " +
                "stillimagetimems=\"200\" md5=\"abc\" fileid=\"pair\" hdmd5=\"hdabc\" hdfileid=\"hdpair\"></live></img></msg>"
        val spec = ChatMediaPolicy.livePhotoSpec(xml, null)
        assertNotNull(spec)
        assertEquals(900L, spec!!.size)
        assertEquals(1800L, spec.hdSize)
        assertEquals(1500L, spec.durationMs)
        assertEquals(200L, spec.stillImageTimeMs)
        assertEquals("pair", spec.fileId)
        assertNull(ChatMediaPolicy.imageMetadataRejection(xml, null, allowLive = true))
        assertNotNull(ChatMediaPolicy.imageMetadataRejection(xml, null))
        for (minimal in listOf(
                "<msg><img><live size=\"900\" duration=\"0\"/></img></msg>",
                "<msg><img><live size=\"900\" fileid=\"pair\"/></img></msg>",
                "<msg><img><live size=\"900\" duration=\"1500\" md5=\"abc\"/></img></msg>",
                "<msg><img><live size=\"900\" duration=\"1500\" md5=\"abc\" fileid=\"pair\" hdsize=\"1800\"/></img></msg>")) {
            assertNotNull(minimal, ChatMediaPolicy.livePhotoSpec(minimal, null))
        }
        for (bad in listOf(
                "<msg><img><live size=\"0\" duration=\"1500\" md5=\"abc\" fileid=\"pair\"/></img></msg>",
                "<msg><img><live size=\"-1\" md5=\"abc\"/></img></msg>",
                "<msg><img><live size=\"bad\"/></img></msg>",
                "<msg><img><live><size>bad</size></live></img></msg>",
                "<msg><img><live><live/></live></img></msg>")) {
            assertNull(bad, ChatMediaPolicy.livePhotoSpec(bad, null))
        }
        val child = "<msg><img><live><size>900</size><duration>1500</duration><md5>abc</md5><fileid>pair</fileid></live></img></msg>"
        val parsed = ChatMediaPolicy.livePhotoSpec(child, null)
        assertEquals(900L, parsed?.size)
        assertEquals(1500L, parsed?.durationMs)
        assertEquals("pair", parsed?.fileId)
        assertNull(ChatMediaPolicy.imagePlanRejection(child))
        assertFalse((ChatMediaPolicy.imageMetadataRejection(child, null) == null))
        assertNull(ChatMediaPolicy.imageMetadataRejection(child, null, allowLive = true))
    }

    @Test fun `视频缓存参数从reserved4或消息正文解析且允许非32位密钥和备用视频地址`() {
        val reserved = "<msg><video cdnvideourl=\"https://cdn.example.test/video.mp4\" " +
                "aeskey=\"0123456789abcdef0123456789abcdef\" md5=\"video-md5\"/></msg>"
        val spec = ChatMediaPolicy.videoCacheSpec(reserved, null, "fallback")
        assertNotNull(spec)
        assertEquals("https://cdn.example.test/video.mp4", spec!!.url)
        assertEquals("0123456789abcdef0123456789abcdef", spec.aesKey)
        assertEquals("video-md5", spec.md5)
        val body = "<msg><video><cdnvideourl>http://cdn.example.test/v.mp4</cdnvideourl>" +
                "<aeskey>fedcba9876543210fedcba9876543210</aeskey><newmd5>new-md5</newmd5></video></msg>"
        assertEquals("new-md5", ChatMediaPolicy.videoCacheSpec(null, body, "fallback")?.md5)
        val nested = "<msg><videomsg tpvideourl=\"https://cdn.example.test/tp.mp4\" aeskey=\"short\"/></msg>"
        assertEquals("https://cdn.example.test/tp.mp4", ChatMediaPolicy.videoCacheSpec(nested, null)?.url)
        assertEquals("short", ChatMediaPolicy.videoCacheSpec(nested, null)?.aesKey)
        val noKey = "<msg><videomsg cdnvideourl=\"https://cdn.example.test/v.mp4\"/></msg>"
        assertNull(ChatMediaPolicy.videoCacheSpec(noKey, null))
        val fileId = "<msg><videomsg cdnvideourl=\"3057020100044b3049020100020412345678\" aeskey=\"0123456789abcdef\"/></msg>"
        assertEquals("3057020100044b3049020100020412345678", ChatMediaPolicy.videoCacheSpec(fileId, null)?.url)
        val withParam = "<msg><videomsg cdnvideourl=\"https://cdn.example.test/v.mp4\" aeskey=\"key\">" +
                "<fileparam>p=1</fileparam></videomsg></msg>"
        assertEquals("p=1", ChatMediaPolicy.videoCacheSpec(withParam, null)?.fileParam)
        assertNull(ChatMediaPolicy.videoCacheSpec(null, null, "fallback"))
        assertNull(ChatMediaPolicy.videoCacheSpec("<video cdnvideourl=\"ftp://x\" aeskey=\"0123456789abcdef0123456789abcdef\"/>", null))
        assertNull(ChatMediaPolicy.videoCacheSpec("<video tpvideourl=\"https://x\"/>".replace("tpvideourl", "other"), null))
    }

    @Test fun `视频原始字段可从记录对象无参字符串读取`() {
        class FakeVideoRecord {
            @Suppress("unused") fun talker(): String = "not-media"
            @Suppress("unused") fun reserved(): String =
                    "<msg><videomsg cdnvideourl=\"https://cdn.example.test/v.mp4\" aeskey=\"key\"/></msg>"
        }
        val raw = videoReserved4(FakeVideoRecord())
        assertEquals("https://cdn.example.test/v.mp4",
                ChatMediaPolicy.videoCacheSpec(raw, null)?.url)
        assertEquals("", videoReserved4(object {
            @Suppress("unused") fun onlyText(): String = "plain"
        }))
    }

}
