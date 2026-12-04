package com.kutu.chat.ui.components

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.view.MotionEvent
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BrokenImage
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Contrast
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.kutu.chat.domain.agent.WebPreviewData
import com.kutu.chat.ui.agent.WebPreviewDialog
import com.kutu.chat.ui.theme.LocalCodeColors
import com.kutu.chat.ui.theme.LocalDarkTheme
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class VisualKind(val badge: String, val defaultHeightDp: Int, val supportsBackdrop: Boolean) {
    HTML("HTML Önizleme", 290, false),
    SVG("SVG Grafik", 220, true),
    ANDROID_VECTOR("Vector XML", 210, true),
    ANDROID_SHAPE("Shape XML", 190, true),
    ANDROID_LAYOUT("Layout XML", 310, false),
}

enum class PreviewBackdrop(val label: String) {
    CHECKER("Dama"),
    DARK("Koyu"),
    LIGHT("Açık"),
}

data class VisualPreviewSpec(
    val kind: VisualKind,
    val title: String,
    val html: String,
)

/**
 * Sohbet içindeki HTML, SVG ve Android XML (Vector Drawable, Shape Drawable, Layout XML)
 * kod bloklarını güvenli biçimde canlı görsel önizleme HTML'ine dönüştüren saf Kotlin motoru.
 */
object VisualPreviewEngine {
    private val IMAGE_EXTS = setOf("png", "jpg", "jpeg", "webp", "gif", "bmp")

    fun isImageFile(path: String): Boolean =
        path.substringAfterLast('.', "").lowercase() in IMAGE_EXTS

    fun isVisualCodeFile(path: String): Boolean {
        val ext = path.substringAfterLast('.', "").lowercase()
        return ext in setOf("html", "htm", "svg", "xml")
    }

    fun detectVisualKind(lang: String, code: String): VisualKind? {
        val l = lang.trim().lowercase()
        val trimmed = code.trim()
        if (trimmed.length < 10) return null

        if (l == "svg" || (trimmed.startsWith("<svg", ignoreCase = true) && trimmed.contains("</svg>", ignoreCase = true))) {
            return VisualKind.SVG
        }
        if (l == "html" || l == "htm") {
            return if (trimmed.contains("<") && trimmed.contains(">")) VisualKind.HTML else null
        }
        if (l == "xml" || l == "drawable" || l == "layout") {
            if (trimmed.contains("<vector", ignoreCase = true) && trimmed.contains("pathData")) {
                return VisualKind.ANDROID_VECTOR
            }
            if (trimmed.contains("<shape", ignoreCase = true) && (trimmed.contains("schemas.android.com") || trimmed.contains("android:"))) {
                return VisualKind.ANDROID_SHAPE
            }
            if (trimmed.contains("schemas.android.com/apk/res/android") && isLikelyAndroidLayout(trimmed)) {
                return VisualKind.ANDROID_LAYOUT
            }
            if (trimmed.contains("<svg", ignoreCase = true) && trimmed.contains("</svg>", ignoreCase = true)) {
                return VisualKind.SVG
            }
        }
        // Dil etiketi boş olsa bile tam HTML belgesi veya Vector/SVG ise algıla
        if (l.isEmpty()) {
            if (trimmed.startsWith("<!doctype html", ignoreCase = true) || trimmed.startsWith("<html", ignoreCase = true)) {
                return VisualKind.HTML
            }
            if (trimmed.contains("<vector", ignoreCase = true) && trimmed.contains("android:pathData")) {
                return VisualKind.ANDROID_VECTOR
            }
        }
        return null
    }

    private fun isLikelyAndroidLayout(xml: String): Boolean {
        val layoutTags = listOf(
            "LinearLayout", "FrameLayout", "ConstraintLayout", "RelativeLayout",
            "CoordinatorLayout", "ScrollView", "NestedScrollView", "CardView",
            "MaterialCardView", "TextView", "Button", "EditText", "ImageView",
        )
        return layoutTags.any { xml.contains("<$it") || xml.contains(".$it") }
    }

