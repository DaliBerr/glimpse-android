package com.albumclean.app

import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.albumclean.app.data.PhotoRepository
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import java.io.ByteArrayOutputStream

class PlaybackDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val created = mutableListOf<Uri>()
    private val prefix = "GlimpseTest_${java.util.UUID.randomUUID()}_"
    private lateinit var model: PhotoViewModel

    @Before fun prepare() {
        val permission = if (Build.VERSION.SDK_INT >= 33) "READ_MEDIA_IMAGES" else "READ_EXTERNAL_STORAGE"
        android.os.ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(
            "pm grant ${context.packageName} android.permission.$permission")).use { it.readBytes() }
        compose.runOnIdle { model = ViewModelProvider(compose.activity)[PhotoViewModel::class.java] }
    }

    @After fun cleanup() {
        val repository = PhotoRepository(context)
        runBlocking {
            repository.decisions().filter { it.photo.name.startsWith(prefix) }.forEach { repository.restore(it.photo.key) }
        }
        created.forEach { context.contentResolver.delete(it, null, null) }
    }

    private fun add(name: String, data: ByteArray) {
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put("_display_name", prefix + name)
            put("mime_type", if (name.endsWith(".gif")) "image/gif" else "image/jpeg")
            put("relative_path", "Pictures/PhotoCleanTest")
            put("is_pending", 1)
        })!!
        created.add(uri)
        resolver.openOutputStream(uri)!!.use { it.write(data) }
        resolver.update(uri, ContentValues().apply { put("is_pending", 0) }, null, null)
    }

    private fun front(vararg names: String) {
        runBlocking { model.refresh().join() }
        for (name in names.reversed()) {
            val photo = model.state.value.photos.single { it.name == prefix + name }
            compose.runOnIdle { model.restore(photo.key) }
            compose.waitUntil(10000) { !model.state.value.busy && model.state.value.current?.key == photo.key }
        }
        compose.waitForIdle()
    }

    private fun jpeg(color: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(640, 384, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(color)
        return ByteArrayOutputStream().apply { bitmap.compress(Bitmap.CompressFormat.JPEG, 92, this) }.toByteArray()
    }

    private fun asset(name: String) = instrumentation.context.assets.open(name).use { it.readBytes() }
    private fun node(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true)
    private fun visible(tag: String) = compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun pixel(tag: String, x: Float = .5f): Int {
        val rect = node(tag).fetchSemanticsNode().boundsInWindow
        val screen = instrumentation.uiAutomation.takeScreenshot()
        return try { screen.getPixel((rect.left + rect.width * x).toInt(), rect.center.y.toInt()) }
        finally { screen.recycle() }
    }

    private fun assertGifChanges(tag: String) {
        var red = false
        var green = false
        compose.waitUntil(8000) {
            val pixel = pixel(tag)
            red = red || (Color.red(pixel) > 200 && Color.green(pixel) < 70)
            green = green || (Color.green(pixel) > 200 && Color.red(pixel) < 70)
            red && green
        }
    }

    @Test fun gifChangesFramesOnCardAndZoomedDetail() {
        add("pulse.gif", asset("pulse.gif"))
        front("pulse.gif")
        compose.waitUntil(10000) { visible("gif_playback") }
        assertGifChanges("photo_card")
        node("photo_card").performTouchInput { click() }
        node("zoom_view").performTouchInput { doubleClick() }
        compose.waitUntil(5000) { compose.onAllNodesWithText("3.0×").fetchSemanticsNodes().isNotEmpty() }
        assertGifChanges("zoom_view")
        node("detail_close").performClick()
        node("keep").performClick()
        compose.waitUntil(5000) { model.state.value.current?.name != prefix + "pulse.gif" }
    }

    @Test fun motionReplaysAndDetailControlsWork() {
        val video = asset("pulse.mp4")
        val image = jpeg(Color.MAGENTA)
        val xmp = ("http://ns.adobe.com/xap/1.0/\u0000" +
            """<x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#"><rdf:Description xmlns:GCamera="http://ns.google.com/photos/1.0/camera/" GCamera:MicroVideo="1" GCamera:MicroVideoOffset="${video.size}"/></rdf:RDF></x:xmpmeta>""").toByteArray()
        val segment = byteArrayOf(-1, -31, ((xmp.size + 2) shr 8).toByte(), (xmp.size + 2).toByte())
        add("motion.jpg", image.take(2).toByteArray() + segment + xmp + image.copyOfRange(2, image.size) + video)
        front("motion.jpg")
        compose.waitUntil(15000) { visible("motion_frame") }
        compose.waitUntil(5000) { Color.red(pixel("photo_card")) < 50 }
        compose.waitUntil(12000) { !visible("motion_frame") }
        assertTrue(Color.red(pixel("photo_card")) > 200)
        node("motion_play").performClick()
        compose.waitUntil(10000) { visible("motion_frame") }
        node("photo_card").performTouchInput { click() }
        compose.waitUntil(10000) { visible("motion_sound") && visible("motion_frame") }
        node("motion_play").performClick()
        compose.onNodeWithText("继续").assertExists()
        node("motion_sound").performClick()
        compose.onNodeWithText("静音").assertExists()
        node("motion_sound").performClick()
        node("motion_play").performClick()
        node("zoom_view").performTouchInput { doubleClick() }
        compose.waitUntil(5000) { compose.onAllNodesWithText("3.0×").fetchSemanticsNodes().isNotEmpty() }
        assertFalse(visible("motion_frame"))
        node("detail_close").performClick()
        compose.waitUntil(5000) { !visible("motion_frame") }
    }

    @Test fun draggedCardRevealsActualNextPhotoAndUndoRestoresOrder() {
        add("red.jpg", jpeg(Color.RED))
        add("blue.jpg", jpeg(Color.BLUE))
        front("red.jpg", "blue.jpg")
        compose.waitUntil(8000) { Color.red(pixel("photo_card")) > 220 }
        node("photo_card").performTouchInput {
            down(center)
            moveTo(center + Offset(width * .36f, 0f), 250)
        }
        compose.waitUntil(5000) {
            val revealed = pixel("photo_card", .2f)
            Color.blue(revealed) > 200 && Color.red(revealed) < 70
        }
        node("photo_card").performTouchInput { up() }
        compose.waitUntil(6000) { model.state.value.current?.name == prefix + "blue.jpg" }
        assertTrue(Color.blue(pixel("photo_card")) > 200)
        node("undo").performClick()
        compose.waitUntil(6000) { model.state.value.current?.name == prefix + "red.jpg" }
        assertEquals(prefix + "blue.jpg", model.state.value.next?.name)
    }
}
