package com.x.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable

/**
 * 加号菜单与设置页共用的模块图标：与桌面图标同轮廓的双气泡镂空造型。
 * 纯代码矢量绘制，不依赖模块资源。
 *
 * 轮廓点按 24×24 网格描述、坐标放大 100 倍，绘制时按 bounds 等比缩放。
 * 加号菜单固定深色底，默认纯白；设置页入口按标题栏深浅色调用 [setIconColor]。
 */
class ModuleIconDrawable(context: Context, iconColor: Int = Color.WHITE) : Drawable() {

    private val density = context.resources.displayMetrics.density
    private val outline = buildPath()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = iconColor
        style = Paint.Style.FILL
    }
    private var iconAlpha = 255

    override fun draw(canvas: Canvas) {
        val area = bounds
        val side = minOf(area.width(), area.height()).toFloat()
        if (side <= 0f) return

        val size = side * CONTENT_RATIO
        val save = canvas.save()
        canvas.translate(area.exactCenterX() - size / 2f, area.exactCenterY() - size / 2f)
        canvas.scale(size / DESIGN_SIDE, size / DESIGN_SIDE)
        canvas.drawPath(outline, paint)
        canvas.restoreToCount(save)
    }

    /** 换色：入口图标跟着标题栏深浅色走。 */
    fun setIconColor(value: Int) {
        if (paint.color == value) return
        paint.color = value
        paint.alpha = iconAlpha
        invalidateSelf()
    }

    override fun setAlpha(alpha: Int) {
        iconAlpha = alpha
        paint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    override fun getIntrinsicWidth(): Int = Math.round(ICON_SIZE_DP * density)
    override fun getIntrinsicHeight(): Int = Math.round(ICON_SIZE_DP * density)

    private fun buildPath(): Path {
        val path = Path()
        path.fillType = Path.FillType.EVEN_ODD
        for (ring in OUTLINE.split('|')) {
            var moved = false
            for (token in ring.trim().split(' ')) {
                val comma = token.indexOf(',')
                if (comma <= 0) continue
                val x = token.substring(0, comma).toFloat() / COORDINATE_SCALE
                val y = token.substring(comma + 1).toFloat() / COORDINATE_SCALE
                if (moved) path.lineTo(x, y) else path.moveTo(x, y)
                moved = true
            }
            path.close()
        }
        return path
    }

    private companion object {
        const val ICON_SIZE_DP = 24f

        /** 图形在目标方框里的占比。 */
        const val CONTENT_RATIO = 0.94f

        const val DESIGN_SIDE = 24f

        const val COORDINATE_SCALE = 100f

        /** 桌面图标前景里双气泡的镂空轮廓，每段用 | 分隔，点坐标是 24 网格放大 100 倍后的整数。 */
        val OUTLINE =
                "1522,254 1639,254 1639,263 1727,263 1727,273 1824,283 1824,293 1941,322 1941,332 " +
                "2039,371 2049,390 2068,390 2107,429 2127,429 2146,459 2166,459 2234,527 2234,546 " +
                "2273,576 2273,595 2312,634 2312,654 2322,654 2322,673 2332,673 2332,693 2341,693 " +
                "2341,712 2361,732 2361,761 2371,761 2371,790 2380,790 2380,829 2390,829 2390,888 " +
                "2400,888 2390,1112 2380,1112 2380,1151 2371,1151 2371,1180 2351,1200 2351,1229 2341,1229 " +
                "2322,1288 2302,1298 2283,1346 2215,1405 2215,1424 2234,1444 2234,1473 2254,1493 " +
                "2263,1551 2283,1571 2302,1659 2312,1659 2312,1717 2302,1717 2302,1737 2263,1776 " +
                "2176,1776 2156,1756 2127,1756 2127,1746 2107,1746 2088,1727 2059,1727 2059,1717 " +
                "2039,1717 2020,1698 1990,1698 1990,1688 1971,1688 1971,1678 1951,1678 1932,1659 " +
                "1902,1659 1883,1639 1854,1639 1834,1620 1590,1629 1600,1580 1610,1580 1620,1493 " +
                "1776,1483 1776,1473 1854,1473 1873,1493 1902,1493 1902,1502 1922,1502 1941,1522 " +
                "1971,1522 1971,1532 1990,1532 2010,1551 2039,1551 2039,1561 2059,1561 2078,1580 " +
                "2127,1590 2127,1561 2117,1561 2107,1512 2088,1493 2078,1434 2059,1415 2059,1366 " +
                "2146,1278 2146,1259 2176,1239 2176,1220 2205,1190 2205,1161 2215,1161 2215,1141 " +
                "2234,1122 2234,1083 2244,1083 2244,1044 2254,1044 2254,878 2244,878 2234,800 2224,800 " +
                "2224,780 2205,761 2205,732 2185,722 2176,683 2146,663 2146,644 2049,546 2029,546 " +
                "2020,527 2000,527 1990,507 1951,498 1922,468 1893,468 1873,449 1844,449 1844,439 " +
                "1815,439 1815,429 1785,429 1785,420 1678,410 1678,400 1483,400 1483,410 1376,420 " +
                "1376,429 1288,449 1288,459 1210,488 1200,507 1151,527 1132,556 1112,556 1054,615 " +
                "1054,634 1024,663 985,663 985,654 878,634 878,615 898,605 917,556 1054,420 1073,420 " +
                "1112,380 1151,371 1161,351 1180,351 1200,332 1229,332 1249,312 1337,293 1337,283 " +
                "1434,273 1434,263 1522,263| 693,654 868,654 868,663 927,663 927,673 966,673 966,683 " +
                "1054,702 1054,712 1151,751 1190,790 1210,790 1395,976 1395,995 1434,1024 1434,1044 " +
                "1473,1083 1473,1102 1483,1102 1483,1122 1493,1122 1493,1141 1502,1141 1502,1161 " +
                "1522,1180 1532,1239 1541,1239 1541,1288 1551,1288 1551,1337 1561,1337 1561,1522 " +
                "1551,1522 1551,1580 1541,1580 1532,1649 1522,1649 1512,1698 1502,1698 1493,1737 " +
                "1473,1746 1463,1785 1434,1805 1434,1824 1346,1912 1327,1912 1307,1941 1288,1941 " +
                "1278,1961 1259,1961 1259,1971 1239,1971 1239,1980 1220,1980 1220,1990 1200,1990 " +
                "1200,2000 1180,2000 1161,2020 1132,2020 1132,2029 1102,2029 1102,2039 1073,2039 " +
                "1073,2049 1044,2049 1044,2059 937,2068 937,2078 663,2078 663,2068 576,2059 576,2049 " +
                "546,2049 546,2039 517,2039 517,2029 459,2010 459,2020 361,2059 351,2078 332,2078 " +
                "332,2088 312,2088 312,2098 293,2098 293,2107 273,2107 273,2117 254,2117 254,2127 " +
                "234,2127 215,2146 185,2146 185,2137 166,2137 146,2117 137,2068 146,2068 146,2039 " +
                "166,2020 166,1990 176,1990 176,1971 195,1951 195,1922 215,1902 215,1873 224,1873 " +
                "234,1834 107,1707 107,1688 88,1678 88,1659 78,1659 78,1639 68,1639 68,1620 59,1620 " +
                "59,1600 49,1600 49,1580 29,1561 29,1532 20,1532 10,1444 0,1444 0,1288 10,1288 10,1239 " +
                "20,1239 20,1200 29,1200 39,1141 49,1141 49,1122 59,1122 98,1024 127,1005 127,985 156,966 " +
                "156,946 244,859 263,859 293,820 312,820 351,780 410,761 420,741 439,741 439,732 459,732 " +
                "478,712 507,712 507,702 585,683 585,673 693,663| 1376,663 1434,663 1434,673 1454,673 " +
                "1493,712 1493,751 1502,751 1493,761 1493,800 1454,839 1434,839 1434,849 1356,839 " +
                "1317,800 1317,771 1307,771 1317,712 1356,673 1376,673| 1785,663 1854,673 1893,712 " +
                "1893,741 1902,741 1893,800 1854,839 1834,839 1834,849 1776,849 1717,790 1717,722 " +
                "1727,722 1727,702 1756,673 1785,673| 527,1093 498,1122 507,1190 693,1376 498,1561 " +
                "507,1629 527,1629 546,1649 595,1639 780,1454 956,1639 976,1639 976,1649 1034,1639 " +
                "1054,1620 1044,1541 868,1376 868,1356 1054,1180 1044,1102 966,1093 790,1278 771,1278 " +
                "605,1102"
    }
}