    fun buildPreview(lang: String, code: String, backdrop: PreviewBackdrop, darkTheme: Boolean): VisualPreviewSpec? {
        val kind = detectVisualKind(lang, code) ?: return null
        return when (kind) {
            VisualKind.HTML -> VisualPreviewSpec(kind, "HTML Tasarım Önizleme", ensureFullHtml(code, darkTheme))
            VisualKind.SVG -> VisualPreviewSpec(kind, "SVG Önizleme", wrapSvgInHtml(code.trim(), backdrop))
            VisualKind.ANDROID_VECTOR -> {
                val svg = androidVectorXmlToSvg(code) ?: return null
                VisualPreviewSpec(kind, "Android Vector Drawable", wrapSvgInHtml(svg, backdrop))
            }
            VisualKind.ANDROID_SHAPE -> {
                val html = androidShapeXmlToHtml(code, backdrop) ?: return null
                VisualPreviewSpec(kind, "Android Shape Drawable", html)
            }
            VisualKind.ANDROID_LAYOUT -> {
                val html = androidLayoutXmlToHtml(code, darkTheme) ?: return null
                VisualPreviewSpec(kind, "Android Layout Önizleme", html)
            }
        }
    }

    /** Android `#AARRGGBB`, `#RRGGBB`, `#RGB` veya temel `@android:color/...` değerlerini CSS rengine çevirir. */
    fun androidColorToCss(raw: String?): String {
        val v = raw?.trim().orEmpty()
        if (v.isEmpty()) return "transparent"
        if (v.startsWith("@android:color/")) {
            return when (v.substringAfterLast('/').lowercase()) {
                "white" -> "#FFFFFF"
                "black" -> "#000000"
                "transparent" -> "transparent"
                "darker_gray" -> "#AAAAAA"
                else -> "#94A3B8"
            }
        }
        if (v.startsWith("?attr/") || v.startsWith("@color/")) {
            return when {
                v.contains("surface", true) || v.contains("background", true) -> "#1E222A"
                v.contains("primary", true) -> "#E2E8F0"
                v.contains("error", true) -> "#EF4444"
                else -> "#CBD5E1"
            }
        }
        if (v.startsWith("#")) {
            val hex = v.drop(1)
            return when (hex.length) {
                3, 6 -> "#$hex"
                8 -> {
                    val a = hex.substring(0, 2).toIntOrNull(16) ?: 255
                    val r = hex.substring(2, 4).toIntOrNull(16) ?: 0
                    val g = hex.substring(4, 6).toIntOrNull(16) ?: 0
                    val b = hex.substring(6, 8).toIntOrNull(16) ?: 0
                    val alpha = (a / 255.0).let { "%.3f".format(java.util.Locale.US, it) }
                    "rgba($r,$g,$b,$alpha)"
                }
                else -> "#CBD5E1"
            }
        }
        return v
    }

