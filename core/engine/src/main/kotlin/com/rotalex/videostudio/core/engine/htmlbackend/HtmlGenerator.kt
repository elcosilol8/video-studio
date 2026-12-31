package com.rotalex.videostudio.core.engine.htmlbackend

import com.rotalex.videostudio.core.engine.mcp.JsonValue
import com.rotalex.videostudio.core.engine.mcp.JsonWriter
import com.rotalex.videostudio.core.engine.mcp.Sha256
import com.rotalex.videostudio.core.engine.mcp.jsonObjOf
import com.rotalex.videostudio.core.engine.script.DrawCommand
import com.rotalex.videostudio.core.engine.script.ScriptColor

/**
 * Generates the deterministic HTML document for an [HtmlScene].
 *
 * Contract of the generated document (what Bloodmotion may rely on):
 * - Single file, no external references except workspace-relative images.
 * - `window.__seek(tSeconds)` positions every element as a pure function of
 *   `t`; calling it in any order, any number of times, yields the same frame.
 * - `window.__composition = {width, height, fps, duration, totalFrames}`.
 * - No `Date`, `Math.random`, timers, or network access anywhere.
 * - Element ids in the DOM equal scene element ids.
 *
 * Generation is byte-deterministic: same scene in, same HTML out (the hash
 * is part of the render cache key).
 */
public object HtmlGenerator {
    /** Generator version; bump when output shape changes (invalidates caches). */
    public const val GENERATOR_VERSION: Int = 1

    /** Generated document plus its content hash. */
    public data class GeneratedHtml(
        public val html: String,
        public val sha256: String,
        public val sceneHash: String,
    ) {
        /** UTF-8 size in bytes. */
        public val byteSize: Int get() = html.encodeToByteArray().size
    }

    /** Generates HTML for a valid [scene]; throws listing problems when invalid. */
    public fun generate(scene: HtmlScene): GeneratedHtml {
        scene.requireValid()
        val sceneHash = sceneHash(scene)
        val html =
            buildString {
                append("<!DOCTYPE html>\n<html lang=\"en\">\n<head>\n<meta charset=\"utf-8\">\n")
                append("<title>").append(escapeHtml(scene.title)).append("</title>\n")
                append("<meta name=\"generator\" content=\"video-studio htmlbackend v")
                append(GENERATOR_VERSION).append("\">\n")
                append("<meta name=\"scene-hash\" content=\"").append(sceneHash).append("\">\n")
                append("<style>\n")
                appendCss(scene)
                append("</style>\n</head>\n<body>\n")
                append("<div id=\"stage\">\n")
                for (element in scene.elements) appendElement(scene, element)
                append("</div>\n<script>\n")
                appendScript(scene)
                append("</script>\n</body>\n</html>\n")
            }
        return GeneratedHtml(html, Sha256.hex(html), sceneHash)
    }

    /**
     * Canonical scene fingerprint: SHA-256 over a stable textual form.
     * Two scenes with equal fingerprints generate identical HTML.
     */
    public fun sceneHash(scene: HtmlScene): String {
        val sb = StringBuilder()
        sb.append("v").append(GENERATOR_VERSION).append('|')
        sb
            .append(scene.width)
            .append('x')
            .append(scene.height)
            .append('|')
        sb
            .append(num(scene.fps))
            .append('|')
            .append(num(scene.durationSeconds))
            .append('|')
        sb.append(ScriptColor.toHex(scene.background)).append('|').append(scene.title)
        for (element in scene.elements) {
            sb.append('\n').append(describeElement(element))
        }
        return Sha256.hex(sb.toString())
    }