/** 加号菜单「全部已读」图标：24dp 圆头圆角平行双勾描边造型。 */
class QuickReadIconDrawable(context: Context, iconColor: Int = Color.WHITE) : Drawable() {

    private val density = context.resources.displayMetrics.density
    private val checkPath = Path().apply {
        moveTo(2.7f, 11.3f)
        lineTo(7.5f, 16.1f)
        lineTo(16.7f, 6.9f)
        moveTo(11.5f, 16.6f)
        lineTo(20.3f, 7.8f)
    }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = iconColor
        style = Paint.Style.STROKE
        strokeWidth = 1.9f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    override fun draw(canvas: Canvas) {
        val area = bounds
        val side = minOf(area.width(), area.height()).toFloat()
        if (side <= 0f) return

        val save = canvas.save()
        canvas.translate(area.exactCenterX() - side / 2f, area.exactCenterY() - side / 2f)
        canvas.scale(side / DESIGN_SIDE, side / DESIGN_SIDE)
        canvas.drawPath(checkPath, paint)
        canvas.restoreToCount(save)
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    override fun getIntrinsicWidth(): Int = Math.round(ICON_SIZE_DP * density)

    override fun getIntrinsicHeight(): Int = Math.round(ICON_SIZE_DP * density)

    private companion object {
        const val ICON_SIZE_DP = 24f
        const val DESIGN_SIDE = 24f
    }
}