    /** Android `<vector>` drawable XML'ini canlı SVG'ye çevirir (gradyan `<aapt:attr>` desteği dahil). */
    fun androidVectorXmlToSvg(xml: String): String? {
        val vw = attr(xml, "viewportWidth")?.toFloatOrNull()
            ?: attr(xml, "width")?.replace(Regex("[^0-9.]"), "")?.toFloatOrNull()
            ?: 24f
        val vh = attr(xml, "viewportHeight")?.toFloatOrNull()
            ?: attr(xml, "height")?.replace(Regex("[^0-9.]"), "")?.toFloatOrNull()
            ?: 24f

        val defs = StringBuilder()
        val body = StringBuilder()
        var gradCounter = 0

        // Hem self-closing `<path ... />` hem `<path ...> ... </path>` (aapt gradient içeren) bloklarını yakala.
        val pathRegex = Regex("""<path\b([^>]*?)(?:/>|>([\s\S]*?)</path>)""")
        val matches = pathRegex.findAll(xml).toList()
        if (matches.isEmpty()) return null

        for (m in matches) {
            val attrsText = m.groupValues[1]
            val innerText = m.groupValues[2]
            val d = attr(attrsText, "pathData") ?: continue

            var fill = attr(attrsText, "fillColor")?.let(::androidColorToCss)
            var stroke = attr(attrsText, "strokeColor")?.let(::androidColorToCss)
            val strokeWidth = attr(attrsText, "strokeWidth")
            val fillAlpha = attr(attrsText, "fillAlpha")
            val strokeAlpha = attr(attrsText, "strokeAlpha")
            val lineCap = attr(attrsText, "strokeLineCap")
            val lineJoin = attr(attrsText, "strokeLineJoin")
            val fillType = attr(attrsText, "fillType")?.lowercase()

            // İçinde `<aapt:attr name="android:fillColor|strokeColor"><gradient ...>` varsa gerçek SVG gradyanı üret.
            if (innerText.isNotBlank() && innerText.contains("<gradient")) {
                val aaptRegex = Regex("""<aapt:attr\s+name="android:(fillColor|strokeColor)"[^>]*>([\s\S]*?)</aapt:attr>""")
                aaptRegex.findAll(innerText).forEach { am ->
                    val target = am.groupValues[1]
                    val gBlock = am.groupValues[2]
                    val gId = "g_${++gradCounter}"
                    val gSvg = convertAndroidGradientToSvgDef(gId, gBlock)
                    if (gSvg != null) {
                        defs.append(gSvg)
                        if (target == "fillColor") fill = "url(#$gId)"
                        if (target == "strokeColor") stroke = "url(#$gId)"
                    }
                }
            }

            body.append("<path d=\"").append(escapeHtmlAttr(d)).append('"')
            body.append(" fill=\"").append(fill ?: "none").append('"')
            if (stroke != null) body.append(" stroke=\"").append(stroke).append('"')
            if (strokeWidth != null) body.append(" stroke-width=\"").append(strokeWidth).append('"')
            if (fillAlpha != null) body.append(" fill-opacity=\"").append(fillAlpha).append('"')
            if (strokeAlpha != null) body.append(" stroke-opacity=\"").append(strokeAlpha).append('"')
            if (lineCap != null) body.append(" stroke-linecap=\"").append(lineCap).append('"')
            if (lineJoin != null) body.append(" stroke-linejoin=\"").append(lineJoin).append('"')
            if (fillType == "evenodd") body.append(" fill-rule=\"evenodd\"")
            body.append("/>")
        }

        return buildString {
            append("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 $vw $vh" width="100%" height="100%">""")
            if (defs.isNotEmpty()) append("<defs>").append(defs).append("</defs>")
            append(body)
            append("</svg>")
        }
    }

    private fun convertAndroidGradientToSvgDef(id: String, gBlock: String): String? {
        val gTag = Regex("""<gradient\b([^>]*)>([\s\S]*?)</gradient>""").find(gBlock)
            ?: Regex("""<gradient\b([^/>]*)/>""").find(gBlock)
            ?: return null
        val gAttrs = gTag.groupValues[1]
        val gInner = gTag.groupValues.getOrNull(2).orEmpty()
        val type = attr(gAttrs, "type")?.lowercase() ?: "linear"

        val stops = StringBuilder()
        val itemRegex = Regex("""<item\b([^/>]*)/?>""")
        val items = itemRegex.findAll(gInner).toList()
        if (items.isNotEmpty()) {
            items.forEach { im ->
                val offset = attr(im.groupValues[1], "offset") ?: "0"
                val color = androidColorToCss(attr(im.groupValues[1], "color"))
                stops.append("""<stop offset="$offset" stop-color="$color"/>""")
            }
        } else {
            val startColor = attr(gAttrs, "startColor")?.let(::androidColorToCss) ?: "#FFFFFF"
            val centerColor = attr(gAttrs, "centerColor")?.let(::androidColorToCss)
            val endColor = attr(gAttrs, "endColor")?.let(::androidColorToCss) ?: "#000000"
            stops.append("""<stop offset="0" stop-color="$startColor"/>""")
            if (centerColor != null) stops.append("""<stop offset="0.5" stop-color="$centerColor"/>""")
            stops.append("""<stop offset="1" stop-color="$endColor"/>""")
        }

        return if (type == "radial") {
            val cx = attr(gAttrs, "centerX") ?: "50%"
            val cy = attr(gAttrs, "centerY") ?: "50%"
            val r = attr(gAttrs, "gradientRadius") ?: "50%"
            """<radialGradient id="$id" gradientUnits="userSpaceOnUse" cx="$cx" cy="$cy" r="$r">$stops</radialGradient>"""
        } else {
            val x1 = attr(gAttrs, "startX") ?: "0"
            val y1 = attr(gAttrs, "startY") ?: "0"
            val x2 = attr(gAttrs, "endX") ?: "100"
            val y2 = attr(gAttrs, "endY") ?: "100"
            """<linearGradient id="$id" gradientUnits="userSpaceOnUse" x1="$x1" y1="$y1" x2="$x2" y2="$y2">$stops</linearGradient>"""
        }
    }

    /** Android `<shape>` drawable XML'ini HTML/CSS görsel kutusuna dönüştürür. */
    fun androidShapeXmlToHtml(xml: String, backdrop: PreviewBackdrop): String? {
        val shapeType = attr(xml, "shape")?.lowercase() ?: "rectangle"
        val solidColor = Regex("""<solid\b[^>]*android:color="([^"]+)"""").find(xml)?.groupValues?.get(1)?.let(::androidColorToCss)
        val gradTag = Regex("""<gradient\b([^>]*)""").find(xml)?.groupValues?.get(1)
        val bgCss = when {
            gradTag != null -> {
                val s = androidColorToCss(attr(gradTag, "startColor") ?: "#334155")
                val c = attr(gradTag, "centerColor")?.let(::androidColorToCss)
                val e = androidColorToCss(attr(gradTag, "endColor") ?: "#0F172A")
                val angle = (attr(gradTag, "angle")?.toIntOrNull() ?: 0) + 90
                if (c != null) "linear-gradient(${angle}deg, $s, $c, $e)" else "linear-gradient(${angle}deg, $s, $e)"
            }
            solidColor != null -> solidColor
            else -> "#334155"
        }
        val radius = Regex("""<corners\b[^>]*android:radius="([^"]+)"""").find(xml)?.groupValues?.get(1)
            ?.replace("dp", "px")?.replace("dip", "px") ?: if (shapeType == "oval") "9999px" else "12px"
        val strokeTag = Regex("""<stroke\b([^>]*)""").find(xml)?.groupValues?.get(1)
        val strokeCss = if (strokeTag != null) {
            val sw = (attr(strokeTag, "width") ?: "1dp").replace("dp", "px")
            val sc = androidColorToCss(attr(strokeTag, "color") ?: "#94A3B8")
            "$sw solid $sc"
        } else "none"
        val sizeStyle = if (shapeType == "oval") "width:120px;height:120px;border-radius:50%;" else "width:210px;height:110px;border-radius:$radius;"

        return """
            <!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1">
            <style>
            html,body{margin:0;padding:0;width:100%;height:100%;display:flex;align-items:center;justify-content:center;${backdropCss(backdrop)}}
            .shape{$sizeStyle background:$bgCss;border:$strokeCss;box-shadow:0 12px 30px rgba(0,0,0,0.28);}
            </style></head><body><div class="shape"></div></body></html>
        """.trimIndent()
    }

    /** Android Layout XML'i telefon çerçevesi içinde görsel UI önizlemesine çevirir. */
    fun androidLayoutXmlToHtml(xml: String, darkTheme: Boolean): String? {
        val nodeRegex = Regex("""<(?:[\w.]+\.)?(LinearLayout|FrameLayout|ConstraintLayout|RelativeLayout|ScrollView|CardView|MaterialCardView|TextView|Button|MaterialButton|EditText|TextInputEditText|ImageView|Switch|SwitchMaterial|CheckBox|ProgressBar|View|RecyclerView)\b([^>]*?)(/?)>""")
        val nodes = nodeRegex.findAll(xml).toList()
        if (nodes.isEmpty()) return null

        val itemsHtml = StringBuilder()
        var rendered = 0
        for (m in nodes) {
            val tag = m.groupValues[1]
            val attrs = m.groupValues[2]
            val text = attr(attrs, "text")?.takeIf { it.isNotBlank() }
                ?: attr(attrs, "hint")?.takeIf { it.isNotBlank() }
                ?: attr(attrs, "contentDescription")?.takeIf { it.isNotBlank() }
            val bg = attr(attrs, "background")?.takeIf { it.startsWith("#") }?.let(::androidColorToCss)
            val textColor = attr(attrs, "textColor")?.takeIf { it.startsWith("#") }?.let(::androidColorToCss)
            val textSize = attr(attrs, "textSize")?.replace("sp", "px")?.replace("dp", "px")

            when (tag) {
                "TextView" -> {
                    val label = escapeHtml(text ?: attr(attrs, "id")?.substringAfterLast('/') ?: "TextView")
                    val st = buildString {
                        if (textColor != null) append("color:$textColor;")
                        if (textSize != null) append("font-size:$textSize;")
                        if (bg != null) append("background:$bg;padding:4px 8px;border-radius:6px;")
                    }
                    itemsHtml.append("""<div class="tv" style="$st">$label</div>""")
                    rendered++
                }
                "Button", "MaterialButton" -> {
                    val label = escapeHtml(text ?: "Button")
                    val st = if (bg != null) "background:$bg;" else ""
                    itemsHtml.append("""<button class="btn" style="$st">$label</button>""")
                    rendered++
                }
                "EditText", "TextInputEditText" -> {
                    val ph = escapeHtml(text ?: "Metin girin…")
                    itemsHtml.append("""<input class="inp" placeholder="$ph" readonly/>""")
                    rendered++
                }
                "ImageView" -> {
                    val desc = escapeHtml(text ?: attr(attrs, "src")?.substringAfterLast('/') ?: "Görsel")
                    itemsHtml.append("""<div class="img">🖼 $desc</div>""")
                    rendered++
                }
                "Switch", "SwitchMaterial" -> {
                    val label = escapeHtml(text ?: "Anahtar")
                    itemsHtml.append("""<div class="row"><span>$label</span><span class="sw"></span></div>""")
                    rendered++
                }
                "CheckBox" -> {
                    val label = escapeHtml(text ?: "Seçenek")
                    itemsHtml.append("""<div class="row"><span>☑ $label</span></div>""")
                    rendered++
                }
                "ProgressBar" -> {
                    itemsHtml.append("""<div class="prog"><div></div></div>""")
                    rendered++
                }
                "RecyclerView" -> {
                    itemsHtml.append("""<div class="list"><div>Liste öğesi #1</div><div>Liste öğesi #2</div><div>Liste öğesi #3</div></div>""")
                    rendered++
                }
            }
            if (rendered >= 18) break
        }
        if (rendered == 0) return null

        val surface = if (darkTheme) "#14161B" else "#F8FAFC"
        val card = if (darkTheme) "#1E222B" else "#FFFFFF"
        val fg = if (darkTheme) "#E6E8EE" else "#0F172A"
        val muted = if (darkTheme) "#94A3B8" else "#64748B"
        val border = if (darkTheme) "#2D3340" else "#CBD5E1"

        return """
            <!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1">
            <style>
            *{box-sizing:border-box;font-family:system-ui,-apple-system,sans-serif;}
            body{margin:0;padding:12px;background:$surface;color:$fg;display:flex;justify-content:center;}
            .phone{width:100%;max-width:340px;background:$card;border:1px solid $border;border-radius:20px;padding:14px;display:flex;flex-direction:column;gap:10px;box-shadow:0 8px 24px rgba(0,0,0,0.2);}
            .bar{height:4px;width:44px;border-radius:99px;background:$border;margin:0 auto 4px;}
            .tv{font-size:14px;line-height:1.4;}
            .btn{border:none;border-radius:12px;padding:10px 14px;background:#E2E8F0;color:#0F172A;font-weight:600;font-size:13px;cursor:pointer;}
            .inp{width:100%;padding:10px 12px;border-radius:10px;border:1px solid $border;background:transparent;color:$fg;font-size:13px;}
            .img{padding:20px;border-radius:12px;border:1px dashed $border;text-align:center;color:$muted;font-size:12px;}
            .row{display:flex;align-items:center;justify-content:space-between;font-size:13px;padding:4px 0;}
            .sw{width:36px;height:20px;border-radius:99px;background:#CBD5E1;display:inline-block;position:relative;}
            .sw:after{content:"";position:absolute;top:2px;right:2px;width:16px;height:16px;border-radius:50%;background:#0F172A;}
            .prog{height:6px;border-radius:99px;background:$border;overflow:hidden;}
            .prog>div{width:55%;height:100%;background:#94A3B8;}
            .list{display:flex;flex-direction:column;gap:6px;}
            .list>div{padding:8px 10px;border-radius:8px;border:1px solid $border;font-size:12px;color:$muted;}
            </style></head><body><div class="phone"><div class="bar"></div>$itemsHtml</div></body></html>
        """.trimIndent()
    }

    fun wrapSvgInHtml(svg: String, backdrop: PreviewBackdrop): String = """
        <!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1">
        <style>
        html,body{margin:0;padding:0;width:100%;height:100%;display:flex;align-items:center;justify-content:center;overflow:hidden;${backdropCss(backdrop)}}
        .wrap{width:84%;height:84%;display:flex;align-items:center;justify-content:center;}
        .wrap svg{max-width:100%;max-height:100%;width:auto;height:auto;filter:drop-shadow(0 6px 18px rgba(0,0,0,0.22));}
        </style></head><body><div class="wrap">$svg</div></body></html>
    """.trimIndent()

    private fun ensureFullHtml(code: String, darkTheme: Boolean): String {
        val trimmed = code.trim()
        if (trimmed.contains("<html", ignoreCase = true) || trimmed.startsWith("<!doctype", ignoreCase = true)) {
            return trimmed
        }
        val bg = if (darkTheme) "#111318" else "#FFFFFF"
        val fg = if (darkTheme) "#E6E8EE" else "#111827"
        return """
            <!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
            <style>body{margin:0;padding:12px;background:$bg;color:$fg;font-family:system-ui,-apple-system,sans-serif;}</style>
            </head><body>$trimmed</body></html>
        """.trimIndent()
    }

    private fun backdropCss(backdrop: PreviewBackdrop): String = when (backdrop) {
        PreviewBackdrop.DARK -> "background:#0E1015;"
        PreviewBackdrop.LIGHT -> "background:#F5F7FA;"
        PreviewBackdrop.CHECKER ->
            "background-color:#1A1D24;background-image:linear-gradient(45deg,#252A34 25%,transparent 25%)," +
                "linear-gradient(-45deg,#252A34 25%,transparent 25%),linear-gradient(45deg,transparent 75%,#252A34 75%)," +
                "linear-gradient(-45deg,transparent 75%,#252A34 75%);background-size:18px 18px;background-position:0 0,0 9px,9px -9px,-9px 0;"
    }

    private fun attr(source: String, localName: String): String? =
        Regex("""(?:android:)?$localName\s*=\s*"([^"]*)"""").find(source)?.groupValues?.get(1)

    private fun escapeHtml(s: String): String =
        s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun escapeHtmlAttr(s: String): String =
        s.replace("\"", "&quot;")
}