    private fun describeElement(element: HtmlElement): String {
        val base =
            when (element) {
                is HtmlElement.Rect ->
                    "rect ${element.id} ${num(element.x)},${num(element.y)},${num(element.width)}," +
                        "${num(element.height)},${ScriptColor.toHex(element.fill)},${num(element.cornerRadius)}," +
                        "${element.stroke?.let { ScriptColor.toHex(it) } ?: "-"},${num(element.strokeWidth)}"
                is HtmlElement.Ellipse ->
                    "ellipse ${element.id} ${num(element.x)},${num(element.y)},${num(element.width)}," +
                        "${num(element.height)},${ScriptColor.toHex(element.fill)}"
                is HtmlElement.Line ->
                    "line ${element.id} ${num(element.x1)},${num(element.y1)},${num(element.x2)}," +
                        "${num(element.y2)},${ScriptColor.toHex(element.stroke)},${num(element.strokeWidth)}"
                is HtmlElement.Text ->
                    "text ${element.id} ${num(element.x)},${num(element.y)},${num(element.sizePx)}," +
                        "${ScriptColor.toHex(element.fill)},${element.fontFamily},${element.bold}," +
                        "${element.align},${element.maxWidthPx?.let { num(it) } ?: "-"}," +
                        "${num(element.lineHeight)},\"${element.text}\""
                is HtmlElement.Image ->
                    "image ${element.id} ${num(element.x)},${num(element.y)},${num(element.width)}," +
                        "${num(element.height)},${element.fit},${element.src}"
                is HtmlElement.ScriptCanvas -> {
                    val frames =
                        element.commandsByFrame.keys.sorted().joinToString(";") { frame ->
                            "$frame:" + element.commandsByFrame.getValue(frame).size
                        }
                    val commandHash =
                        Sha256.hex(
                            element.commandsByFrame.keys.sorted().joinToString("|") { frame ->
                                com.rotalex.videostudio.core.engine.script.DrawCommandAnalysis
                                    .fingerprint(element.commandsByFrame.getValue(frame))
                            },
                        )
                    "script ${element.id} ${num(element.x)},${num(element.y)},${num(element.width)}," +
                        "${num(element.height)},${element.scriptHash},$frames,$commandHash"
                }
            }
        if (element.tracks.isEmpty()) return base
        val tracks =
            element.tracks.joinToString(" ") { track ->
                track.property.wireName + "[" +
                    track.keyframes.joinToString(",") { kf ->
                        "${num(kf.timeSeconds)}:${num(kf.value)}:${kf.easingToNext.wireName}"
                    } + "]"
            }
        return "$base tracks $tracks"
    }

    private fun StringBuilder.appendCss(scene: HtmlScene) {
        append("*{margin:0;padding:0;box-sizing:border-box}\n")
        append("html,body{background:").append(argbToCss(scene.background)).append("}\n")
        append("#stage{position:relative;overflow:hidden;width:")
        append(scene.width).append("px;height:").append(scene.height)
        append("px;background:").append(argbToCss(scene.background)).append("}\n")
        append(".el{position:absolute;transform-origin:center center;will-change:transform,opacity}\n")
        append("canvas.el{display:block}\n")
        append("img.el{object-fit:cover}\n")
    }