/**
 * HTML, SVG veya Android XML (Vector / Shape / Layout) kod bloğunu sohbet içinde canlı önizleyen kart.
 * Akış (streaming) sırasında hafif kod görünümünde kalır; blok tamamlanınca otomatik canlı önizlemeye geçer.
 */
@Composable
fun InlineVisualCodeBlock(
    lang: String,
    code: String,
    closed: Boolean,
    isStreaming: Boolean,
    modifier: Modifier = Modifier,
) {
    val darkTheme = LocalDarkTheme.current
    val codeColors = LocalCodeColors.current
    val clipboard = LocalClipboardManager.current
    val kind = remember(lang, code) { VisualPreviewEngine.detectVisualKind(lang, code) }
    if (kind == null) {
        CodeBlock(lang, code, modifier)
        return
    }

    var showPreview by remember(closed, isStreaming) { mutableStateOf(closed && !isStreaming) }
    var backdrop by remember { mutableStateOf(if (darkTheme) PreviewBackdrop.CHECKER else PreviewBackdrop.LIGHT) }
    var reloadNonce by remember { mutableIntStateOf(0) }
    var copied by remember { mutableStateOf(false) }
    var fullscreen by remember { mutableStateOf(false) }

    val spec = remember(lang, code, backdrop, darkTheme) {
        VisualPreviewEngine.buildPreview(lang, code, backdrop, darkTheme)
    }
    if (spec == null) {
        CodeBlock(lang, code, modifier)
        return
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = codeColors.background,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Başlık çubuğu: tür etiketi + Önizleme/Kod geçişi + araç düğmeleri
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(codeColors.header)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                ) {
                    Text(
                        kind.badge,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                        maxLines = 1,
                    )
                }

                // Segmented Önizleme / Kod düğmesi
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(9.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerLow)
                        .padding(2.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    ModePill(
                        label = "Önizle",
                        icon = Icons.Default.Visibility,
                        selected = showPreview,
                        onClick = { showPreview = true },
                    )
                    ModePill(
                        label = "Kod",
                        icon = Icons.Default.Code,
                        selected = !showPreview,
                        onClick = { showPreview = false },
                    )
                }

                Spacer(Modifier.weight(1f))

                if (showPreview && kind.supportsBackdrop) {
                    IconButton(
                        onClick = {
                            backdrop = when (backdrop) {
                                PreviewBackdrop.CHECKER -> PreviewBackdrop.DARK
                                PreviewBackdrop.DARK -> PreviewBackdrop.LIGHT
                                PreviewBackdrop.LIGHT -> PreviewBackdrop.CHECKER
                            }
                        },
                        modifier = Modifier.size(30.dp),
                    ) {
                        Icon(
                            Icons.Default.Contrast,
                            contentDescription = "Arka plan: ${backdrop.label}",
                            tint = codeColors.comment,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
                if (showPreview) {
                    IconButton(onClick = { reloadNonce++ }, modifier = Modifier.size(30.dp)) {
                        Icon(Icons.Default.Refresh, contentDescription = "Yenile", tint = codeColors.comment, modifier = Modifier.size(16.dp))
                    }
                    IconButton(onClick = { fullscreen = true }, modifier = Modifier.size(30.dp)) {
                        Icon(Icons.Default.Fullscreen, contentDescription = "Tam ekran", tint = codeColors.comment, modifier = Modifier.size(17.dp))
                    }
                }
                IconButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(code))
                        copied = true
                    },
                    modifier = Modifier.size(30.dp),
                ) {
                    Icon(
                        if (copied) Icons.Default.Check else Icons.Default.ContentCopy,
                        contentDescription = "Kopyala",
                        tint = if (copied) MaterialTheme.colorScheme.primary else codeColors.comment,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }

            if (showPreview) {
                InlineWebViewCanvas(
                    html = spec.html,
                    url = "",
                    height = kind.defaultHeightDp.dp,
                    reloadKey = reloadNonce,
                )
            } else {
                val highlighted = remember(code, lang, codeColors) { highlightCode(code, lang, codeColors) }
                Text(
                    text = highlighted,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.5.sp,
                    lineHeight = 19.sp,
                    color = codeColors.text,
                    softWrap = false,
                    modifier = Modifier.horizontalScroll(rememberScrollState()).padding(14.dp),
                )
            }
        }
    }

    if (fullscreen) {
        WebPreviewDialog(
            preview = WebPreviewData(title = spec.title, html = spec.html),
            onDismiss = { fullscreen = false },
        )
    }
}

@Composable
private fun ModePill(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(7.dp),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
        modifier = Modifier.clip(RoundedCornerShape(7.dp)).clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Icon(
                icon,
                contentDescription = null,
                modifier = Modifier.size(13.dp),
                tint = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Sohbet içi gömülü, güvenli WebView tuvali. */
@SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
@Composable
fun InlineWebViewCanvas(
    html: String,
    url: String,
    height: Dp = 260.dp,
    reloadKey: Int = 0,
    modifier: Modifier = Modifier,
) {
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var lastLoadedSignature by remember { mutableStateOf("") }

    DisposableEffect(Unit) {
        onDispose {
            webViewRef?.apply {
                stopLoading()
                destroy()
            }
            webViewRef = null
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .background(Color(0xFF0E1015)),
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                WebView(ctx).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.loadWithOverviewMode = true
                    settings.useWideViewPort = true
                    settings.allowFileAccess = false
                    setBackgroundColor(android.graphics.Color.TRANSPARENT)
                    webViewClient = WebViewClient()
                    // İçeride kaydırma yaparken LazyColumn'un dokunmayı çalmasını önle.
                    setOnTouchListener { v, event ->
                        if (event.action == MotionEvent.ACTION_DOWN || event.action == MotionEvent.ACTION_MOVE) {
                            v.parent?.requestDisallowInterceptTouchEvent(true)
                        }
                        false
                    }
                    webViewRef = this
                }
            },
            update = { wv ->
                val sig = "$reloadKey|$url|${html.hashCode()}|${html.length}"
                if (sig != lastLoadedSignature) {
                    lastLoadedSignature = sig
                    if (html.isNotBlank()) {
                        val base = url.ifBlank { "https://codemate.local/" }
                        wv.loadDataWithBaseURL(base, html, "text/html", "UTF-8", null)
                    } else if (url.isNotBlank()) {
                        wv.loadUrl(url)
                    }
                }
            },
        )
    }
}