    private fun StringBuilder.appendElement(
        scene: HtmlScene,
        element: HtmlElement,
    ) {
        when (element) {
            is HtmlElement.Rect -> {
                append("<div class=\"el\" id=\"").append(element.id).append("\" style=\"")
                appendBox(element.x, element.y, element.width, element.height)
                append("background:").append(argbToCss(element.fill)).append(";")
                if (element.cornerRadius > 0) {
                    append("border-radius:").append(num(element.cornerRadius)).append("px;")
                }
                if (element.stroke != null && element.strokeWidth > 0) {
                    append("border:").append(num(element.strokeWidth)).append("px solid ")
                    append(argbToCss(element.stroke)).append(";")
                }
                append("\"></div>\n")
            }
            is HtmlElement.Ellipse -> {
                append("<div class=\"el\" id=\"").append(element.id).append("\" style=\"")
                appendBox(element.x, element.y, element.width, element.height)
                append("background:").append(argbToCss(element.fill))
                append(";border-radius:50%\"></div>\n")
            }
            is HtmlElement.Line -> {
                // Lines render on a full-stage SVG so endpoints stay exact.
                append("<svg class=\"el\" id=\"").append(element.id)
                append("\" width=\"").append(scene.width).append("\" height=\"")
                append(scene.height).append("\" style=\"left:0;top:0\">")
                append("<line x1=\"").append(num(element.x1)).append("\" y1=\"")
                append(num(element.y1)).append("\" x2=\"").append(num(element.x2))
                append("\" y2=\"").append(num(element.y2)).append("\" stroke=\"")
                append(argbToCss(element.stroke)).append("\" stroke-width=\"")
                append(num(element.strokeWidth)).append("\" stroke-linecap=\"round\"/></svg>\n")
            }
            is HtmlElement.Text -> {
                append("<div class=\"el\" id=\"").append(element.id).append("\" style=\"")
                append("left:").append(num(element.x)).append("px;top:")
                append(num(element.y)).append("px;")
                if (element.maxWidthPx != null) {
                    append("width:").append(num(element.maxWidthPx)).append("px;")
                }
                append("color:").append(argbToCss(element.fill)).append(";")
                append("font-family:").append(escapeCssValue(element.fontFamily)).append(";")
                append("font-size:").append(num(element.sizePx)).append("px;")
                append("font-weight:").append(if (element.bold) "700" else "400").append(";")
                append("text-align:").append(element.align).append(";")
                append("line-height:").append(num(element.lineHeight)).append(";")
                append("white-space:pre-wrap\">")
                append(escapeHtml(element.text))
                append("</div>\n")
            }
            is HtmlElement.Image -> {
                append("<img class=\"el\" id=\"").append(element.id).append("\" src=\"")
                append(escapeAttribute(element.src)).append("\" alt=\"\" style=\"")
                appendBox(element.x, element.y, element.width, element.height)
                append("object-fit:").append(element.fit).append("\">\n")
            }
            is HtmlElement.ScriptCanvas -> {
                append("<canvas class=\"el\" id=\"").append(element.id)
                append("\" width=\"").append(num(element.width)).append("\" height=\"")
                append(num(element.height)).append("\" data-script-hash=\"")
                append(element.scriptHash).append("\" style=\"")
                appendBox(element.x, element.y, element.width, element.height)
                append("\"></canvas>\n")
            }
        }
    }

    private fun StringBuilder.appendBox(
        x: Double,
        y: Double,
        width: Double,
        height: Double,
    ) {
        append("left:").append(num(x)).append("px;top:").append(num(y))
        append("px;width:").append(num(width)).append("px;height:")
        append(num(height)).append("px;")
    }

    private fun StringBuilder.appendScript(scene: HtmlScene) {
        append("\"use strict\";\n")
        append("window.__composition={width:").append(scene.width)
        append(",height:").append(scene.height)
        append(",fps:").append(num(scene.fps))
        append(",duration:").append(num(scene.durationSeconds))
        append(",totalFrames:").append(scene.totalFrames).append("};\n")
        append("var TRACKS=").append(tracksJson(scene)).append(";\n")
        append("var BASE=").append(baseJson(scene)).append(";\n")
        val scriptCanvases = scene.elements.filterIsInstance<HtmlElement.ScriptCanvas>()
        if (scriptCanvases.isNotEmpty()) {
            append("var SCRIPT_FRAMES=").append(scriptFramesJson(scriptCanvases)).append(";\n")
            append(SCRIPT_REPLAY_JS)
        }
        append(SEEK_JS)
        append("window.__seek(0);\n")
    }

    private fun tracksJson(scene: HtmlScene): String {
        val root = LinkedHashMap<String, JsonValue>()
        for (element in scene.elements) {
            if (element.tracks.isEmpty()) continue
            val perElement = LinkedHashMap<String, JsonValue>()
            for (track in element.tracks) {
                perElement[track.property.wireName] =
                    JsonValue.Arr(
                        track.keyframes.map { kf ->
                            jsonObjOf(
                                "t" to JsonValue.Num(kf.timeSeconds),
                                "v" to JsonValue.Num(kf.value),
                                "e" to JsonValue.Str(kf.easingToNext.wireName),
                            )
                        },
                    )
            }
            root[element.id] = JsonValue.Obj(perElement)
        }
        return JsonWriter.write(JsonValue.Obj(root))
    }

    private fun baseJson(scene: HtmlScene): String {
        val root = LinkedHashMap<String, JsonValue>()
        for (element in scene.elements) {
            val (x, y, w, h) =
                when (element) {
                    is HtmlElement.Rect -> listOf(element.x, element.y, element.width, element.height)
                    is HtmlElement.Ellipse -> listOf(element.x, element.y, element.width, element.height)
                    is HtmlElement.Line -> listOf(0.0, 0.0, scene.width.toDouble(), scene.height.toDouble())
                    is HtmlElement.Text -> listOf(element.x, element.y, element.maxWidthPx ?: 0.0, 0.0)
                    is HtmlElement.Image -> listOf(element.x, element.y, element.width, element.height)
                    is HtmlElement.ScriptCanvas -> listOf(element.x, element.y, element.width, element.height)
                }
            root[element.id] =
                jsonObjOf(
                    "x" to JsonValue.Num(x),
                    "y" to JsonValue.Num(y),
                    "width" to JsonValue.Num(w),
                    "height" to JsonValue.Num(h),
                )
        }
        return JsonWriter.write(JsonValue.Obj(root))
    }

    private fun scriptFramesJson(canvases: List<HtmlElement.ScriptCanvas>): String {
        val root = LinkedHashMap<String, JsonValue>()
        for (canvas in canvases) {
            val frames = LinkedHashMap<String, JsonValue>()
            for (frame in canvas.commandsByFrame.keys.sorted()) {
                frames[frame.toString()] =
                    JsonValue.Arr(
                        canvas.commandsByFrame.getValue(frame).map { commandJson(it) },
                    )
            }
            root[canvas.id] = JsonValue.Obj(frames)
        }
        return JsonWriter.write(JsonValue.Obj(root))
    }

    /** Encodes one draw command as a compact JSON array for canvas replay. */
    public fun commandJson(command: DrawCommand): JsonValue.Arr {
        fun n(value: Double): JsonValue = JsonValue.Num(value)

        fun c(color: Long): JsonValue = JsonValue.Str(argbToCss(color))

        fun s(value: String): JsonValue = JsonValue.Str(value)
        val items: List<JsonValue> =
            when (command) {
                is DrawCommand.Clear -> listOf(s("clear"), c(command.color))
                is DrawCommand.Rect ->
                    listOf(
                        s("rect"),
                        n(command.x),
                        n(command.y),
                        n(command.width),
                        n(command.height),
                        c(command.fill),
                        n(command.cornerRadius),
                    )
                is DrawCommand.StrokeRect ->
                    listOf(
                        s("strokeRect"),
                        n(command.x),
                        n(command.y),
                        n(command.width),
                        n(command.height),
                        c(command.stroke),
                        n(command.strokeWidth),
                        n(command.cornerRadius),
                    )
                is DrawCommand.Circle ->
                    listOf(
                        s("circle"),
                        n(command.cx),
                        n(command.cy),
                        n(command.radius),
                        c(command.fill),
                    )
                is DrawCommand.StrokeCircle ->
                    listOf(
                        s("strokeCircle"),
                        n(command.cx),
                        n(command.cy),
                        n(command.radius),
                        c(command.stroke),
                        n(command.strokeWidth),
                    )
                is DrawCommand.Ellipse ->
                    listOf(
                        s("ellipse"),
                        n(command.x),
                        n(command.y),
                        n(command.width),
                        n(command.height),
                        c(command.fill),
                    )
                is DrawCommand.Line ->
                    listOf(
                        s("line"),
                        n(command.x1),
                        n(command.y1),
                        n(command.x2),
                        n(command.y2),
                        c(command.stroke),
                        n(command.strokeWidth),
                    )
                is DrawCommand.Polygon ->
                    listOf(
                        s("polygon"),
                        JsonValue.Arr(command.points.map { n(it) }),
                        c(command.fill),
                    )
                is DrawCommand.Polyline ->
                    listOf(
                        s("polyline"),
                        JsonValue.Arr(command.points.map { n(it) }),
                        c(command.stroke),
                        n(command.strokeWidth),
                    )
                is DrawCommand.Arc ->
                    listOf(
                        s("arc"),
                        n(command.cx),
                        n(command.cy),
                        n(command.radius),
                        n(command.startAngle),
                        n(command.sweepAngle),
                        c(command.stroke),
                        n(command.strokeWidth),
                    )
                is DrawCommand.Text ->
                    listOf(
                        s("text"),
                        s(command.text),
                        n(command.x),
                        n(command.y),
                        n(command.sizePx),
                        c(command.fill),
                        s(command.align.name.lowercase()),
                        JsonValue.Bool(command.bold),
                        s(command.fontFamily),
                    )
                DrawCommand.Save -> listOf(s("save"))
                DrawCommand.Restore -> listOf(s("restore"))
                is DrawCommand.Translate -> listOf(s("translate"), n(command.dx), n(command.dy))
                is DrawCommand.Rotate -> listOf(s("rotate"), n(command.radians))
                is DrawCommand.Scale -> listOf(s("scale"), n(command.sx), n(command.sy))
                is DrawCommand.SetAlpha -> listOf(s("setAlpha"), n(command.alpha))
                is DrawCommand.ClipRect ->
                    listOf(
                        s("clipRect"),
                        n(command.x),
                        n(command.y),
                        n(command.width),
                        n(command.height),
                    )
            }
        return JsonValue.Arr(items)
    }