/**
 * Markdown `![alt](url)` veya çalışma alanı görsel yollarını sohbet içinde canlı önizleyen kart.
 * `data:image/...`, yerel proje yolu, `file://` ve `http(s)://` kaynaklarını destekler.
 */
@Composable
fun InlineImageCard(
    alt: String,
    source: String,
    workspaceDir: File? = null,
    modifier: Modifier = Modifier,
) {
    var bitmap by remember(source, workspaceDir) { mutableStateOf<Bitmap?>(null) }
    var loading by remember(source, workspaceDir) { mutableStateOf(true) }
    var failed by remember(source, workspaceDir) { mutableStateOf(false) }
    var fullscreen by remember { mutableStateOf(false) }

    LaunchedEffect(source, workspaceDir) {
        loading = true
        failed = false
        bitmap = withContext(Dispatchers.IO) { loadPreviewBitmap(source, workspaceDir) }
        loading = false
        failed = bitmap == null
    }

    val label = alt.ifBlank { source.substringAfterLast('/').take(40).ifBlank { "Görsel" } }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            when {
                loading -> {
                    Box(
                        modifier = Modifier.fillMaxWidth().height(120.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                    }
                }
                bitmap != null -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 100.dp, max = 280.dp)
                            .background(Color(0xFF0E1015))
                            .clickable { fullscreen = true },
                        contentAlignment = Alignment.Center,
                    ) {
                        Image(
                            bitmap = bitmap!!.asImageBitmap(),
                            contentDescription = label,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxWidth().heightIn(max = 280.dp),
                        )
                        Surface(
                            shape = CircleShape,
                            color = Color.Black.copy(alpha = 0.55f),
                            modifier = Modifier.align(Alignment.TopEnd).padding(8.dp),
                        ) {
                            Icon(
                                Icons.Default.Fullscreen,
                                contentDescription = "Tam ekran",
                                tint = Color.White,
                                modifier = Modifier.padding(5.dp).size(16.dp),
                            )
                        }
                    }
                }
                else -> {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            if (failed) Icons.Default.BrokenImage else Icons.Default.Image,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            "Görsel yüklenemedi: $label",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainer)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(Icons.Default.Image, contentDescription = null, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }

    if (fullscreen && bitmap != null) {
        FullscreenImageDialog(title = label, bitmap = bitmap!!, onDismiss = { fullscreen = false })
    }
}