    /** Escapes text for HTML content. */
    public fun escapeHtml(text: String): String =
        buildString(text.length) {
            for (c in text) {
                when (c) {
                    '&' -> append("&amp;")
                    '<' -> append("&lt;")
                    '>' -> append("&gt;")
                    '"' -> append("&quot;")
                    '\'' -> append("&#39;")
                    else -> append(c)
                }
            }
        }

    /** Escapes a double-quoted attribute value. */
    public fun escapeAttribute(text: String): String = escapeHtml(text)

    private fun escapeCssValue(text: String): String = text.filter { it.isLetterOrDigit() || it in " -_,'\"" }

    /** Stable number formatting for generated code (no scientific notation for scene values). */
    public fun num(value: Double): String {
        require(value.isFinite()) { "cannot emit non-finite number $value" }
        if (value == Math.floor(value) && Math.abs(value) < 1e15) return value.toLong().toString()
        val rounded = Math.round(value * 1_000_000.0) / 1_000_000.0
        return rounded.toString()
    }

    private const val SEEK_JS: String = """
function ease(name,t){t=Math.max(0,Math.min(1,t));
if(name==="easeIn")return t*t*t;
if(name==="easeOut")return 1-Math.pow(1-t,3);
if(name==="easeInOut")return t<0.5?4*t*t*t:1-Math.pow(-2*t+2,3)/2;
if(name==="easeOutBack"){var c1=1.70158,c3=c1+1;return 1+c3*Math.pow(t-1,3)+c1*Math.pow(t-1,2);}
if(name==="step")return t>=1?1:0;
return t;}
function trackValue(kfs,t){
if(t<=kfs[0].t)return kfs[0].v;
var last=kfs[kfs.length-1];
if(t>=last.t)return last.v;
for(var i=0;i<kfs.length-1;i++){
var a=kfs[i],b=kfs[i+1];
if(t>=a.t&&t<=b.t){
var p=(t-a.t)/(b.t-a.t);
return a.v+(b.v-a.v)*ease(a.e,p);}}
return last.v;}
window.__seek=function(t){
var comp=window.__composition;
t=Math.max(0,Math.min(comp.duration,t));
for(var id in BASE){
var el=document.getElementById(id);
if(!el)continue;
var base=BASE[id];
var tracks=TRACKS[id]||{};
function val(name,fallback){
return tracks[name]?trackValue(tracks[name],t):fallback;}
var x=val("x",base.x),y=val("y",base.y);
var w=val("width",base.width),h=val("height",base.height);
var opacity=val("opacity",1);
var scale=val("scale",1);
var rotation=val("rotationDeg",0);
el.style.left=x+"px";
el.style.top=y+"px";
if(w>0)el.style.width=w+"px";
if(h>0)el.style.height=h+"px";
el.style.opacity=String(Math.max(0,Math.min(1,opacity)));
el.style.transform="rotate("+rotation+"deg) scale("+scale+")";}
if(typeof SCRIPT_FRAMES!=="undefined"){
var frame=Math.round(t*comp.fps);
for(var cid in SCRIPT_FRAMES){
drawScriptFrame(cid,SCRIPT_FRAMES[cid],frame);}}};
"""

    private const val SCRIPT_REPLAY_JS: String = """
function drawScriptFrame(id,frames,frame){
var canvas=document.getElementById(id);
if(!canvas)return;
var keys=Object.keys(frames).map(Number).sort(function(a,b){return a-b;});
var chosen=null;
for(var i=0;i<keys.length;i++){if(keys[i]<=frame)chosen=keys[i];}
var ctx=canvas.getContext("2d");
ctx.setTransform(1,0,0,1,0,0);
ctx.globalAlpha=1;
ctx.clearRect(0,0,canvas.width,canvas.height);
if(chosen===null)return;
var commands=frames[String(chosen)];
for(var j=0;j<commands.length;j++){replayCommand(ctx,canvas,commands[j]);}}
function replayCommand(ctx,canvas,c){
var kind=c[0];
if(kind==="clear"){ctx.save();ctx.setTransform(1,0,0,1,0,0);
ctx.fillStyle=c[1];ctx.fillRect(0,0,canvas.width,canvas.height);ctx.restore();}
else if(kind==="rect"){ctx.fillStyle=c[5];
if(c[6]>0&&ctx.roundRect){ctx.beginPath();ctx.roundRect(c[1],c[2],c[3],c[4],c[6]);ctx.fill();}
else{ctx.fillRect(c[1],c[2],c[3],c[4]);}}
else if(kind==="strokeRect"){ctx.strokeStyle=c[5];ctx.lineWidth=c[6];
ctx.strokeRect(c[1],c[2],c[3],c[4]);}
else if(kind==="circle"){ctx.fillStyle=c[4];ctx.beginPath();
ctx.arc(c[1],c[2],Math.max(0,c[3]),0,Math.PI*2);ctx.fill();}
else if(kind==="strokeCircle"){ctx.strokeStyle=c[4];ctx.lineWidth=c[5];
ctx.beginPath();ctx.arc(c[1],c[2],Math.max(0,c[3]),0,Math.PI*2);ctx.stroke();}
else if(kind==="ellipse"){ctx.fillStyle=c[5];ctx.beginPath();
ctx.ellipse(c[1]+c[3]/2,c[2]+c[4]/2,Math.abs(c[3]/2),Math.abs(c[4]/2),0,0,Math.PI*2);ctx.fill();}
else if(kind==="line"){ctx.strokeStyle=c[5];ctx.lineWidth=c[6];ctx.lineCap="round";
ctx.beginPath();ctx.moveTo(c[1],c[2]);ctx.lineTo(c[3],c[4]);ctx.stroke();}
else if(kind==="polygon"||kind==="polyline"){
var pts=c[1];ctx.beginPath();
for(var i=0;i<pts.length;i+=2){
if(i===0)ctx.moveTo(pts[i],pts[i+1]);else ctx.lineTo(pts[i],pts[i+1]);}
if(kind==="polygon"){ctx.closePath();ctx.fillStyle=c[2];ctx.fill();}
else{ctx.strokeStyle=c[2];ctx.lineWidth=c[3];ctx.lineJoin="round";ctx.stroke();}}
else if(kind==="arc"){ctx.strokeStyle=c[6];ctx.lineWidth=c[7];ctx.lineCap="round";
ctx.beginPath();ctx.arc(c[1],c[2],Math.max(0,c[3]),c[4],c[4]+c[5],c[5]<0);ctx.stroke();}
else if(kind==="text"){ctx.fillStyle=c[5];
ctx.font=(c[7]?"700 ":"400 ")+c[4]+"px "+c[8];
ctx.textAlign=c[6];ctx.textBaseline="alphabetic";
ctx.fillText(c[1],c[2],c[3]);}
else if(kind==="save"){ctx.save();}
else if(kind==="restore"){ctx.restore();}
else if(kind==="translate"){ctx.translate(c[1],c[2]);}
else if(kind==="rotate"){ctx.rotate(c[1]);}
else if(kind==="scale"){ctx.scale(c[1],c[2]);}
else if(kind==="setAlpha"){ctx.globalAlpha=Math.max(0,Math.min(1,c[1]));}
else if(kind==="clipRect"){ctx.beginPath();ctx.rect(c[1],c[2],c[3],c[4]);ctx.clip();}}
"""
}