/**
 * Kodlama ajanının oluşturduğu veya düzenlediği `.png/.jpg/.svg/.html/.xml` dosyalarını
 * sohbet içindeki araç kartının hemen altında canlı önizler.
 */
@Composable
fun WorkspaceFileVisualPreview(
    relativePath: String,
    workspaceDir: File?,
    modifier: Modifier = Modifier,
) {
    if (workspaceDir == null || relativePath.isBlank()) return
    val file = remember(relativePath, workspaceDir) {
        val candidate = File(workspaceDir, relativePath.removePrefix("/"))
        val canonRoot = runCatching { workspaceDir.canonicalPath }.getOrNull()
        val canonFile = runCatching { candidate.canonicalPath }.getOrNull()
        if (canonRoot != null && canonFile != null && canonFile.startsWith(canonRoot) && candidate.isFile) candidate else null
    } ?: return

    if (VisualPreviewEngine.isImageFile(file.name)) {
        InlineImageCard(alt = relativePath, source = file.absolutePath, workspaceDir = workspaceDir, modifier = modifier)
        return
    }
    if (VisualPreviewEngine.isVisualCodeFile(file.name) && file.length() <= 160_000L) {
        val content = remember(file.absolutePath, file.lastModified()) {
            runCatching { file.readText() }.getOrNull()
        } ?: return
        val ext = file.extension.lowercase()
        if (VisualPreviewEngine.detectVisualKind(ext, content) != null) {
            InlineVisualCodeBlock(
                lang = ext,
                code = content,
                closed = true,
                isStreaming = false,
                modifier = modifier,
            )
        }
    }
}

@Composable
fun FullscreenImageDialog(title: String, bitmap: Bitmap, onDismiss: () -> Unit) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.94f))
                .clickable(onClick = onDismiss),
        ) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = title,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize().padding(16.dp),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .background(Color.Black.copy(alpha = 0.55f))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    title,
                    color = Color.White,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = "Kapat", tint = Color.White)
                }
            }
        }
    }
}

private fun loadPreviewBitmap(source: String, workspaceDir: File?): Bitmap? = runCatching {
    val trimmed = source.trim()
    val bytes: ByteArray? = when {
        trimmed.startsWith("data:image/", ignoreCase = true) && trimmed.contains(",") -> {
            Base64.decode(trimmed.substringAfter(','), Base64.DEFAULT)
        }
        trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true) -> {
            val conn = (URL(trimmed).openConnection() as HttpURLConnection).apply {
                connectTimeout = 6_000
                readTimeout = 8_000
                instanceFollowRedirects = true
            }
            try {
                if (conn.responseCode in 200..299) {
                    conn.inputStream.use { input ->
                        val raw = input.readBytes()
                        if (raw.size <= 8 * 1024 * 1024) raw else null
                    }
                } else null
            } finally {
                conn.disconnect()
            }
        }
        trimmed.startsWith("file://") -> {
            val f = File(trimmed.removePrefix("file://"))
            if (f.isFile && f.length() <= 12 * 1024 * 1024) f.readBytes() else null
        }
        else -> {
            val direct = File(trimmed)
            val resolved = when {
                direct.isAbsolute && direct.isFile -> direct
                workspaceDir != null -> File(workspaceDir, trimmed.removePrefix("./").removePrefix("/"))
                else -> null
            }
            if (resolved != null && resolved.isFile && resolved.length() <= 12 * 1024 * 1024) resolved.readBytes() else null
        }
    }
    if (bytes == null || bytes.isEmpty()) return@runCatching null

    // Büyük görsellerde bellek taşmasını önlemek için önce boyut oku, gerekirse ölçekle.
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    var sample = 1
    while (bounds.outWidth / sample > 1600 || bounds.outHeight / sample > 1600) sample *= 2
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
}.getOrNull()
